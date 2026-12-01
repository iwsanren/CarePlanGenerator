package com.page24.backend.rules;

/** Why an allergy check did not look at the plan. */
public enum NotCheckedReason {
    /** A version written before the checks existed; it is never checked afterwards. */
    CHECK_NOT_RUN,
    /** The patient has no allergy record (empty, "unknown", "not documented"). */
    NO_ALLERGY_RECORD,
    /** The record says there are no known allergies, so there is nothing to compare with. */
    NO_KNOWN_ALLERGIES,
    /** The record has entries, but none of them could be read. */
    UNREADABLE_RECORD
}
