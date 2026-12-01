package com.page24.backend.repository;

/**
 * What the rule checks need to know about the order and the patient of a care plan. The allergy text is patient data.
 *
 * @param patientId        the patient
 * @param patientAllergies the allergy field of the patient record, may be null
 * @param medicationName   the medication of the order
 */
public record CarePlanPatientContext(Long patientId, String patientAllergies, String medicationName) {

    /** Without the allergy text: it must not reach a log through this object. */
    @Override
    public String toString() {
        return "CarePlanPatientContext[patientId=" + patientId + "]";
    }
}
