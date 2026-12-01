package com.page24.backend.rules;

import com.page24.backend.service.LocalLLM;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The status of the allergy check, what is not checked and why, and the cut-off of long result lists. */
class CarePlanRuleCheckerTest {

    private static final String FULL = new LocalLLM().generateCarePlan("any");

    private final CarePlanRuleChecker checker = new CarePlanRuleChecker();

    @Test
    @DisplayName("a result carries the version of the rules")
    void rulesVersion() {
        assertThat(checker.check(FULL, null, "Penicillin").rulesVersion())
                .isEqualTo(CarePlanRuleChecker.RULES_VERSION);
    }

    @Test
    @DisplayName("nothing found: NO_ISSUE_FOUND, with the record it was checked against")
    void nothingFound() {
        AllergyOutcome outcome = checker.check(FULL, "IVIG", "Penicillin (hives)").allergy();

        assertThat(outcome.status()).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
        assertThat(outcome.reason()).isNull();
        assertThat(outcome.checkedRecord()).isEqualTo("Penicillin (hives)");
        assertThat(outcome.findings()).isEmpty();
        assertThat(outcome.totalFindings()).isZero();
        assertThat(outcome.truncated()).isFalse();
    }

    @Test
    @DisplayName("only mentions: the plan names the allergy, nothing needs review")
    void mentionsOnly() {
        AllergyOutcome outcome = checker.check("Patient is allergic to penicillin.", null, "Penicillin").allergy();

        assertThat(outcome.status()).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
        assertThat(outcome.findings()).extracting(AllergyFinding::kind).containsExactly(FindingKind.MENTION);
    }

    @Test
    @DisplayName("a conflict, a contradiction and a drug on the order each need review")
    void reviewNeeded() {
        assertThat(checker.check("Start amoxicillin", null, "Penicillin").allergy().status())
                .isEqualTo(RuleStatus.REVIEW_NEEDED);
        assertThat(checker.check("Patient denies penicillin allergy.", null, "Penicillin").allergy().status())
                .isEqualTo(RuleStatus.REVIEW_NEEDED);
        assertThat(checker.check(FULL, "Augmentin", "Penicillin").allergy().status())
                .isEqualTo(RuleStatus.REVIEW_NEEDED);
    }

    @Test
    @DisplayName("the findings that need review come before the mentions")
    void reviewFirst() {
        String plan = "Allergic to penicillin.\nStart amoxicillin.";

        assertThat(checker.check(plan, null, "Penicillin").allergy().findings())
                .extracting(AllergyFinding::kind).containsExactly(FindingKind.CONFLICT, FindingKind.MENTION);
    }

