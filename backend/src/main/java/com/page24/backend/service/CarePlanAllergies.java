package com.page24.backend.service;

import com.page24.backend.allergy.AllergyText;
import com.page24.backend.repository.CarePlanPatientContext;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Reads, for a care plan, the medication of its order and the allergies of its patient: the record together with what
 * orders reported that was never written to it. Reads only, in the transaction of the caller. The text is patient data
 * and must not be logged.
 */
@Component
@RequiredArgsConstructor
public class CarePlanAllergies {

    /** What the rule checks are run against. */
    public record Context(String medicationName, String allergies) {

        @Override
        public String toString() {
            return "Context[]";
        }
    }

    private final CarePlanRepository carePlanRepository;
    private final OrderRepository orderRepository;

    public Context of(long carePlanId) {
        CarePlanPatientContext patient = carePlanRepository.findPatientContext(carePlanId).orElse(null);
        if (patient == null) {
            return new Context(null, null);
        }
        String allergies = AllergyText.combine(
                patient.patientAllergies(), orderRepository.findReportedAllergies(patient.patientId()));
        return new Context(patient.medicationName(), allergies);
    }
}
