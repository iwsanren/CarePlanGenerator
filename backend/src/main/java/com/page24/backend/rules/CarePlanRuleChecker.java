package com.page24.backend.rules;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The rule checks of a care plan: are the four sections there, and does the plan or the order touch an allergy of the
 * patient. It is a reminder for the pharmacist and says nothing about whether the plan is right. It never calls an
 * LLM, never touches the database (the caller reads the allergies and the medication) and has no transaction of its
 * own; the text it reads is patient data and is never logged.
 */
@Component
public class CarePlanRuleChecker {

    /** Bumped whenever the rules change, so that a stored result can be read against the rules it came from. */
    public static final int RULES_VERSION = 1;

    /** At most this many findings are kept in a result; the status is worked out from all of them before. */
    static final int MAX_FINDINGS = 100;

    /**
     * @param content    the text of the plan
     * @param medication the medication of the order, may be null
     * @param allergies  the allergies of the patient as one text (the record together with what orders reported)
     */
    public RuleCheckResult check(String content, String medication, String allergies) {
        return new RuleCheckResult(RULES_VERSION, SectionCheck.check(content),
                allergyCheck(content, medication, allergies));
    }

    private static AllergyOutcome allergyCheck(String content, String medication, String allergies) {
        String checked = allergies == null ? "" : allergies.trim();
        AllergyRecord record = AllergyRecord.parse(allergies);
        if (record.entries().isEmpty()) {
            return AllergyOutcome.notChecked(whyNothingToCheck(record), checked, record.unreadable());
        }
        List<AllergyFinding> all = AllergyConflictCheck.findings(content, medication, record.entries());
        RuleStatus status = statusOf(all, record.unreadable());
        // the ones that need a look first, so that cutting the list never drops one of them for a mention
        List<AllergyFinding> ordered = new ArrayList<>(all.stream().filter(AllergyFinding::needsReview).toList());
        ordered.addAll(all.stream().filter(finding -> !finding.needsReview()).toList());
        List<AllergyFinding> kept = ordered.stream().limit(MAX_FINDINGS).toList();
        return new AllergyOutcome(status, null, checked, record.unreadable(), all.size(),
                kept.size() < all.size(), kept);
    }

    private static NotCheckedReason whyNothingToCheck(AllergyRecord record) {
        if (record.unreadable() > 0) {
            return NotCheckedReason.UNREADABLE_RECORD;
        }
        return record.noneKnown() ? NotCheckedReason.NO_KNOWN_ALLERGIES : NotCheckedReason.NO_ALLERGY_RECORD;
    }

    private static RuleStatus statusOf(List<AllergyFinding> findings, int unreadable) {
        if (findings.stream().anyMatch(AllergyFinding::needsReview)) {
            return RuleStatus.REVIEW_NEEDED;
        }
        return unreadable > 0 ? RuleStatus.PARTIALLY_CHECKED : RuleStatus.NO_ISSUE_FOUND;
    }
}
