package com.page24.backend.rules;

/**
 * Everything the rule checks say about one version of a care plan. It is a reminder for the pharmacist, not a
 * decision: nothing in it blocks or approves anything.
 *
 * @param rulesVersion the version of these rules, so that a result can be read later against the rules it came from
 * @param sections     the section check
 * @param allergy      the allergy check
 */
public record RuleCheckResult(int rulesVersion, SectionsOutcome sections, AllergyOutcome allergy) {
}
