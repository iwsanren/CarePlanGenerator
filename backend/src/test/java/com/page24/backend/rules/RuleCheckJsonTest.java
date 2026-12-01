package com.page24.backend.rules;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The stored form of a result, and the two results that are not the output of a check. */
class RuleCheckJsonTest {

    private final CarePlanRuleChecker checker = new CarePlanRuleChecker();

    @Test
    @DisplayName("a result goes into JSON and comes back unchanged")
    void roundTrip() {
        RuleCheckResult result = checker.check("Goals:\n- a\nStart amoxicillin\nAllergic to penicillin", "Bactrim",
                "Penicillin (hives); Sulfa; 某种中药");

        assertThat(result.allergy().findings()).hasSizeGreaterThan(2);
        assertThat(RuleCheckJson.fromJson(RuleCheckJson.toJson(result))).isEqualTo(result);
    }

    @Test
    @DisplayName("the stored text names the statuses and findings, and holds no line of the plan")
    void holdsNoPlanText() {
        RuleCheckResult result = checker.check("Start amoxicillin 500 mg Zqplanword", null, "Penicillin");

        String json = RuleCheckJson.toJson(result);

        assertThat(json).contains("\"kind\":\"CONFLICT\"", "\"term\":\"amoxicillin\"", "\"line\":1")
                .doesNotContain("Zqplanword", "500 mg");
    }

    @Test
    @DisplayName("text that is not a result is null, not an exception; unknown fields are ignored")
    void unreadable() {
        assertThat(RuleCheckJson.fromJson("{not json")).isNull();
        assertThat(RuleCheckJson.fromJson("")).isNull();
        assertThat(RuleCheckJson.fromJson("{\"rulesVersion\":\"x\"}")).isNull();
        assertThat(RuleCheckJson.fromJson(RuleCheckJson.toJson(RuleCheckResult.error())
                .replace("{", "{\"added later\":1,"))).isEqualTo(RuleCheckResult.error());
    }

    @Test
    @DisplayName("not run: version 0, NOT_CHECKED with the reason CHECK_NOT_RUN; error: ERROR in both checks")
    void notRunAndError() {
        RuleCheckResult notRun = RuleCheckResult.notRun();
        RuleCheckResult error = RuleCheckResult.error();

        assertThat(notRun.rulesVersion()).isZero();
        assertThat(notRun.sections().status()).isEqualTo(RuleStatus.NOT_CHECKED);
        assertThat(notRun.allergy().status()).isEqualTo(RuleStatus.NOT_CHECKED);
        assertThat(notRun.allergy().reason()).isEqualTo(NotCheckedReason.CHECK_NOT_RUN);
        assertThat(error.rulesVersion()).isEqualTo(CarePlanRuleChecker.RULES_VERSION);
        assertThat(error.sections().status()).isEqualTo(RuleStatus.ERROR);
        assertThat(error.allergy().status()).isEqualTo(RuleStatus.ERROR);
        assertThat(error.allergy().findings()).isEmpty();
    }

    @Test
    @DisplayName("a stored status: none means not checked, a name is read, anything else is an error")
    void storedStatus() {
        assertThat(RuleStatus.fromStored(null)).isEqualTo(RuleStatus.NOT_CHECKED);
        assertThat(RuleStatus.fromStored("NO_ISSUE_FOUND")).isEqualTo(RuleStatus.NO_ISSUE_FOUND);
        assertThat(RuleStatus.fromStored("PARTIALLY_CHECKED")).isEqualTo(RuleStatus.PARTIALLY_CHECKED);
        assertThat(RuleStatus.fromStored("PASSED")).isEqualTo(RuleStatus.ERROR);
        assertThat(RuleStatus.fromStored("")).isEqualTo(RuleStatus.ERROR);
    }

    @Test
    @DisplayName("no piece of a result prints the allergy text")
    void toStringsKeepTheAllergiesOut() {
        RuleCheckResult result = checker.check("Start zqallergy", "Zqmedication", "Zqallergy");

        assertThat(result.toString()).doesNotContain("Zqallergy", "zqallergy");
        assertThat(result.allergy().findings().toString()).doesNotContain("Zqallergy", "zqallergy");
    }
}
