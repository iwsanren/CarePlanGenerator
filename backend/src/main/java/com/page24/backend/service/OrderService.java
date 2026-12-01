package com.page24.backend.service;

import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.CarePlanStatusResponse;
import com.page24.backend.dto.CarePlanDownload;
import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderListItemResponse;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.dto.PagedOrderResponse;
import com.page24.backend.dto.Warning;
import com.page24.backend.allergy.AllergyText;
import com.page24.backend.allergy.ExistingPatientAllergies;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.entity.Order;
import com.page24.backend.entity.Patient;
import com.page24.backend.entity.Provider;
import com.page24.backend.exception.BlockError;
import com.page24.backend.exception.CarePlanNotReadyException;
import com.page24.backend.exception.OrderNotFoundException;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.exception.WarningException;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderListQuery;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.repository.OrderSearchPage;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.repository.ProviderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.security.access.prepost.PreAuthorize;
import com.page24.backend.security.Audited;
import com.page24.backend.security.Actor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * OrderService - business logic layer.
 *
 * Owns all business rules and operations, including:
 *   - Finding or creating patients and providers.
 *   - Creating orders and Care Plans.
 *   - Enqueuing work in Redis.
 *   - Searching orders.
 *   - Building downloadable Care Plan content.
 *
 * These responsibilities previously lived in OrderController.
 * The controller now delegates to this service and returns its result to the frontend.
 */
