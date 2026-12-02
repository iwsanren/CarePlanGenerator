package com.page24.backend.service;

import com.page24.backend.dto.ReviewState;

/**
 * Which decisions are possible. One place, used both to refuse a request and to tell the page what to offer:
 * <ul>
 *   <li>Only the current version can be decided on: the latest one, while the care plan is COMPLETED. An older version
 *       is not what the care plan says any more; while a regeneration runs there is no content to decide on.</li>
 *   <li>A version nobody decided on can be approved or returned. An approved one can still be returned (the way
 *       back). A returned one is final: the way on is a new version.</li>
 * </ul>
 */
final class ReviewRules {

    private ReviewRules() {
    }

    static boolean canApprove(ReviewState state, boolean current) {
        return current && state == ReviewState.UNREVIEWED;
    }

    static boolean canReturn(ReviewState state, boolean current) {
        return current && state != ReviewState.RETURNED;
    }
}
