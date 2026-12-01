package com.page24.backend.rules;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The stored form of a {@link RuleCheckResult}: JSON in one text column. It holds the statuses, the allergy text the
 * check ran against and the findings, never a piece of the plan. It is patient data like the plan itself.
 */
public final class RuleCheckJson {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private RuleCheckJson() {
    }

    public static String toJson(RuleCheckResult result) {
        return MAPPER.writeValueAsString(result);
    }

    /** The result, or null when the text cannot be read (damaged, or written by a different program). */
    public static RuleCheckResult fromJson(String json) {
        try {
            return MAPPER.readValue(json, RuleCheckResult.class);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }
}