@Service
@PreAuthorize("hasAnyRole('ASSISTANT', 'PHARMACIST')")
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    private static final int CARE_PLAN_PREVIEW_LENGTH = 300;

    private final PatientRepository patientRepository;
    private final ProviderRepository providerRepository;
    private final OrderRepository orderRepository;
    private final CarePlanRepository carePlanRepository;
    private final CarePlanQueue carePlanQueue;
    private final OrderMapper orderMapper;
    private final CarePlanVersionRecorder versionRecorder;

    /**
     * Creates an order by finding or creating the patient and provider, creating the
     * Order and CarePlan, then enqueueing the CarePlan for processing.
     *
     * This logic previously lived in OrderController's createOrder() method.
     */
    @Transactional
    @Audited("ORDER_CREATED")
    public OrderResponse createOrder(CreateOrderRequest request) {
        List<Warning> warnings = new ArrayList<>();

        // ---------- 1) Provider detection ----------
        Optional<Provider> providerByNpi = providerRepository.findByNpi(request.getProviderNpi());
        Provider providerToUse = null;
        if (providerByNpi.isPresent()) {
            Provider matched = providerByNpi.get();
            if (!sameText(matched.getName(), request.getProviderName())) {
                // Same NPI, different name is a hard conflict: block (409).
                throw new BlockError(
                        "DUPLICATE_NPI_NAME_MISMATCH",
                        "Provider conflict: same NPI with different provider name");
            }
            providerToUse = matched;
        } else {
            // New NPI. Look for a provider with the same surname but a different NPI:
            // possibly the same physician entered with a mistyped or changed NPI.
            String surname = lastNameToken(request.getProviderName());
            boolean similarProviderExists = providerRepository
                    .findByNameContainingIgnoreCase(surname).stream()
                    .anyMatch(p -> surname.equalsIgnoreCase(lastNameToken(p.getName())));
            if (similarProviderExists) {
                warnings.add(new Warning(
                        "PROVIDER_SIMILAR_NAME",
                        "A provider with a similar name but a different NPI already exists",
                        false));
            }
        }

        // ---------- 2) Patient detection ----------
        Optional<Patient> patientByMrn = patientRepository.findByMrn(request.getPatientMrn());
        Patient patientToUse = null;
        if (patientByMrn.isPresent()) {
            Patient matched = patientByMrn.get();
            boolean sameName = sameText(matched.getFirstName(), request.getPatientFirstName())
                    && sameText(matched.getLastName(), request.getPatientLastName());
            // A request without a DOB is treated as "matches"
            boolean sameDob = request.getPatientDateOfBirth() == null
                    || (matched.getDateOfBirth() != null
                        && matched.getDateOfBirth().equals(request.getPatientDateOfBirth()));
            if (!sameName || !sameDob) {
                warnings.add(new Warning(
                        "PATIENT_MRN_CONFLICT",
                        "This MRN exists but the name or date of birth does not match",
                        true));
            }
            patientToUse = matched;
        } else {
            boolean possibleDuplicateAdded = false;
            if (request.getPatientDateOfBirth() != null) {
                boolean sameNameDobDifferentMrn = patientRepository
                        .findFirstByFirstNameIgnoreCaseAndLastNameIgnoreCaseAndDateOfBirth(
                                request.getPatientFirstName(),
                                request.getPatientLastName(),
                                request.getPatientDateOfBirth())
                        .filter(p -> !sameText(p.getMrn(), request.getPatientMrn()))
                        .isPresent();
                if (sameNameDobDifferentMrn) {
                    warnings.add(new Warning(
                            "PATIENT_POSSIBLE_DUPLICATE",
                            "A patient with the same name and date of birth but a different MRN already exists",
                            true));
                    possibleDuplicateAdded = true;
                }
            }
            if (!possibleDuplicateAdded) {
                boolean sameNameDifferentMrn = patientRepository
                        .findByFirstNameIgnoreCaseAndLastNameIgnoreCase(
                                request.getPatientFirstName(), request.getPatientLastName())
                        .stream()
                        .anyMatch(p -> !sameText(p.getMrn(), request.getPatientMrn()));
                if (sameNameDifferentMrn) {
                    warnings.add(new Warning(
                            "PATIENT_SIMILAR_NAME",
                            "A patient with the same name but a different MRN already exists",
                            false));
                }
            }
        }

        // ---------- 3) Order detection (only an existing patient can have prior orders) ----------
        if (patientToUse != null) {
            LocalDate today = LocalDate.now();
            boolean sameDay = orderRepository
                    .existsByPatientAndMedicationNameIgnoreCaseAndCreatedAtBetween(
                            patientToUse, request.getMedicationName(),
                            today.atStartOfDay(), today.plusDays(1).atStartOfDay());
            if (sameDay) {
                // Same patient + same medication + same day is a hard conflict: block (409).
                throw new BlockError(
                        "DUPLICATE_ORDER_SAME_DAY",
                        "Duplicate order: same patient + same medication + same day");
            }
            boolean crossDay = orderRepository
                    .findFirstByPatientAndMedicationNameIgnoreCaseOrderByCreatedAtDesc(
                            patientToUse, request.getMedicationName())
                    .isPresent();
            if (crossDay) {
                warnings.add(new Warning(
                        "ORDER_CROSS_DAY_DUPLICATE",
                        "The same patient already has an order for this medication on a different day",
                        true));
            }
        }

        // Only a confirmed duplicate warning marks the order; the allergy warnings added below must not.
        boolean duplicateNeedsConfirm = warnings.stream().anyMatch(Warning::actionRequired);

        // ---------- 3b) Allergies entered for an existing patient (a new patient simply gets them) ----------
        ExistingPatientAllergies allergies = patientToUse == null
                ? ExistingPatientAllergies.UNCHANGED
                : ExistingPatientAllergies.decide(patientToUse.getAllergies(), request.getPatientAllergies(),
                        identityConfirmed(patientToUse, request));
        if (allergies == ExistingPatientAllergies.KEEP_ON_ORDER_DIFFERENT) {
            warnings.add(allergiesDiffer(true));
        } else if (allergies == ExistingPatientAllergies.KEEP_ON_ORDER_UNCONFIRMED) {
            warnings.add(new Warning(
                    "PATIENT_ALLERGY_NOT_SAVED",
                    "The entered allergies were not saved to the patient record because the patient's identity "
                            + "could not be confirmed. They are kept with this order.",
                    true));
        }

        // ---------- 4) Confirmation gate ----------
        // If any warning needs action and the caller has not confirmed, stop here.
        boolean requiresConfirm = warnings.stream().anyMatch(Warning::actionRequired);
        if (requiresConfirm && !Boolean.TRUE.equals(request.getConfirm())) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("requiresConfirm", true);
            detail.put("warnings", warnings);
            boolean allergyWarning = warnings.stream().anyMatch(w -> w.code().startsWith("PATIENT_ALLERGY_"));
            throw new WarningException(
                    "CONFIRMATION_REQUIRED",
                    (allergyWarning ? "Review these warnings before continuing." : "Potential duplicate detected.")
                            + " Resubmit with confirm=true to continue.",
                    detail);
        }

        // ---------- 5) Persist ----------
        Provider provider = (providerToUse != null)
                ? providerToUse
                : providerRepository.save(newProvider(request));
        Patient patient = (patientToUse != null)
                ? patientToUse
                : patientRepository.save(newPatient(request));

        Order order = new Order();
        order.setPatient(patient);
        order.setProvider(provider);
        order.setCreatedBySubject(Actor.subject());
        order.setUpdatedBySubject(Actor.subject());
        order.setMedicationName(request.getMedicationName());
        order.setPrimaryDiagnosis(request.getPrimaryDiagnosis());
        order.setAdditionalDiagnoses(request.getAdditionalDiagnoses());
        order.setMedicationHistory(request.getMedicationHistory());
        order.setPatientRecords(request.getPatientRecords());
        // Audit flag: true only when a human confirmed past an action-required duplicate warning.
        order.setConfirmedNotDuplicate(duplicateNeedsConfirm && Boolean.TRUE.equals(request.getConfirm()));
        order.setReportedAllergies(saveAllergies(allergies, patient, request, warnings));
        order = orderRepository.save(order);

        CarePlan carePlan = new CarePlan();
        carePlan.setOrder(order);
        carePlan.setStatus(CarePlan.Status.PENDING);
        carePlan = carePlanRepository.save(carePlan);

        // Redis locally; the AWS Lambda profile uses SQS.
        carePlanQueue.enqueue(carePlan.getId());

        // ---------- 6) Build response ----------
        OrderResponse response = orderMapper.toResponse(order, carePlan);
        if (!warnings.isEmpty()) {
            response.setResultType("WARNING");
            response.setMessage("Order created with warnings");
            response.setWarnings(warnings);
        }
        response.setRequiresConfirm(false);
        return response;
    }

    /** The name matches and the request states a date of birth equal to the patient's. */
    private boolean identityConfirmed(Patient patient, CreateOrderRequest request) {
        return sameText(patient.getFirstName(), request.getPatientFirstName())
                && sameText(patient.getLastName(), request.getPatientLastName())
                && request.getPatientDateOfBirth() != null
                && request.getPatientDateOfBirth().equals(patient.getDateOfBirth());
    }

    /**
     * Carries out what was decided for an existing patient's allergies.
     *
     * @return the value to keep on the order, or null when the record holds it
     */
    private String saveAllergies(ExistingPatientAllergies decision, Patient patient,
                                 CreateOrderRequest request, List<Warning> warnings) {
        if (decision == ExistingPatientAllergies.UNCHANGED) {
            return null;
        }
        String entered = request.getPatientAllergies().trim();
        if (decision != ExistingPatientAllergies.FILL_RECORD) {
            return entered;
        }
        if (patientRepository.fillAllergies(
                patient.getId(), patient.getAllergies(), entered, LocalDateTime.now()) == 1) {
            warnings.add(new Warning(
                    "PATIENT_ALLERGY_SAVED",
                    "The patient had no allergy record; the allergies entered were saved to it.",
                    false));
            return null;
        }
        // Another request filled the record after it was read. Nothing entered here may get lost.
        if (AllergyText.same(patientRepository.findAllergiesById(patient.getId()), entered)) {
            return null;
        }
        warnings.add(allergiesDiffer(false));
        return entered;
    }

    private static Warning allergiesDiffer(boolean actionRequired) {
        return new Warning(
                "PATIENT_ALLERGY_MISMATCH",
                "The allergies entered differ from the patient record. The record was not changed; "
                        + "the entered allergies are kept with this order.",
                actionRequired);
    }

    /** Blocks any manual mutation (regenerate/upload) while a generation is already in flight. */
    private void ensureCarePlanNotBusy(CarePlan carePlan) {
        if (carePlan.getStatus() == CarePlan.Status.PROCESSING) {
            throw new BlockError(
                    "CAREPLAN_ALREADY_PROCESSING",
                    "A care plan generation is already in progress for this order");
        }
    }

    /**
     * Resets a completed/failed CarePlan back to PENDING and re-enqueues it.
     * Reuses the Phase 5 event-driven pipeline unchanged: enqueue() publishes
     * CarePlanQueuedEvent, and CarePlanWorker picks it up right after this
     * transaction commits.
     */
    @Transactional
    @PreAuthorize("hasRole('PHARMACIST')")
    @Audited("CAREPLAN_REGENERATED")
    public OrderResponse regenerateCarePlan(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        CarePlan carePlan = carePlanRepository.findByOrderId(id)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));

        ensureCarePlanNotBusy(carePlan);
        if (carePlan.getStatus() == CarePlan.Status.PENDING) {
            // Nothing has run yet — "regenerate" implies there was a first attempt to redo.
            throw new BlockError(
                    "CAREPLAN_NOT_READY_FOR_REGENERATION",
                    "This order has not finished its first generation yet");
        }

        carePlan.setStatus(CarePlan.Status.PENDING);
        carePlan.setContent(null);
        carePlan.setErrorMessage(null);
        carePlan.setUploaded(false);   // a fresh LLM run replaces any prior manual upload
        carePlan.clearGenerationTiming();   // the old run's timing must not describe the new one (NULL = no data)
        order.setUpdatedBySubject(Actor.subject());
        orderRepository.save(order);
        carePlanRepository.save(carePlan);

        carePlanQueue.enqueue(carePlan.getId());

        return orderMapper.toResponse(order, carePlan);
    }

    /**
     * Replaces a CarePlan's content with manually supplied text, marking it uploaded.
     * Exactly one of `content` (pasted text) or `file` must be provided.
     */
    @Transactional
    @PreAuthorize("hasRole('PHARMACIST')")
    @Audited("CAREPLAN_UPLOADED")
    public OrderResponse uploadCarePlan(Long id, String content, MultipartFile file) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        CarePlan carePlan = carePlanRepository.findByOrderId(id)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));

        ensureCarePlanNotBusy(carePlan);

        String effectiveContent = extractUploadedContent(content, file);

        carePlan.setContent(effectiveContent);
        carePlan.setStatus(CarePlan.Status.COMPLETED);
        carePlan.setErrorMessage(null);
        carePlan.setUploaded(true);
        // No LLM ran, so there is no generation time; also drops the timing of an earlier LLM run.
        carePlan.clearGenerationTiming();
        order.setUpdatedBySubject(Actor.subject());
        orderRepository.save(order);
        versionRecorder.saveAndRecord(carePlan, CarePlanVersion.Source.UPLOADED, Actor.subject());

        return orderMapper.toResponse(order, carePlan);
    }

    private String extractUploadedContent(String content, MultipartFile file) {
        boolean hasText = content != null && !content.isBlank();
        boolean hasFile = file != null && !file.isEmpty();

        if (hasText == hasFile) {
            // Both true (ambiguous) or both false (nothing provided) — either way, reject.
            throw new ValidationError(
                    "CAREPLAN_UPLOAD_INVALID",
                    "Provide either pasted text (content) or a file, not both or neither");
        }

        if (hasFile) {
            try {
                return new String(file.getBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new ValidationError("CAREPLAN_UPLOAD_UNREADABLE", "Could not read the uploaded file");
            }
        }
        return content;
    }

    private boolean sameText(String left, String right) {
        if (left == null || right == null) {
            return left == null && right == null;
        }
        return left.trim().equalsIgnoreCase(right.trim());
    }

    /** Last whitespace-delimited token of a name, used as the surname for similar-name matching. */
    private static String lastNameToken(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String[] parts = name.trim().split("\\s+");
        return parts[parts.length - 1];
    }

    private Provider newProvider(CreateOrderRequest request) {
        Provider provider = new Provider();
        provider.setName(request.getProviderName());
        provider.setNpi(request.getProviderNpi());
        return provider;
    }

    private Patient newPatient(CreateOrderRequest request) {
        Patient patient = new Patient();
        patient.setFirstName(request.getPatientFirstName());
        patient.setLastName(request.getPatientLastName());
        patient.setMrn(request.getPatientMrn());
        patient.setDateOfBirth(request.getPatientDateOfBirth());
        patient.setSex(request.getPatientSex());
        patient.setWeightKg(request.getPatientWeightKg());
        patient.setAllergies(request.getPatientAllergies());
        return patient;
    }

    /**
     * Retrieves an order's status and CarePlan content by order ID.
     *
     * This consolidates the former getCarePlanStatus() and getOrder() methods in
     * OrderController, which had identical logic.
     */
    public OrderResponse getOrderById(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));

        CarePlan carePlan = carePlanRepository.findByOrderId(id)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));

        return orderMapper.toResponse(order, carePlan);
    }

    /**
     * One page of orders. Every filter is optional and they are ANDed; the sort and the page size are checked
     * first (OrderListQueryParser). The repository then runs two SQL statements, whatever the page size.
     *
     * Deliberately no logging here: the filters can be a patient name or an MRN.
     */
    public PagedOrderResponse getOrders(OrderListParams params) {
        OrderListQuery query = OrderListQueryParser.parse(params);
        OrderSearchPage found = orderRepository.search(query);
        List<OrderListItemResponse> results = found.rows().stream()
                .map(orderMapper::toListItemResponse)
                .toList();
        return new PagedOrderResponse(found.total(), query.page(), query.pageSize(), results);
    }

    /**
     * Searches orders by patient name or MRN.
     *
     * This logic previously lived in OrderController's searchOrders() method.
     */
    public List<OrderResponse> searchOrders(String patientName, String mrn) {
        List<Order> orders;

        if (mrn != null && !mrn.isEmpty()) {
            // Search by MRN.
            Patient patient = patientRepository.findByMrn(mrn).orElse(null);
            if (patient != null) {
                orders = orderRepository.findByPatient(patient);
            } else {
                orders = List.of();
            }
        } else if (patientName != null && !patientName.isEmpty()) {
            // Search by patient name with partial matching.
            List<Patient> patients = patientRepository
                    .findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(
                            patientName, patientName);
            orders = patients.stream()
                    .flatMap(patient -> orderRepository.findByPatient(patient).stream())
                    .collect(Collectors.toList());
        } else {
            // Return all orders when no search criteria are supplied.
            orders = orderRepository.findAll();
        }

        return orders.stream()
                .map(this::toOrderResponse)
                .collect(Collectors.toList());
    }

    private OrderResponse toOrderResponse(Order order) {
        CarePlan carePlan = carePlanRepository.findByOrderId(order.getId()).orElse(null);
        return orderMapper.toResponse(order, carePlan);
    }

    /**
     * Returns the small response used by the front end while it polls for an
     * asynchronous CarePlan generation result.
     */
    public CarePlanStatusResponse getCarePlanStatus(Long orderId) {
        orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        CarePlan carePlan = carePlanRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));

        CarePlanStatusResponse response = new CarePlanStatusResponse();
        response.setOrderId(orderId);
        response.setStatus(carePlan.getStatus().name().toLowerCase(Locale.ROOT));

        if (carePlan.getStatus() == CarePlan.Status.COMPLETED) {
            response.setCarePlanPreview(toPreview(carePlan.getContent()));
        } else if (carePlan.getStatus() == CarePlan.Status.FAILED) {
            response.setErrorMessage(carePlan.getErrorMessage());
        }

        return response;
    }

    private String toPreview(String content) {
        if (content == null || content.length() <= CARE_PLAN_PREVIEW_LENGTH) {
            return content;
        }
        return content.substring(0, CARE_PLAN_PREVIEW_LENGTH) + "...";
    }

    /**
     * Prepares downloadable content by validating the CarePlan status and building the file body.
     *
     * This combines the former downloadCarePlan() and buildDownloadContent()
     * methods from OrderController.
     *
     * Returns byte[]; the controller only sets the HTTP response headers.
     */
    @Audited("CAREPLAN_DOWNLOADED")
    public CarePlanDownload downloadCarePlan(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));

        CarePlan carePlan = carePlanRepository.findByOrderId(id)
                .orElseThrow(CarePlanNotReadyException::new);

        if (carePlan.getStatus() != CarePlan.Status.COMPLETED || carePlan.getContent() == null) {
            throw new CarePlanNotReadyException();
        }

        byte[] content = carePlan.getContent().getBytes(StandardCharsets.UTF_8);
        String filename = "careplan_order_" + order.getId() + ".txt";
        return new CarePlanDownload(filename, content);
    }
}

