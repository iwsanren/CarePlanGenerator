package com.page24.backend.dto;

import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.rules.RuleStatus;

import java.time.Instant;

/**
 * One entry of a care plan's version list. No content.
 *
 * @param createdBy     the account id of whoever uploaded it, or "system" for generated content
 * @param sectionStatus what the check of the four sections found; NOT_CHECKED for a version written before the checks
 * @param allergyStatus what the allergy check found; NOT_CHECKED for a version written before the checks, or when
 *                      there was nothing to check against. A reminder for the pharmacist, never a clearance.
 * @param review        the latest decision on this version, without its reason
 */
public record CarePlanVersionSummaryResponse(
        int versionNo, CarePlanVersion.Source source, Instant createdAt, String createdBy,
        RuleStatus sectionStatus, RuleStatus allergyStatus, ReviewResponse review) {

    /** For the query of the repository, which reads the statuses as the text stored in the columns. */
    public CarePlanVersionSummaryResponse(int versionNo, CarePlanVersion.Source source, Instant createdAt,
                                          String createdBy, String sectionStatus, String allergyStatus) {
        this(versionNo, source, createdAt, createdBy, RuleStatus.fromStored(sectionStatus),
                RuleStatus.fromStored(allergyStatus), ReviewResponse.none());
    }

    public CarePlanVersionSummaryResponse withReview(ReviewResponse newReview) {
        return new CarePlanVersionSummaryResponse(
                versionNo, source, createdAt, createdBy, sectionStatus, allergyStatus, newReview);
    }
}
