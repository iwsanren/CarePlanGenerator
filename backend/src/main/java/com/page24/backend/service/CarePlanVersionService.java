package com.page24.backend.service;

import com.page24.backend.allergy.AllergyText;
import com.page24.backend.dto.CarePlanVersionResponse;
import com.page24.backend.dto.CarePlanVersionSummaryResponse;
import com.page24.backend.dto.ReviewResponse;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.exception.CarePlanVersionNotFoundException;
import com.page24.backend.exception.OrderNotFoundException;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import com.page24.backend.repository.CarePlanVersionReviewRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.rules.RuleCheckJson;
import com.page24.backend.rules.RuleCheckResult;
import com.page24.backend.rules.RuleStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Reads the version history of an order's care plan. Who may see the care plan may see its versions. */
@Slf4j
@Service
@PreAuthorize("hasAnyRole('ASSISTANT', 'PHARMACIST')")
@RequiredArgsConstructor
public class CarePlanVersionService {

    private final OrderRepository orderRepository;
    private final CarePlanRepository carePlanRepository;
    private final CarePlanVersionRepository versionRepository;
    private final CarePlanVersionReviewRepository reviewRepository;
    private final CarePlanAllergies allergies;

    /** Newest first, each with the latest decision on it (without the reason); empty before the first content. */
    @Transactional(readOnly = true)
    public List<CarePlanVersionSummaryResponse> listVersions(Long orderId) {
        long carePlanId = carePlanOf(orderId).getId();
        Map<Integer, ReviewResponse> reviews = reviewRepository.findLatestOfCarePlan(carePlanId).stream()
                .collect(Collectors.toMap(review -> review.getVersion().getVersionNo(), ReviewResponse::summary));
        return versionRepository.findSummaries(carePlanId).stream()
                .map(summary -> summary.withReview(reviews.getOrDefault(summary.versionNo(), ReviewResponse.none())))
                .toList();
    }

    /** The version number counts within the order's own care plan, so it cannot reach another order's content. */
    @Transactional(readOnly = true)
    public CarePlanVersionResponse getVersion(Long orderId, int versionNo) {
        CarePlan carePlan = carePlanOf(orderId);
        long carePlanId = carePlan.getId();
        CarePlanVersion version = versionRepository.findByCarePlanIdAndVersionNo(carePlanId, versionNo)
                .orElseThrow(CarePlanVersionNotFoundException::new);
        RuleCheckResult ruleCheck = ruleCheckOf(version);
        ReviewResponse review = reviewRepository.findLatest(version.getId()).map(ReviewResponse::detail)
                .orElse(ReviewResponse.none());
        boolean current = versionNo == versionRepository.highestVersionNo(carePlanId)
                && carePlan.getStatus() == CarePlan.Status.COMPLETED;
        return new CarePlanVersionResponse(version.getVersionNo(), version.getSource(), version.getCreatedAt(),
                version.getCreatedBySubject(), version.getContent(),
                RuleStatus.fromStored(version.getSectionStatus()), RuleStatus.fromStored(version.getAllergyStatus()),
                ruleCheck, allergyRecordChanged(ruleCheck, carePlanId), review,
                ReviewRules.canApprove(review.state(), current), ReviewRules.canReturn(review.state(), current));
    }

    /** A version without a stored result was never checked; a result that cannot be read is not guessed. */
    private RuleCheckResult ruleCheckOf(CarePlanVersion version) {
        if (version.getRuleCheck() == null) {
            return RuleCheckResult.notRun();
        }
        RuleCheckResult result = RuleCheckJson.fromJson(version.getRuleCheck());
        if (result == null) {
            log.warn("The stored rule check of a care plan version could not be read");
        }
        return result;
    }

    /** True when the allergies of the patient are not what the check ran against: its result may be out of date. */
    private Boolean allergyRecordChanged(RuleCheckResult ruleCheck, long carePlanId) {
        if (ruleCheck == null || ruleCheck.rulesVersion() == 0 || ruleCheck.allergy().status() == RuleStatus.ERROR) {
            return null;
        }
        return !AllergyText.same(ruleCheck.allergy().checkedRecord(), allergies.of(carePlanId).allergies());
    }

    private CarePlan carePlanOf(Long orderId) {
        if (!orderRepository.existsById(orderId)) {
            throw new OrderNotFoundException(orderId);
        }
        return carePlanRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));
    }
}
