package com.page24.backend.rules;

import com.page24.backend.service.LocalLLM;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.page24.backend.rules.RequiredSection.GOALS;
import static com.page24.backend.rules.RequiredSection.INTERVENTIONS;
import static com.page24.backend.rules.RequiredSection.MONITORING_PLAN;
import static com.page24.backend.rules.RequiredSection.PROBLEM_LIST;
import static com.page24.backend.rules.SectionResult.EMPTY;
import static com.page24.backend.rules.SectionResult.FOUND;
import static com.page24.backend.rules.SectionResult.MISSING;
import static org.assertj.core.api.Assertions.assertThat;

class SectionCheckTest {

    private static final String FULL = """
            Problem list
            - Need for therapy optimization

            Goals
            - Improve symptom control

            Pharmacist interventions
            - Verify dose

            Monitoring plan
            - Baseline CBC
            """;

    @Test
    @DisplayName("the output of the mock LLM has all four sections")
    void mockOutput() {
        SectionsOutcome outcome = SectionCheck.check(new LocalLLM().generateCarePlan("any"));

        assertThat(outcome.status()).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
        assertThat(results(outcome)).containsExactly(FOUND, FOUND, FOUND, FOUND);
    }

    @Test
    @DisplayName("the sample plan of the demo data has all four sections, under the longer headings")
    void sampleData() {
        String sample = """
                Care Plan for IVIG

                Problem list / Drug therapy problems (DTPs):
                - Need for effective disease management
                - Risk of infusion-related reactions

                Goals (SMART):
                - Primary: Achieve clinical improvement within 4-8 weeks

                Pharmacist interventions / plan:
                - Dosing & Administration
                  • Verify appropriate dose based on indication and patient factors

                - Monitoring during administration
                  • Vital signs q15-30 min during infusion

                Monitoring plan & lab schedule:
                - Before treatment: CBC, CMP, vitals

                Follow-up:
                - Pharmacy follow-up call in 3-5 days
                """;

        assertThat(results(SectionCheck.check(sample))).containsExactly(FOUND, FOUND, FOUND, FOUND);
    }

    // Given a plan with this heading line and one item under it, Then that section is found
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
            "## 1. **Problem List / DTPs**",
            "Problem list / Drug therapy problems (DTPs):",
            "**Problem list:**",
            "Drug therapy problems",
            "1) Problem List",
            "PROBLEM LIST:",
            "# Problem list and DTPs"})
    @DisplayName("headings of the problem list in the usual writing styles")
    void problemListHeadings(String heading) {
        assertThat(SectionCheck.check(heading + "\n- Something").items().get(0))
                .isEqualTo(new SectionItem(PROBLEM_LIST, FOUND));
    }

    @Test
    @DisplayName("the other headings: Goals (SMART), SMART goals, Interventions, Monitoring plan & lab schedule")
    void otherHeadings() {
        String plan = "Goals (SMART):\n- a\nPharmacist interventions / plan:\n- b\nMonitoring plan & lab schedule:\n- c";
        assertThat(results(SectionCheck.check(plan))).containsExactly(MISSING, FOUND, FOUND, FOUND);

        assertThat(results(SectionCheck.check("SMART goals\n- a\nInterventions\n- b\nMonitoring\n- c")))
                .containsExactly(MISSING, FOUND, FOUND, FOUND);
        assertThat(results(SectionCheck.check("Goals：\n- a"))).contains(FOUND);
    }

    @Test
    @DisplayName("a sentence that contains a section name is not a heading")
    void sentencesAreNoHeadings() {
        SectionsOutcome outcome = SectionCheck.check("We will discuss goals later.\n- Improve things");

        assertThat(results(outcome)).containsExactly(MISSING, MISSING, MISSING, MISSING);
    }

    @Test
    @DisplayName("a list item is not a heading, and is content of the section above it")
    void listItemsAreNoHeadings() {
        String plan = "Pharmacist interventions:\n- Monitoring during administration\n* Monitoring\n• Goals";

        assertThat(results(SectionCheck.check(plan))).containsExactly(MISSING, MISSING, FOUND, MISSING);
    }

    @Test
    @DisplayName("a line that only starts like a heading is content")
    void almostHeadings() {
        String plan = "Goals:\nMonitoring during administration\n";

        assertThat(results(SectionCheck.check(plan))).containsExactly(MISSING, FOUND, MISSING, MISSING);
    }

    @Test
    @DisplayName("a heading with nothing under it: as the last line, or followed by another heading")
    void emptySections() {
        assertThat(results(SectionCheck.check(FULL + "Monitoring plan:\n"))).contains(FOUND);
        assertThat(results(SectionCheck.check("Problem list\n- a\nGoals\n- b\nPharmacist interventions\n- c\n"
                + "Monitoring plan:"))).containsExactly(FOUND, FOUND, FOUND, EMPTY);
        assertThat(results(SectionCheck.check("Problem list:\nGoals:\n- b\n\nPharmacist interventions:\n\n"
                + "Monitoring plan:\n   \n"))).containsExactly(EMPTY, FOUND, EMPTY, EMPTY);
    }

    @Test
    @DisplayName("a heading of something else ends the section above it")
    void otherHeadingEndsASection() {
        String plan = "Problem list\n- a\nGoals\n- b\nPharmacist interventions\n- c\n"
                + "Monitoring plan:\nFollow-up:\n- call in 3 days\n";

        assertThat(results(SectionCheck.check(plan))).containsExactly(FOUND, FOUND, FOUND, EMPTY);
    }

    @Test
    @DisplayName("text after the colon on the same line counts as content")
    void sameLineContent() {
        SectionsOutcome outcome = SectionCheck.check("Goals: reduce pain in 2 weeks\nMonitoring plan: weekly CBC");

        assertThat(results(outcome)).containsExactly(MISSING, FOUND, MISSING, FOUND);
    }

    @Test
    @DisplayName("a heading in another language is reported missing")
    void otherLanguage() {
        SectionsOutcome outcome = SectionCheck.check("问题列表\n- 需要优化治疗\n目标\n- 改善症状");

        assertThat(outcome.status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
        assertThat(results(outcome)).containsExactly(MISSING, MISSING, MISSING, MISSING);
    }

    @Test
    @DisplayName("the heading twice: found when either has content")
    void duplicateHeadings() {
        String plan = "Goals:\nProblem list\n- a\nGoals\n- b\n";

        assertThat(results(SectionCheck.check(plan))).containsExactly(FOUND, FOUND, MISSING, MISSING);
    }

    @Test
    @DisplayName("a missing or an empty section means review is needed; all four found means none found")
    void status() {
        assertThat(SectionCheck.check(FULL).status()).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
        assertThat(SectionCheck.check(FULL.replace("Goals", "Aims")).status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
        assertThat(SectionCheck.check(FULL + "Goals:").items()).hasSize(4);
    }

    @Test
    @DisplayName("no text at all: all four missing, not an error")
    void noText() {
        assertThat(results(SectionCheck.check(null))).containsExactly(MISSING, MISSING, MISSING, MISSING);
        assertThat(results(SectionCheck.check(" \n "))).containsExactly(MISSING, MISSING, MISSING, MISSING);
        assertThat(SectionCheck.check("").items()).extracting(SectionItem::section)
                .containsExactly(PROBLEM_LIST, GOALS, INTERVENTIONS, MONITORING_PLAN);
    }

    private static List<SectionResult> results(SectionsOutcome outcome) {
        return outcome.items().stream().map(SectionItem::result).toList();
    }
}
