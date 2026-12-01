package com.page24.backend.intake;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class PharmaCorpAllergiesTest {

    private static final String NOT_SPECIFIED = "Known allergies, not specified";

    private static String read(String inside) {
        String xml = "<CareOrderRequest>" + inside + "</CareOrderRequest>";
        return PharmaCorpAllergies.read(Common.parseXml(xml));
    }

    private static String section(String flag, String list) {
        String flagElement = flag == null ? "" : "<HasKnownAllergies>" + flag + "</HasKnownAllergies>";
        return read("<AllergyInformation>" + flagElement + (list == null ? "" : list) + "</AllergyInformation>");
    }

    @Test
    @DisplayName("no allergy section: nothing is recorded")
    void noSection() {
        assertThat(read("<PatientInformation/>")).isNull();
    }

    @ParameterizedTest(name = "flag {0}, list {1} -> {2}")
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "false | <AllergyList/>                                 | No known allergies",
            "FALSE | <AllergyList> <!-- none --> </AllergyList>      | No known allergies",
            "false | -                                              | -",
            "-     | <AllergyList/>                                 | -",
            "-     | -                                              | -",
            "true  | <AllergyList/>                                 | Known allergies, not specified",
            "true  | -                                              | Known allergies, not specified",
            "maybe | <AllergyList/>                                 | Known allergies, not specified",
            "false | <AllergyList>Penicillin</AllergyList>          | Known allergies, not specified",
            "false | <AllergyList><Drug>Penicillin</Drug></AllergyList> | Known allergies, not specified",
            "false | <AllergyList><Allergy/></AllergyList>          | Known allergies, not specified",
            "false | <AllergyList><Allergy name='x'/></AllergyList> | Known allergies, not specified",
            "false | <AllergyList/><Note>latex</Note>               | Known allergies, not specified",
            "false | latex<AllergyList/>                            | Known allergies, not specified",
            "false | <AllergyList><![CDATA[latex]]></AllergyList>   | Known allergies, not specified"
    })
    @DisplayName("without readable entries: \"none known\" only for a false flag and a completely empty list")
    void withoutReadableEntries(String flag, String list, String expected) {
        assertThat(section(flag, list)).isEqualTo(expected);
    }

    @Test
    @DisplayName("readable entries are kept whatever the flag says; both assumed forms, with the reaction")
    void readableEntries() {
        String list = "<AllergyList><Allergy>Penicillin</Allergy>"
                + "<Allergy><AllergenName>Sulfa</AllergenName><Reaction>rash, hives</Reaction>"
                + "<Severity>mild</Severity></Allergy>"
                + "<Allergy><AllergenName>Latex</AllergenName></Allergy></AllergyList>";

        assertThat(section("false", list)).isEqualTo("Penicillin; Sulfa (rash, hives); Latex");
        assertThat(section(null, list)).isEqualTo("Penicillin; Sulfa (rash, hives); Latex");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<Allergy><Substance>Sulfa</Substance></Allergy>",
            "<Allergy>Sulfa<Reaction>rash</Reaction></Allergy>",
            "<Allergy>Sulfa<AllergenName>Sulfa</AllergenName></Allergy>",
            "<Other/>"
    })
    @DisplayName("an unreadable part next to a readable entry is not dropped silently")
    void partlyReadable(String unreadable) {
        String result = section("true",
                "<AllergyList><Allergy>Penicillin</Allergy>" + unreadable + "</AllergyList>");

        assertThat(result).startsWith("Penicillin").endsWith(NOT_SPECIFIED);
    }

    @Test
    @DisplayName("two flags that contradict each other: \"true\" wins")
    void contradictingFlags() {
        assertThat(section("true", "<HasKnownAllergies>false</HasKnownAllergies><AllergyList/>"))
                .isEqualTo(NOT_SPECIFIED);
    }
}
