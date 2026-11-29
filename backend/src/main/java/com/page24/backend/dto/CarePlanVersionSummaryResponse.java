package com.page24.backend.dto;

import com.page24.backend.entity.CarePlanVersion;

import java.time.Instant;

/**
 * One entry of a care plan's version list. No content.
 *
 * @param createdBy the account id of whoever uploaded it, or "system" for generated content
 */
public record CarePlanVersionSummaryResponse(
        int versionNo, CarePlanVersion.Source source, Instant createdAt, String createdBy) {
}
