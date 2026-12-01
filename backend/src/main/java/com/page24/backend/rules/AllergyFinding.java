package com.page24.backend.rules;

/**
 * One place where the plan or the order touches an allergy of the record.
 *
 * @param kind     what it is
 * @param allergy  the record entry that matched, as read from the record (patient data: never logged)
 * @param term     the drug word found in the plan or on the order, lower case
 * @param location where it was found
 * @param line     the line of the plan, counted from 1; 0 for the order medication
 */
public record AllergyFinding(FindingKind kind, String allergy, String term, FindingLocation location, int line) {

    /** Without the allergy text: that is patient data and must not reach a log through this object. */
    @Override
    public String toString() {
        return "AllergyFinding[kind=" + kind + ", location=" + location + ", line=" + line + "]";
    }

    boolean needsReview() {
        return kind != FindingKind.MENTION;
    }
}
