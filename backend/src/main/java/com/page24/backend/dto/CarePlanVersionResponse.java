package com.page24.backend.dto;

import com.page24.backend.entity.CarePlanVersion;

import java.time.Instant;

/** One version of a care plan with its content. */
public record CarePlanVersionResponse(
        int versionNo, CarePlanVersion.Source source, Instant createdAt, String createdBy, String content) {

    /** Leaves the content out: it is patient data and must not reach a log through this object. */
    @Override
    public String toString() {
        return "CarePlanVersionResponse[versionNo=" + versionNo + ", source=" + source
                + ", createdAt=" + createdAt + "]";
    }
}
