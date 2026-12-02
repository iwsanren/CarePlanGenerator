package com.page24.backend.dto;

import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.rules.RuleCheckResult;
import com.page24.backend.rules.RuleStatus;

import java.time.Instant;

/**
 * One version of a care plan with its content, the result of the rule checks that ran when it was written, and the
 * decision on it.
 *
 * @param ruleCheck            the full result; for a version written before the checks existed a result that says
 *                             NOT_CHECKED with the reason CHECK_NOT_RUN; null only when the stored result is damaged
 * @param allergyRecordChanged true when the patient's allergies are no longer what the check ran against, so that the
 *                             result may be out of date; null when there is no result to compare with
 * @param review               the latest decision on this version, with its reason
 * @param canApprove           the version is the current one, the care plan is COMPLETED and nobody decided yet
 * @param canReturn            the version is the current one, the care plan is COMPLETED and it is not returned yet
 */
public record CarePlanVersionResponse(
        int versionNo, CarePlanVersion.Source source, Instant createdAt, String createdBy, String content,
        RuleStatus sectionStatus, RuleStatus allergyStatus, RuleCheckResult ruleCheck,
        Boolean allergyRecordChanged, ReviewResponse review, boolean canApprove, boolean canReturn) {

    /** Leaves the content out: it is patient data and must not reach a log through this object. */
    @Override
    public String toString() {
        return "CarePlanVersionResponse[versionNo=" + versionNo + ", source=" + source
                + ", createdAt=" + createdAt + "]";
    }
}
