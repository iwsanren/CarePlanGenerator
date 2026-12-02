package com.page24.backend.service;

import com.page24.backend.dto.PatientAllergiesResponse;
import com.page24.backend.exception.OrderNotFoundException;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The allergies of the patient of an order's care plan, for the version page. Who may see the order may see them. */
@Service
@PreAuthorize("hasAnyRole('ASSISTANT', 'PHARMACIST')")
@RequiredArgsConstructor
public class CarePlanAllergyService {

    private final OrderRepository orderRepository;
    private final CarePlanRepository carePlanRepository;
    private final CarePlanAllergies allergies;

    @Transactional(readOnly = true)
    public PatientAllergiesResponse allergiesOf(Long orderId) {
        if (!orderRepository.existsById(orderId)) {
            throw new OrderNotFoundException(orderId);
        }
        long carePlanId = carePlanRepository.findIdByOrderId(orderId)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));
        return allergies.detailsOf(carePlanId);
    }
}
