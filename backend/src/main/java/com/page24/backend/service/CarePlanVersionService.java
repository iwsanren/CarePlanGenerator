package com.page24.backend.service;

import com.page24.backend.dto.CarePlanVersionResponse;
import com.page24.backend.dto.CarePlanVersionSummaryResponse;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.exception.CarePlanVersionNotFoundException;
import com.page24.backend.exception.OrderNotFoundException;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import com.page24.backend.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Reads the version history of an order's care plan. Who may see the care plan may see its versions. */
@Service
@PreAuthorize("hasAnyRole('ASSISTANT', 'PHARMACIST')")
@RequiredArgsConstructor
public class CarePlanVersionService {

    private final OrderRepository orderRepository;
    private final CarePlanRepository carePlanRepository;
    private final CarePlanVersionRepository versionRepository;

    /** Newest first; empty while the care plan has never had content. */
    @Transactional(readOnly = true)
    public List<CarePlanVersionSummaryResponse> listVersions(Long orderId) {
        return versionRepository.findSummaries(carePlanOf(orderId).getId());
    }

    /** The version number counts within the order's own care plan, so it cannot reach another order's content. */
    @Transactional(readOnly = true)
    public CarePlanVersionResponse getVersion(Long orderId, int versionNo) {
        CarePlanVersion version = versionRepository
                .findByCarePlanIdAndVersionNo(carePlanOf(orderId).getId(), versionNo)
                .orElseThrow(CarePlanVersionNotFoundException::new);
        return new CarePlanVersionResponse(version.getVersionNo(), version.getSource(), version.getCreatedAt(),
                version.getCreatedBySubject(), version.getContent());
    }

    private CarePlan carePlanOf(Long orderId) {
        if (!orderRepository.existsById(orderId)) {
            throw new OrderNotFoundException(orderId);
        }
        return carePlanRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));
    }
}
