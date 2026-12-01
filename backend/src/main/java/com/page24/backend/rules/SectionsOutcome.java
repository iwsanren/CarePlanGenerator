package com.page24.backend.rules;

import java.util.List;

/** The result of the section check: one status for the whole plan and one item per required section. */
public record SectionsOutcome(RuleStatus status, List<SectionItem> items) {
}
