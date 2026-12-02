package com.page24.backend.dto;

import java.util.List;

/**
 * The allergies of the patient of a care plan, as the rule checks read them. Patient data.
 *
 * @param patientRecord    the allergy field of the patient record, null when empty
 * @param reportedByOrders what the patient's orders reported that was never written to the record, oldest first
 * @param combined         the record together with those values ({@code AllergyText.combine}), null when empty
 */
public record PatientAllergiesResponse(String patientRecord, List<String> reportedByOrders, String combined) {

    @Override
    public String toString() {
        return "PatientAllergiesResponse[]";
    }
}
