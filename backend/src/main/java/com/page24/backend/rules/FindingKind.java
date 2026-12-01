package com.page24.backend.rules;

/** What an allergy finding is. */
public enum FindingKind {
    /** A drug of the allergy record (or of its group) is named as something that is given or used. Needs review. */
    CONFLICT,
    /** The plan names the allergy itself ("allergic to penicillin", "avoid ..."). Kept in the result, no review. */
    MENTION,
    /** The plan says the patient has no such allergy, or no drug allergies, while the record has one. Needs review. */
    CONTRADICTS_RECORD
}
