package com.page24.backend.allergy;

/**
 * What an order for an existing patient does with the allergies entered on it. The record is never overwritten:
 * it is only filled when it is empty and the request identifies the patient fully.
 */
public enum ExistingPatientAllergies {

    /** Nothing was entered, or it says what the record already says. */
    UNCHANGED,
    /** The record is empty and the identity is confirmed: write the record. */
    FILL_RECORD,
    /** The record is empty but this may not be the same person: keep the entry on the order. */
    KEEP_ON_ORDER_UNCONFIRMED,
    /** The entry differs from the record: keep it on the order. */
    KEEP_ON_ORDER_DIFFERENT;

    /**
     * @param identityConfirmed the name matches and the request states a date of birth equal to the patient's
     */
    public static ExistingPatientAllergies decide(String recorded, String entered, boolean identityConfirmed) {
        if (AllergyText.items(entered).isEmpty()) {
            return UNCHANGED;
        }
        if (AllergyText.items(recorded).isEmpty()) {
            return identityConfirmed ? FILL_RECORD : KEEP_ON_ORDER_UNCONFIRMED;
        }
        return AllergyText.same(recorded, entered) ? UNCHANGED : KEEP_ON_ORDER_DIFFERENT;
    }
}
