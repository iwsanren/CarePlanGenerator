package com.page24.backend.dto;

/** Where a care plan version stands with the pharmacists. */
public enum ReviewState {
    /** No decision yet. */
    UNREVIEWED,
    APPROVED,
    /** Returned with a reason; the way on is a new version (regenerate or upload). */
    RETURNED
}
