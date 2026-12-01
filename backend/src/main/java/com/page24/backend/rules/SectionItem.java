package com.page24.backend.rules;

/** One required section and what was found for it. */
public record SectionItem(RequiredSection section, SectionResult result) {
}
