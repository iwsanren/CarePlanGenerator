package com.page24.backend.rules;

import java.util.List;

/**
 * Everything the rule checks say about one version of a care plan. It is a reminder for the pharmacist, not a
 * decision: nothing in it blocks or approves anything.
 *
 * @param rulesVersion the version of these rules, so that a result can be read later against the rules it came from;
 *                     0 for a version that was never checked
 * @param sections     the section check
 * @param allergy      the allergy check
 */
public record RuleCheckResult(int rulesVersion, SectionsOutcome sections, AllergyOutcome allergy) {

    /** What a version written before the checks existed has: not checked, and not "nothing found". */
    public static RuleCheckResult notRun() {
        return new RuleCheckResult(0, new SectionsOutcome(RuleStatus.NOT_CHECKED, List.of()),
                AllergyOutcome.notChecked(NotCheckedReason.CHECK_NOT_RUN, "", 0));
    }

    /** What is stored when the checks themselves failed. */
    public static RuleCheckResult error() {
        return new RuleCheckResult(CarePlanRuleChecker.RULES_VERSION, new SectionsOutcome(RuleStatus.ERROR, List.of()),
                new AllergyOutcome(RuleStatus.ERROR, null, "", 0, 0, false, List.of()));
    }
}
