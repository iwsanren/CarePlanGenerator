package com.page24.backend.service;

import com.page24.backend.allergy.AllergyText;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.entity.Order;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.entity.Patient;
import com.page24.backend.entity.Provider;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;

/**
 * Generates Care Plans through an LLM and retries transient failures.
 *
 * Java equivalent of the Celery implementation:
 *
 * Python Celery version:
 *   @app.task(autoretry_for=(Exception,), max_retries=3, retry_backoff=True)
 *   def generate_care_plan(careplan_id):
 *       ...
 *
 * Java Spring Retry version:
 *   @Retryable(retryFor = Exception.class, maxAttempts = 3,
 *              backoff = @Backoff(delay = 2000, multiplier = 2))
 *   public void generateCarePlan(Long carePlanId) { ... }
 *
 * Both approaches retry automatically after failures, doubling the wait time between attempts through
 * exponential backoff.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CarePlanGenerationService {

    private static final String GENERATION_FAILURE_MESSAGE = "LLM service unavailable";

    // Business code selects the active provider through the factory instead of depending directly on OpenAI or Claude.
    private final LLMAdapterFactory llmAdapterFactory;
    private final CarePlanRepository carePlanRepository;
    private final CarePlanVersionRecorder versionRecorder;
    private final OrderRepository orderRepository;

    /**
     * Generates a Care Plan with the LLM and automatically retries failures.
     *
     * @Retryable configuration:
     * - retryFor: Exception types that trigger a retry, here every Exception.
     * - maxAttempts: Total number of attempts, including the initial call, so this permits one initial attempt
     *   and two retries.
     * - backoff.delay: Milliseconds to wait before the first retry (2 seconds).
     * - backoff.multiplier: Factor applied to the wait time after each retry, producing exponential backoff
     *   (2 seconds, then 4, then 8).
     *
     * Equivalent Celery settings:
     *   retry_backoff=True, retry_backoff_max=10, max_retries=3
     */
    @Retryable(
            retryFor = Exception.class,
            maxAttempts = 3,
            backoff = @Backoff(delay = 2000, multiplier = 2)
    )
    public void generateWithRetry(Long carePlanId) {
        // Load the CarePlan being generated.
        CarePlan carePlan = carePlanRepository.findById(carePlanId)
                .orElseThrow(() -> new RuntimeException("CarePlan not found: " + carePlanId));

        Order order = carePlan.getOrder();

        // Build the patient context supplied to the LLM.
        String patientInfo = buildPatientInfo(order);

        // Invoke the LLM. Failures here are retried by @Retryable.
        log.info("🤖 Calling the LLM to generate a Care Plan... (carePlanId={})", carePlanId);
        String content = llmAdapterFactory.getService().generateCarePlan(patientInfo);

        // Persist the successfully generated plan.
        carePlan.setContent(content);
        carePlan.setStatus(CarePlan.Status.COMPLETED);
        carePlan.setErrorMessage(null);
        // Inside a retry, the context knows how many attempts failed before this one.
        carePlan.markFinished(LocalDateTime.now(), RetryAttempts.current());
        // One transaction for the result and its version; the LLM call above is outside it.
        versionRecorder.saveAndRecord(
                carePlan, CarePlanVersion.Source.GENERATED, CarePlanVersionRecorder.SYSTEM_ACTOR);

        log.info("✅ Care Plan generation completed (carePlanId={})", carePlanId);
    }

    /**
     * @Recover handles the request after all retry attempts have failed.
     *
     * The first method parameter must be the exception type; remaining parameters must match the @Retryable method.
     *
     * Equivalent Celery hook:
     *   @app.task(on_failure=handle_failure)
     */
    @Recover
    public void handleAllRetriesExhausted(Exception e, Long carePlanId) {
        log.error("❌ All 3 retry attempts failed; marking the Care Plan as FAILED (carePlanId={})", carePlanId);
        // Exception types and HTTP status only. The message can carry patient data, a database value or a key
        // fragment (see FailureDescription), and this log is not a place for them.
        log.error("   Failure: {}", FailureDescription.of(e));

        // Mark the plan as failed so the user can resubmit it later.
        carePlanRepository.findById(carePlanId).ifPresent(carePlan -> {
            carePlan.setStatus(CarePlan.Status.FAILED);
            // Store a stable, user-safe message. The original exception can include
            // provider internals or patient data and must stay in server logs only.
            carePlan.setErrorMessage(GENERATION_FAILURE_MESSAGE);
            // Every attempt failed, so the retry context holds the number of failures = attempts made.
            carePlan.markFinished(LocalDateTime.now(), RetryAttempts.exhausted());
            carePlanRepository.save(carePlan);
        });
    }

    // package-private so the unit test can call it directly
    String buildPatientInfo(Order order) {
        Patient patient = order.getPatient();
        Provider provider = order.getProvider();

        return String.join("\n",
                "## PATIENT DEMOGRAPHICS",
                "Name: " + patient.getFirstName() + " " + patient.getLastName(),
                "MRN: " + patient.getMrn(),
                "Date of Birth: " + orNotProvided(patient.getDateOfBirth()),
                "Sex: " + orNotProvided(patient.getSex()),
                "Weight: " + (patient.getWeightKg() != null ? patient.getWeightKg() + " kg" : "Not provided"),
                // The record together with what orders reported that was never written to it.
                "Allergies: " + orNotDocumented(AllergyText.combine(
                        patient.getAllergies(), orderRepository.findReportedAllergies(patient.getId()))),
                "",
                "## REFERRING PROVIDER",
                "Name: " + provider.getName(),
                "NPI: " + provider.getNpi(),
                "",
                "## MEDICATION ORDER",
                "Medication: " + order.getMedicationName(),
                "",
                "## DIAGNOSES",
                "Primary: " + orNotProvided(order.getPrimaryDiagnosis()),
                "Secondary:",
                formatList(order.getAdditionalDiagnoses(), "None"),
                "",
                "## MEDICATION HISTORY",
                formatList(order.getMedicationHistory(), "None reported"),
                "",
                "## CLINICAL NOTES",
                orNotDocumented(order.getPatientRecords())
        );
    }

    // null becomes "Not provided"; otherwise, preserve the value's string representation.
    // Used for fields where missing information is acceptable.
    private static String orNotProvided(Object value) {
        return value != null ? value.toString() : "Not provided";
    }

    /**
     * null or blank values become "Not documented".
     * Used for fields such as allergies and clinical notes, where missing information is
     * clinically meaningful and must never be interpreted by the LLM as "confirmed normal."
     */
    private static String orNotDocumented(String value) {
        return (value != null && !value.isBlank()) ? value : "Not documented";
    }

    /** Renders a List as a Markdown unordered list; returns the fallback for null or empty lists. */
    private static String formatList(List<String> items, String emptyFallback) {
        if (items == null || items.isEmpty()) {
            return emptyFallback;
        }
        return items.stream()
                .map(item -> "- " + item)
                .collect(Collectors.joining("\n"));
    }
}

