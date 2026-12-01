package com.page24.backend.service;

import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import com.page24.backend.rules.CarePlanRuleChecker;
import com.page24.backend.rules.RuleCheckJson;
import com.page24.backend.rules.RuleCheckResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only place that writes care plan versions. Every code path that gives a care plan new content goes through it,
 * in the same transaction as that change, so there is no content without a version and no version without the
 * content. A path that writes content with SQL (the Kafka consumer) has to call it too: no entity hook would run.
 *
 * <p>The rule checks run here too, so every version has the result of the rules as they were when it was written, in
 * the same row. What they need from the database is read first, outside any try block: a failing query must fail the
 * transaction like any other. Only the checker, which touches no database, is wrapped: if it throws, the version is
 * written with the status ERROR. A check never makes a generation or an upload fail.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CarePlanVersionRecorder {

    /** Who generated content belongs to: the worker, never the employee who asked for it. */
    static final String SYSTEM_ACTOR = "system";

    private final CarePlanRepository carePlanRepository;
    private final CarePlanVersionRepository versionRepository;
    private final CarePlanAllergies allergies;
    private final CarePlanRuleChecker ruleChecker;

    /** Saves the care plan and records its content as a new version, in one transaction. */
    @Transactional
    public void saveAndRecord(CarePlan carePlan, CarePlanVersion.Source source, String createdBy) {
        // Flushed first: the care plan and order rows are then locked in the same order as in every other change.
        carePlanRepository.saveAndFlush(carePlan);
        record(carePlan.getId(), carePlan.getContent(), source, createdBy);
    }

    /**
     * Records content that the caller's transaction has just written to the care plan. Without content there is no
     * version.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(long carePlanId, String content, CarePlanVersion.Source source, String createdBy) {
        if (content == null) {
            return;
        }
        // Reads, outside the try block of the checks.
        CarePlanAllergies.Context context = allergies.of(carePlanId);
        RuleCheckResult result = check(carePlanId, content, context);

        versionRepository.lockCarePlan(carePlanId);
        int versionNo = versionRepository.highestVersionNo(carePlanId) + 1;
        versionRepository.saveAndFlush(new CarePlanVersion(
                carePlanRepository.getReferenceById(carePlanId), versionNo, source, content, createdBy,
                result.sections().status().name(), result.allergy().status().name(), RuleCheckJson.toJson(result)));
    }

    /** No database in here. Whatever goes wrong becomes the status ERROR; only its class and the id are logged. */
    private RuleCheckResult check(long carePlanId, String content, CarePlanAllergies.Context context) {
        try {
            return ruleChecker.check(content, context.medicationName(), context.allergies());
        } catch (RuntimeException | StackOverflowError failure) {
            log.warn("Rule check of care plan {} failed: {}", carePlanId, failure.getClass().getSimpleName());
            return RuleCheckResult.error();
        }
    }
}
