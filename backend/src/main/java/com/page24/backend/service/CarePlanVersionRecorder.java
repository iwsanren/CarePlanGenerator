package com.page24.backend.service;

import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only place that writes care plan versions. Every code path that gives a care plan new content goes through it,
 * in the same transaction as that change, so there is no content without a version and no version without the
 * content. A path that writes content with SQL (the Kafka consumer) has to call it too: no entity hook would run.
 */
@Component
@RequiredArgsConstructor
public class CarePlanVersionRecorder {

    /** Who generated content belongs to: the worker, never the employee who asked for it. */
    static final String SYSTEM_ACTOR = "system";

    private final CarePlanRepository carePlanRepository;
    private final CarePlanVersionRepository versionRepository;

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
        versionRepository.lockCarePlan(carePlanId);
        int versionNo = versionRepository.highestVersionNo(carePlanId) + 1;
        versionRepository.saveAndFlush(new CarePlanVersion(
                carePlanRepository.getReferenceById(carePlanId), versionNo, source, content, createdBy));
    }
}
