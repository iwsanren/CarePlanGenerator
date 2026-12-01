package com.page24.backend.rules;

/**
 * The outcome of one group of checks. There is deliberately no "passed" or "safe": a check can only report that it
 * found nothing, and that is a statement about its own rules, not about the patient.
 */
public enum RuleStatus {
    /** Something needs a pharmacist's attention. */
    REVIEW_NEEDED,
    /** Everything was checked and nothing was found. */
    NO_ISSUE_FOUND,
    /** Part of the allergy record could not be read; what could be read gave no finding. */
    PARTIALLY_CHECKED,
    /** The check did not run, or had nothing to check against; the reason says which. */
    NOT_CHECKED,
    /** The check itself failed. */
    ERROR;

    /**
     * The status as stored in a column. A version written before the checks existed has none, and is NOT_CHECKED,
     * never "nothing found". A value this code does not know is ERROR, so that it cannot read as good news.
     */
    public static RuleStatus fromStored(String stored) {
        if (stored == null) {
            return NOT_CHECKED;
        }
        try {
            return valueOf(stored);
        } catch (IllegalArgumentException unknown) {
            return ERROR;
        }
    }
}
