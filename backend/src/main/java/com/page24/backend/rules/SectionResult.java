package com.page24.backend.rules;

/** What was found for one required section. */
public enum SectionResult {
    FOUND,
    /** The heading is there, but nothing follows it before the next heading or the end. */
    EMPTY,
    MISSING
}
