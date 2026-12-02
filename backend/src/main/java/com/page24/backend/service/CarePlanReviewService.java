package com.page24.backend.service;

import com.page24.backend.dto.ReviewResponse;
import com.page24.backend.dto.ReviewState;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.entity.CarePlanVersionReview;
import com.page24.backend.exception.BlockError;
import com.page24.backend.exception.CarePlanVersionNotFoundException;
import com.page24.backend.exception.OrderNotFoundException;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import com.page24.backend.repository.CarePlanVersionReviewRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.security.Actor;
import com.page24.backend.security.Audited;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A pharmacist approves a care plan version, or returns it with a reason. The rules are in {@link ReviewRules}.
 *
 * <p>Both methods first lock the care plan row, the lock that the writers of versions take too, and only then read
 * what the decision depends on (is this still the latest version, is the care plan still COMPLETED, what was decided
 * before). A regeneration, an upload or a second reviewer at the same moment therefore decides before or after, never
 * between the check and the write. The person who uploaded a version may approve it.
 *
 * <p>The audit event holds who, when and which order, as for every other action. The reason of a return is stored in
 * the review row only: it can contain patient data, so it is never audited, logged or repeated in an error.
 */
@Service
@PreAuthorize("hasRole('PHARMACIST')")
@RequiredArgsConstructor
public class CarePlanReviewService {

    static final int MAX_REASON_LENGTH = 1000;

    private final OrderRepository orderRepository;
    private final CarePlanRepository carePlanRepository;
    private final CarePlanVersionRepository versionRepository;
    private final CarePlanVersionReviewRepository reviewRepository;

    /** The first argument is the order id: the audit aspect takes it as the target of the event. */
    @Transactional
    @Audited("CAREPLAN_VERSION_APPROVED")
    public ReviewResponse approve(Long orderId, int versionNo, boolean checksAcknowledged) {
        Target target = lockedTarget(orderId, versionNo);
        if (!ReviewRules.canApprove(target.state(), true)) {
            throw stateInvalid();
        }
        return ReviewResponse.summary(reviewRepository.saveAndFlush(
                CarePlanVersionReview.approval(target.version(), Actor.subject(), checksAcknowledged)));
    }

    @Transactional
    @Audited("CAREPLAN_VERSION_RETURNED")
    public ReviewResponse returnVersion(Long orderId, int versionNo, String reason) {
        String text = reason == null ? "" : reason.strip();
        if (text.isEmpty()) {
            throw new ValidationError("RETURN_REASON_REQUIRED", "A reason is required to return a version");
        }
        if (text.length() > MAX_REASON_LENGTH) {
            throw new ValidationError("RETURN_REASON_TOO_LONG",
                    "The reason is too long: at most " + MAX_REASON_LENGTH + " characters");
        }
        Target target = lockedTarget(orderId, versionNo);
        if (!ReviewRules.canReturn(target.state(), true)) {
            throw stateInvalid();
        }
        return ReviewResponse.summary(reviewRepository.saveAndFlush(
                CarePlanVersionReview.returned(target.version(), Actor.subject(), text)));
    }

    private record Target(CarePlanVersion version, ReviewState state) {
    }

    /** Locks the care plan, then checks that the version exists and is the current one. */
    private Target lockedTarget(Long orderId, int versionNo) {
        if (!orderRepository.existsById(orderId)) {
            throw new OrderNotFoundException(orderId);
        }
        long carePlanId = carePlanRepository.findIdByOrderId(orderId)
                .orElseThrow(() -> new ValidationError("CAREPLAN_NOT_FOUND", "CarePlan not found"));
        versionRepository.lockCarePlan(carePlanId);

        CarePlanVersion version = versionRepository.findByCarePlanIdAndVersionNo(carePlanId, versionNo)
                .orElseThrow(CarePlanVersionNotFoundException::new);
        // Statements of their own, after the lock: what a writer committed while this waited is seen.
        boolean current = versionNo == versionRepository.highestVersionNo(carePlanId)
                && carePlanRepository.findStatusById(carePlanId).orElse(null) == CarePlan.Status.COMPLETED;
        if (!current) {
            throw new BlockError("CAREPLAN_VERSION_NOT_CURRENT",
                    "This version is no longer the current version of the care plan");
        }
        ReviewState state = reviewRepository.findLatest(version.getId())
                .map(ReviewResponse::stateOf)
                .orElse(ReviewState.UNREVIEWED);
        return new Target(version, state);
    }

    private static BlockError stateInvalid() {
        return new BlockError("CAREPLAN_VERSION_STATE_INVALID",
                "This version cannot be decided on in its current state");
    }
}