    @Test
    @DisplayName("part of the record unreadable: PARTIALLY_CHECKED, or REVIEW_NEEDED when something was found")
    void partlyChecked() {
        AllergyOutcome clean = checker.check(FULL, null, "Penicillin; 某种中药").allergy();
        AllergyOutcome found = checker.check("Start amoxicillin", null, "Penicillin; 某种中药").allergy();

        assertThat(clean.status()).isEqualTo(RuleStatus.PARTIALLY_CHECKED);
        assertThat(clean.unreadableEntries()).isEqualTo(1);
        assertThat(found.status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
        assertThat(found.unreadableEntries()).isEqualTo(1);
    }

    @Test
    @DisplayName("no record, \"none known\" or nothing readable: NOT_CHECKED, with the reason")
    void notChecked() {
        assertNotChecked(null, NotCheckedReason.NO_ALLERGY_RECORD);
        assertNotChecked("  ", NotCheckedReason.NO_ALLERGY_RECORD);
        assertNotChecked("Not documented", NotCheckedReason.NO_ALLERGY_RECORD);
        assertNotChecked("NKDA", NotCheckedReason.NO_KNOWN_ALLERGIES);
        assertNotChecked("None known; n/a", NotCheckedReason.NO_KNOWN_ALLERGIES);
        assertNotChecked("had a rash after some antibiotic", NotCheckedReason.UNREADABLE_RECORD);
        assertNotChecked("Known allergies, not specified", NotCheckedReason.UNREADABLE_RECORD);
        // "none known" next to something unreadable is not "none known"
        assertNotChecked("NKDA; 某种中药", NotCheckedReason.UNREADABLE_RECORD);
    }

    @Test
    @DisplayName("a record of \"none known\" and a plan that says so: nothing to compare, nothing reported")
    void noneKnownAndAPlanThatAgrees() {
        assertThat(checker.check("No known drug allergies.", null, "NKDA").allergy().findings()).isEmpty();
    }

    @Test
    @DisplayName("more than 100 findings: the list is cut, the status is worked out from all of them")
    void cutOff() {
        String plan = lines(150, i -> "Allergic to penicillin " + i) + "\nStart amoxicillin\nGive ampicillin\nGive zosyn";

        AllergyOutcome outcome = checker.check(plan, null, "Penicillin").allergy();

        assertThat(outcome.totalFindings()).isEqualTo(153);
        assertThat(outcome.findings()).hasSize(100);
        assertThat(outcome.truncated()).isTrue();
        assertThat(outcome.status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
        // the conflicts at the end of the plan are kept, the mentions give way
        assertThat(outcome.findings()).extracting(AllergyFinding::kind)
                .startsWith(FindingKind.CONFLICT, FindingKind.CONFLICT, FindingKind.CONFLICT)
                .filteredOn(kind -> kind == FindingKind.MENTION).hasSize(97);
    }

    @Test
    @DisplayName("only mentions beyond the limit: cut, and still nothing that needs review")
    void cutOffMentionsOnly() {
        AllergyOutcome outcome = checker.check(lines(120, i -> "Allergic to penicillin " + i), null, "Penicillin")
                .allergy();

        assertThat(outcome.totalFindings()).isEqualTo(120);
        assertThat(outcome.findings()).hasSize(100);
        assertThat(outcome.truncated()).isTrue();
        assertThat(outcome.status()).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
    }

    @Test
    @DisplayName("conflicts and contradictions beyond the limit: no mention is kept, and the cut is reported")
    void cutOffReviewItems() {
        String plan = lines(60, i -> "Start amoxicillin " + i) + "\n" + lines(60, i -> "No penicillin allergy " + i)
                + "\n" + lines(20, i -> "Allergic to penicillin " + i);

        AllergyOutcome outcome = checker.check(plan, null, "Penicillin").allergy();

        assertThat(outcome.totalFindings()).isEqualTo(140);
        assertThat(outcome.findings()).hasSize(100).extracting(AllergyFinding::kind)
                .doesNotContain(FindingKind.MENTION).contains(FindingKind.CONFLICT, FindingKind.CONTRADICTS_RECORD);
        assertThat(outcome.truncated()).isTrue();
        assertThat(outcome.status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
    }

    @Test
    @DisplayName("exactly 100 findings are not cut")
    void exactlyTheLimit() {
        AllergyOutcome outcome = checker.check(lines(100, i -> "Start amoxicillin " + i), null, "Penicillin")
                .allergy();

        assertThat(outcome.findings()).hasSize(100);
        assertThat(outcome.truncated()).isFalse();
    }

    @Test
    @DisplayName("the two checks are independent: sections are checked without a record, and the other way round")
    void bothChecksRun() {
        RuleCheckResult withoutRecord = checker.check("Goals:\n- a", null, null);
        RuleCheckResult withRecord = checker.check(FULL, null, "Penicillin");

        assertThat(withoutRecord.sections().status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
        assertThat(withoutRecord.allergy().status()).isEqualTo(RuleStatus.NOT_CHECKED);
        assertThat(withRecord.sections().status()).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
    }

    private void assertNotChecked(String record, NotCheckedReason reason) {
        AllergyOutcome outcome = checker.check("Start amoxicillin", "Augmentin", record).allergy();

        assertThat(outcome.status()).as(record).isEqualTo(RuleStatus.NOT_CHECKED);
        assertThat(outcome.reason()).as(record).isEqualTo(reason);
        assertThat(outcome.findings()).as(record).isEmpty();
    }

    private static String lines(int count, IntFunction<String> line) {
        return IntStream.range(0, count).mapToObj(line).collect(Collectors.joining("\n"));
    }
}
