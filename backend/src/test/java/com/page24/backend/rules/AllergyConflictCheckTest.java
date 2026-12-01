package com.page24.backend.rules;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The allergy rules, one case per line of the agreed list of examples: what the plan says, against which allergy
 * record, and what comes out. A result is written "KIND term"; several are separated by a semicolon.
 */
class AllergyConflictCheckTest {

    private final CarePlanRuleChecker checker = new CarePlanRuleChecker();

    // Given an allergy record and a plan, When it is checked, Then these findings (in any order) come out
    @ParameterizedTest(name = "[{index}] {0} / {1}")
    @CsvSource(delimiter = '|', textBlock = """
            # a drug of the group, given or used, is a conflict
            Penicillin      | Start amoxicillin 500 mg                                | CONFLICT amoxicillin
            Diphenhydramine | Diphenhydramine 25 mg before infusion                   | CONFLICT diphenhydramine
            IVIG            | Infuse immune globulin 400 mg/kg                         | CONFLICT immune globulin
            NSAID           | Give NSAIDs for pain                                     | CONFLICT nsaids
            Penicillin      | PENICILLIN V given daily                                | CONFLICT penicillin
            Amoxicillin     | Amoxicillin was discontinued last year                  | CONFLICT amoxicillin
            Amoxicillin     | Monitor for hypersensitivity to amoxicillin.            | CONFLICT amoxicillin
            Penicillin      | Monitor for allergy to amoxicillin.                     | CONFLICT amoxicillin
            Penicillin      | Assess for penicillin allergy.                          | CONFLICT penicillin
            Penicillin      | Watch for signs of anaphylaxis to amoxicillin.          | CONFLICT amoxicillin
            Penicillin      | Avoid use of amoxicillin                                | CONFLICT amoxicillin

            # a cue next to the drug: the plan names the allergy
            Penicillin      | Patient is allergic to penicillin.                      | MENTION penicillin
            Penicillin      | Do not administer amoxicillin.                          | MENTION amoxicillin
            Penicillin      | Do not give penicillin or amoxicillin                   | MENTION penicillin; MENTION amoxicillin
            Sulfa           | Use sulfa-free alternatives.                            | MENTION sulfa
            Sulfa           | Allergies: Penicillin, Sulfa                            | MENTION sulfa
            Sulfa           | Allergy: sulfa                                          | MENTION sulfa
            Penicillin      | Sulfa and penicillin are contraindicated.               | MENTION penicillin
            Penicillin      | Penicillin should be avoided.                           | MENTION penicillin
            Penicillin      | History of reaction to penicillin.                      | MENTION penicillin
            Penicillin      | Anaphylaxis to amoxicillin noted                        | MENTION amoxicillin

            # no match
            Sulfa           | Ferrous sulfate 325 mg                                  |
            Penicillin      | penicillamine 250 mg                                    |
            Penicillin      | Start vancomycin                                        |

            # the cue and the drug in different clauses
            Penicillin      | Reports penicillin allergy; start amoxicillin.          | MENTION penicillin; CONFLICT amoxicillin
            Aspirin         | Avoid NSAIDs; give ibuprofen.                           | MENTION nsaids; CONFLICT ibuprofen
            Penicillin      | Allergic to penicillin. Start amoxicillin               | MENTION penicillin; CONFLICT amoxicillin

            # a reason to avoid is not a cue for the drug that is in the sentence
            diphenhydramine | To avoid infusion reactions, premedicate with diphenhydramine 25 mg | CONFLICT diphenhydramine
            diphenhydramine | To avoid infusion reactions premedicate with diphenhydramine 25 mg  | CONFLICT diphenhydramine

            # the cue must be right next to the drug: only all, any and joined drug names in between
            Aspirin         | Avoid all NSAIDs and aspirin.                           | MENTION nsaids; MENTION aspirin
            Penicillin      | Avoid any amoxicillin or penicillin                     | MENTION amoxicillin; MENTION penicillin
            Penicillin      | Avoid amoxicillin / penicillin                          | MENTION amoxicillin; MENTION penicillin
            Penicillin      | Amoxicillin and penicillin allergy                      | MENTION amoxicillin; MENTION penicillin

            # a comma ends the clause, except in a list after "allergic to" and "Allergies:"
            Penicillin      | Allergic to penicillin, sulfa.                          | MENTION penicillin
            Sulfa           | Allergic to penicillin, sulfa.                          | MENTION sulfa
            Penicillin      | Allergic to penicillin, give amoxicillin.               | MENTION penicillin; CONFLICT amoxicillin
            NSAID           | Avoid NSAIDs, naproxen 500 mg                           | MENTION nsaids; CONFLICT naproxen
            Aspirin         | Avoid ibuprofen, naproxen and aspirin                   | MENTION ibuprofen; CONFLICT naproxen; CONFLICT aspirin
            Penicillin      | Allergic to latex, penicillin.                          | MENTION penicillin
            Penicillin      | Allergies: Latex, Sulfa, Penicillin (hives, rash)       | MENTION penicillin
            Sulfa           | Allergies: Penicillin (hives and swelling), Sulfa       | MENTION sulfa
            Penicillin      | Allergic to latex, start amoxicillin 500 mg             | CONFLICT amoxicillin
            Penicillin      | Allergic to latex, penicillin 500 mg                    | CONFLICT penicillin
            Penicillin, Sulfa | Penicillin, sulfa allergy                             | CONFLICT penicillin; MENTION sulfa

            # a drug in brackets is read like any other
            Penicillin      | Premedicate (amoxicillin 250 mg)                        | CONFLICT amoxicillin

            # the allergy is denied: that contradicts the record
            Penicillin      | Patient denies penicillin allergy.                      | CONTRADICTS_RECORD penicillin
            Amoxicillin     | No known allergy to amoxicillin.                        | CONTRADICTS_RECORD amoxicillin
            Penicillin      | Penicillin allergy ruled out.                           | CONTRADICTS_RECORD penicillin
            Penicillin      | Penicillin allergy was excluded.                        | CONTRADICTS_RECORD penicillin
            Penicillin      | No penicillin allergy.                                  | CONTRADICTS_RECORD penicillin
            Penicillin      | Without any history of penicillin allergy               | CONTRADICTS_RECORD penicillin
            Penicillin      | Negative for allergy to amoxicillin                     | CONTRADICTS_RECORD amoxicillin
            Penicillin      | Patient has no allergies to penicillin or sulfa         | CONTRADICTS_RECORD penicillin
            Penicillin      | No known allergies to penicillin, sulfa                 | CONTRADICTS_RECORD penicillin

            # the negation must be next to the allergy statement
            Penicillin      | Amoxicillin should not be given due to penicillin allergy. | MENTION penicillin; CONFLICT amoxicillin
            Penicillin      | He does not know why; allergic to penicillin            | MENTION penicillin
            Penicillin      | Not clear; patient allergic to penicillin               | MENTION penicillin
            Penicillin      | No rash. Allergic to penicillin.                        | MENTION penicillin
            Penicillin      | Do not give penicillin                                  | MENTION penicillin

            # "no known drug allergies" while the record has a drug of the table
            Penicillin      | No known drug allergies.                                | CONTRADICTS_RECORD no known drug allergies
            Penicillin      | Allergies: NKDA                                         | CONTRADICTS_RECORD nkda
            Sulfa           | No known allergies                                      | CONTRADICTS_RECORD no known allergies
            Sulfa           | No medication allergies reported                        | CONTRADICTS_RECORD no medication allergies
            Sulfa           | No allergy to amoxicillin                               |
            latex           | No known drug allergies.                                |

            # only what the record names is looked for
            latex           | Use latex gloves                                        | CONFLICT latex
            latex           | Avoid latex                                             | MENTION latex
            latex           | Give penicillin                                         |
            """)
    @DisplayName("allergy record and plan: the findings")
    void findings(String record, String plan, String expected) {
        assertThat(findingsOf(record, plan)).containsExactlyInAnyOrderElementsOf(expectedList(expected));
    }

