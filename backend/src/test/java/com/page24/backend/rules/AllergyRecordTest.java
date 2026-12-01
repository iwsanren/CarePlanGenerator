package com.page24.backend.rules;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** How an allergy field is read: the names that can be looked for, and what cannot be read. */
class AllergyRecordTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "unknown", "Unknown", "Not documented", "n/a", "N/A", "N/A.", "不详"})
    @DisplayName("empty or \"not documented\": nothing to look for, and not \"none known\"")
    void notDocumented(String text) {
        AllergyRecord record = AllergyRecord.parse(text);

        assertThat(record.entries()).isEmpty();
        assertThat(record.unreadable()).isZero();
        assertThat(record.noneKnown()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"NKDA", "nka", "None known", "No known allergies", "no known drug allergies", "无", "None"})
    @DisplayName("the ways of writing \"no known allergies\"")
    void noneKnown(String text) {
        AllergyRecord record = AllergyRecord.parse(text);

        assertThat(record.entries()).isEmpty();
        assertThat(record.unreadable()).isZero();
        assertThat(record.noneKnown()).isTrue();
    }

    @Test
    @DisplayName("\"n/a\" is one entry of its own, not \"n\" and \"a\"")
    void notApplicableIsNotSplit() {
        AllergyRecord record = AllergyRecord.parse("Penicillin, n/a");

        assertThat(record.entries()).extracting(AllergyRecord.Entry::name).containsExactly("Penicillin");
        assertThat(record.unreadable()).isZero();
        assertThat(AllergyRecord.parse("N/A; NKDA").noneKnown()).isTrue();
        assertThat(AllergyRecord.parse("N/A; NKDA").unreadable()).isZero();
        assertThat(AllergyRecord.parse("NKDA/none").noneKnown()).isTrue();
        assertThat(AllergyRecord.parse("NKDA/none").unreadable()).isZero();
    }

    @Test
    @DisplayName("what is in brackets is not split: one entry with its reaction")
    void bracketsAreNotSplit() {
        assertThat(names("Penicillin (hives and swelling)")).containsExactly("Penicillin");
        assertThat(names("Penicillin (hives/swelling), Sulfa")).containsExactly("Penicillin", "Sulfa");
        assertThat(names("Penicillin（hives and swelling）")).containsExactly("Penicillin");
        assertThat(AllergyRecord.parse("Penicillin (hives and swelling)").unreadable()).isZero();
    }

    @Test
    @DisplayName("\"and\" and \"/\" outside brackets separate entries; \"and\" only as a whole word")
    void andAndSlashSeparate() {
        assertThat(names("Penicillin and sulfa")).containsExactly("Penicillin", "sulfa");
        assertThat(names("Penicillin AND Sulfa")).containsExactly("Penicillin", "Sulfa");
        assertThat(names("Penicillin/Sulfa")).containsExactly("Penicillin", "Sulfa");
        assertThat(names("Penicillin and/or sulfa")).containsExactly("Penicillin", "sulfa");
        assertThat(names("Sandoz cream")).containsExactly("Sandoz cream");
        assertThat(names("Brand")).containsExactly("Brand");
        assertThat(names("Penicillin (hives and sulfa")).hasSize(2); // brackets that do not match up: no exception
    }

    @Test
    @DisplayName("entries are separated like everywhere else, and the same entry is kept once")
    void separators() {
        assertThat(names("Penicillin (hives), Sulfa")).containsExactly("Penicillin", "Sulfa");
        assertThat(names("Penicillin; penicillin\nPENICILLIN")).containsExactly("Penicillin");
    }

    @Test
    @DisplayName("\"none known\" next to a name: the name is looked for")
    void noneKnownAndAName() {
        AllergyRecord record = AllergyRecord.parse("NKDA; latex");

        assertThat(names("NKDA; latex")).containsExactly("latex");
        assertThat(record.noneKnown()).isTrue();
        assertThat(record.entries().get(0).tableDrug()).isFalse();
    }

    @Test
    @DisplayName("the reaction note and a salt are not part of the name")
    void reactionAndSalt() {
        assertThat(names("morphine sulfate")).containsExactly("morphine");
        assertThat(names("Penicillin: rash")).containsExactly("Penicillin");
        assertThat(names("Penicillin - rash")).containsExactly("Penicillin");
        assertThat(names("Codeine hydrochloride (nausea)")).containsExactly("Codeine");
        assertThat(names("Sulfate")).containsExactly("Sulfate");
    }

    @Test
    @DisplayName("a drug of the table is looked for under all names of its group")
    void tableDrugs() {
        AllergyRecord.Entry penicillin = AllergyRecord.parse("Penicillin").entries().get(0);

        assertThat(penicillin.tableDrug()).isTrue();
        assertThat(penicillin.terms()).contains(List.of("amoxicillin"), List.of("zosyn"));
        assertThat(AllergyRecord.parse("Severe reaction to penicillin").entries()).hasSize(1);
        assertThat(AllergyRecord.parse("had hives after taking penicillin last year").entries()).hasSize(1);
    }

    @Test
    @DisplayName("a short plain name is looked for as written; anything else cannot be read")
    void unreadableEntries() {
        assertThat(AllergyRecord.parse("latex").entries().get(0).terms()).containsExactly(List.of("latex"));

        for (String text : new String[] {"no penicillin allergy", "tolerates penicillin", "denies sulfa allergy",
            "had a rash after some antibiotic", "某种中药", "Known allergies, not specified", "ケーキ"}) {
            AllergyRecord record = AllergyRecord.parse(text);
            assertThat(record.entries()).as(text).isEmpty();
            assertThat(record.unreadable()).as(text).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("part of the entries unreadable: the rest is read, the others are counted")
    void partlyUnreadable() {
        AllergyRecord record = AllergyRecord.parse("Penicillin; 某种中药");

        assertThat(record.entries()).extracting(AllergyRecord.Entry::name).containsExactly("Penicillin");
        assertThat(record.unreadable()).isEqualTo(1);
        // the fixed phrase has a comma in it: it is one entry
        assertThat(AllergyRecord.parse("Latex, Known allergies, not specified").unreadable()).isEqualTo(1);
        assertThat(names("Latex, Known allergies, not specified")).containsExactly("Latex");
    }

    private static List<String> names(String text) {
        return AllergyRecord.parse(text).entries().stream().map(AllergyRecord.Entry::name).toList();
    }
}
