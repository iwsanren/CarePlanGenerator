package com.page24.backend.dto;

import com.page24.backend.entity.CarePlanVersionReview;

import java.time.Instant;

/**
 * The latest decision on a version.
 *
 * @param state              UNREVIEWED when there is none; then the other fields are null
 * @param reviewedBy         the account id of the pharmacist who decided
 * @param returnReason       why it was returned; only in the detail of a version, never in a list or in the answer to
 *                           a decision. It can contain patient data.
 * @param checksAcknowledged for an approval: whether the reviewer confirmed to have seen the check results
 */
public record ReviewResponse(ReviewState state, String reviewedBy, Instant reviewedAt, String returnReason,
                             Boolean checksAcknowledged) {

    public static ReviewResponse none() {
        return new ReviewResponse(ReviewState.UNREVIEWED, null, null, null, null);
    }

    /** With the reason and the acknowledgement: for the detail of one version. */
    public static ReviewResponse detail(CarePlanVersionReview review) {
        return new ReviewResponse(stateOf(review), review.getReviewerSubject(), review.getDecidedAt(),
                review.getReason(), review.getChecksAcknowledged());
    }

    /** Without the reason: for lists and for the answer to a decision. */
    public static ReviewResponse summary(CarePlanVersionReview review) {
        return new ReviewResponse(stateOf(review), review.getReviewerSubject(), review.getDecidedAt(), null, null);
    }

    public static ReviewState stateOf(CarePlanVersionReview review) {
        return review.getDecision() == CarePlanVersionReview.Decision.APPROVED
                ? ReviewState.APPROVED : ReviewState.RETURNED;
    }

    /** Leaves the reason out: it must not reach a log through this object. */
    @Override
    public String toString() {
        return "ReviewResponse[state=" + state + ", reviewedAt=" + reviewedAt + "]";
    }
}