    @Test
    @DisplayName("the medication of the order is always a conflict, whatever stands next to it")
    void orderMedication() {
        assertThat(checker.check("", "Bactrim DS", "Sulfa").allergy().findings())
                .singleElement().satisfies(finding -> {
                    assertThat(finding.kind()).isEqualTo(FindingKind.CONFLICT);
                    assertThat(finding.location()).isEqualTo(FindingLocation.ORDER_MEDICATION);
                    assertThat(finding.line()).isZero();
                    assertThat(finding.term()).isEqualTo("bactrim");
                    assertThat(finding.allergy()).isEqualTo("Sulfa");
                });
        assertThat(medicationFindings("Privigen", "IVIG")).containsExactly("CONFLICT privigen");
        assertThat(medicationFindings("Amoxicillin 500 mg capsules", "Penicillin (hives)"))
                .containsExactly("CONFLICT amoxicillin");
        assertThat(medicationFindings("Avoid penicillin", "Penicillin")).containsExactly("CONFLICT penicillin");
        assertThat(medicationFindings("Ocrevus", "Penicillin")).isEmpty();
        assertThat(medicationFindings(null, "Penicillin")).isEmpty();
    }

    @Test
    @DisplayName("findings carry the line of the plan, counted from 1")
    void lines() {
        String plan = "Goals:\n- Improve symptom control\n\nPharmacist interventions:\n- Start amoxicillin\n";

        assertThat(checker.check(plan, null, "Penicillin").allergy().findings())
                .singleElement().satisfies(finding -> {
                    assertThat(finding.line()).isEqualTo(5);
                    assertThat(finding.location()).isEqualTo(FindingLocation.PLAN);
                });
    }

