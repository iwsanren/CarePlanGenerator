package com.page24.backend.allergy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AllergyTextTest {

    @Test
    @DisplayName("items: split on ; , 、 and new lines, but not inside brackets")
    void splitsOutsideBrackets() {
        assertThat(AllergyText.items("Penicillin (rash, hives); Sulfa, Latex、Eggs\n IVIG "))
                .containsExactly("Penicillin (rash, hives)", "Sulfa", "Latex", "Eggs", "IVIG");
        assertThat(AllergyText.items("Penicillin (rash; Sulfa")).containsExactly("Penicillin (rash", "Sulfa");
        assertThat(AllergyText.items("Penicillin) ; (Sulfa")).containsExactly("Penicillin)", "(Sulfa");
        assertThat(AllergyText.items(null)).isEmpty();
        assertThat(AllergyText.items(" ; , ")).isEmpty();
    }

    @Test
    @DisplayName("items: \"Known allergies, not specified\" stays one entry despite its comma")
    void keepsTheUnspecifiedPhraseWhole() {
        assertThat(AllergyText.items("Penicillin; known allergies,  not specified"))
                .containsExactly("Penicillin", AllergyText.UNSPECIFIED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"No known allergies", "NKDA", "nka.", "None known", "no  known drug allergies", "无"})
    @DisplayName("the ways of writing \"none known\"")
    void recognisesNoneKnown(String item) {
        assertThat(AllergyText.isNoneKnown(item)).isTrue();
        assertThat(AllergyText.same(item, AllergyText.NONE_KNOWN)).isTrue();
    }

    @Test
    @DisplayName("\"not specified\" and \"unknown\" are not \"none known\"")
    void doesNotTakeOtherPhrasesForNoneKnown() {
        assertThat(AllergyText.isNoneKnown(AllergyText.UNSPECIFIED)).isFalse();
        assertThat(AllergyText.isNoneKnown("unknown")).isFalse();
    }

    @Test
    @DisplayName("same: case, spacing and order do not matter; a missing entry does")
    void comparesEntries() {
        assertThat(AllergyText.same("Penicillin, Sulfa", "  sulfa ;PENICILLIN.")).isTrue();
        assertThat(AllergyText.same("Penicillin; Sulfa", "Penicillin")).isFalse();
        assertThat(AllergyText.same("Penicillin", "Penicillin (hives)")).isFalse();
    }

    @Test
    @DisplayName("join: blanks are dropped, nothing left means null")
    void joins() {
        assertThat(AllergyText.join(Arrays.asList(" Penicillin ", null, "", "Sulfa"))).isEqualTo("Penicillin; Sulfa");
        assertThat(AllergyText.join(List.of(" "))).isNull();
        assertThat(AllergyText.join(List.of())).isNull();
        assertThat(AllergyText.join(null)).isNull();
    }

    @ParameterizedTest(name = "record [{0}] + orders [{1}] -> [{2}]")
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "Sulfa                          | Penicillin                     | Sulfa; Penicillin",
            "No known allergies             | Penicillin                     | Penicillin",
            "Penicillin                     | No known allergies             | Penicillin",
            "-                              | Known allergies, not specified | Known allergies, not specified",
            "No known allergies             | -                              | No known allergies",
            "-                              | No known allergies             | -",
            "-                              | -                              | -",
            "Penicillin (rash, hives)       | penicillin (rash, hives)       | Penicillin (rash, hives)",
            "NKDA, latex                    | Sulfa                          | latex; Sulfa"
    })
    @DisplayName("combine: the record with what the orders kept; \"none known\" never takes a name away")
    void combines(String record, String reported, String expected) {
        List<String> orders = reported == null ? List.of() : List.of(reported);

        assertThat(AllergyText.combine(record, orders)).isEqualTo(expected);
    }

    @Test
    @DisplayName("combine: values of several orders, each entry once")
    void combinesSeveralOrders() {
        assertThat(AllergyText.combine(null, List.of("Penicillin", "NKA", "Sulfa; penicillin")))
                .isEqualTo("Penicillin; Sulfa");
    }

    @ParameterizedTest(name = "record [{0}], entered [{1}], identity {2} -> {3}")
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "Penicillin | -          | true  | UNCHANGED",
            "-          | ' ; '      | true  | UNCHANGED",
            "-          | Penicillin | true  | FILL_RECORD",
            "' '        | Penicillin | true  | FILL_RECORD",
            "-          | Penicillin | false | KEEP_ON_ORDER_UNCONFIRMED",
            "Penicillin | penicillin | false | UNCHANGED",
            "NKDA       | None known | true  | UNCHANGED",
            "Penicillin | Sulfa      | true  | KEEP_ON_ORDER_DIFFERENT",
            "Penicillin | NKA        | true  | KEEP_ON_ORDER_DIFFERENT"
    })
    @DisplayName("what an order for an existing patient does with the entered allergies")
    void decides(String record, String entered, boolean identity, ExistingPatientAllergies expected) {
        assertThat(ExistingPatientAllergies.decide(record, entered, identity)).isEqualTo(expected);
    }
}