    @Test
    @DisplayName("the same finding twice on a line is kept once; a second line is a second finding")
    void duplicates() {
        assertThat(findingsOf("Penicillin", "Start amoxicillin, then amoxicillin again")).hasSize(1);
        assertThat(findingsOf("Penicillin", "Start amoxicillin\nStart amoxicillin")).hasSize(2);
    }

    @Test
    @DisplayName("two entries of one group both report the same word")
    void twoEntries() {
        assertThat(checker.check("Start amoxicillin", null, "Penicillin; Amoxicillin").allergy().findings())
                .extracting(AllergyFinding::allergy).containsExactlyInAnyOrder("Penicillin", "Amoxicillin");
    }

    @Test
    @DisplayName("a literal entry matches only that word; a table entry also the plural and any case")
    void wordsAreWholeWords() {
        assertThat(findingsOf("latex", "Latex-free gloves; latexes")).containsExactly("MENTION latex");
        assertThat(findingsOf("latex", "Use latex gloves")).containsExactly("CONFLICT latex");
        assertThat(findingsOf("Penicillin", "Start PENICILLINS")).containsExactly("CONFLICT penicillins");
    }

    @Test
    @DisplayName("plan lines in other writing styles: bullets, numbers, full-width punctuation")
    void otherStyles() {
        assertThat(findingsOf("Penicillin", "- Start amoxicillin")).containsExactly("CONFLICT amoxicillin");
        assertThat(findingsOf("Penicillin", "1. Start amoxicillin")).containsExactly("CONFLICT amoxicillin");
        assertThat(findingsOf("Penicillin", "过敏：penicillin，不要使用")).containsExactly("CONFLICT penicillin");
        assertThat(findingsOf("Penicillin", "Allergic to penicillin（hives, rash）"))
                .containsExactly("MENTION penicillin");
        assertThat(findingsOf("Penicillin", "Allergic to penicillin (hives")).containsExactly("MENTION penicillin");
    }

    @Test
    @DisplayName("a very long clause is read in linear time")
    void longText() {
        String plan = "Allergic to penicillin and amoxicillin ".repeat(5_000)
                + "\n" + "give amoxicillin, ".repeat(5_000);

        long start = System.nanoTime();
        List<AllergyFinding> findings = checker.check(plan, null, "Penicillin").allergy().findings();

        assertThat(findings).isNotEmpty();
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000);
    }

    // ----- helpers -----

    private List<String> findingsOf(String record, String plan) {
        return checker.check(plan, null, record).allergy().findings().stream()
                .map(finding -> finding.kind() + " " + finding.term()).toList();
    }

    private List<String> medicationFindings(String medication, String record) {
        return checker.check("", medication, record).allergy().findings().stream()
                .map(finding -> finding.kind() + " " + finding.term()).toList();
    }

    private static List<String> expectedList(String expected) {
        return expected == null ? List.of() : Arrays.stream(expected.split(";")).map(String::trim).toList();
    }
}
