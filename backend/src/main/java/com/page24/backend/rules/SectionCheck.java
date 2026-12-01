package com.page24.backend.rules;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks that the four sections the prompts ask for are in the plan, and that each one has something under it.
 *
 * <p>A line is a heading when, after removing markup ({@code #}, {@code **}, a number in front), what stands before
 * the first colon is only the name of a section (with the usual additions: a bracket, "/ other name", "&amp; lab
 * schedule"). A list item ("- Monitoring during administration") is never a heading, and neither is a sentence that
 * contains a section name. What follows the colon on the same line counts as content. A section ends at the next
 * heading, also one that is not a required section ("Follow-up:"). The check reads text only: it says nothing about
 * whether the content is right, and a heading in another language is reported missing.
 */
public final class SectionCheck {

    private static final Pattern LEADING_HASHES = Pattern.compile("^#+\\s*");
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\(?\\d+[.)]\\s+");
    private static final Pattern BRACKETS = Pattern.compile("\\([^)]*\\)|（[^）]*）");
    private static final Pattern PART_SEPARATOR = Pattern.compile("\\s*[/&]\\s*|\\s+and\\s+");
    private static final Pattern LIST_ITEM = Pattern.compile("^([-•–—·]|\\*\\s)");
    private static final Pattern TRAILING_MARKS = Pattern.compile("[\\s.]+$");
    private static final Set<String> ADDITIONS = Set.of("plan", "lab schedule", "labs", "lab monitoring");
    private static final int MAX_OTHER_HEADING = 80;

    private SectionCheck() {
    }

    /** Looks for the sections in the text of a plan. */
    public static SectionsOutcome check(String content) {
        Map<RequiredSection, Boolean> found = new EnumMap<>(RequiredSection.class);
        RequiredSection current = null;
        for (String raw : content == null ? new String[0] : content.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (LIST_ITEM.matcher(line).find()) {
                markContent(found, current);
                continue;
            }
            String text = cleaned(line);
            int colon = firstColon(text);
            String head = colon < 0 ? text : text.substring(0, colon);
            RequiredSection heading = sectionOf(head);
            if (heading != null) {
                boolean sameLine = colon >= 0 && !text.substring(colon + 1).isBlank();
                found.merge(heading, sameLine, Boolean::logicalOr);
                current = heading;
            } else if (text.endsWith(":") && text.length() <= MAX_OTHER_HEADING) {
                current = null; // a heading of something else ends the section above it
            } else {
                markContent(found, current);
            }
        }
        return outcome(found);
    }

    private static void markContent(Map<RequiredSection, Boolean> found, RequiredSection current) {
        if (current != null) {
            found.put(current, true);
        }
    }

    private static SectionsOutcome outcome(Map<RequiredSection, Boolean> found) {
        List<SectionItem> items = new ArrayList<>();
        boolean allFound = true;
        for (RequiredSection section : RequiredSection.values()) {
            SectionResult result = !found.containsKey(section) ? SectionResult.MISSING
                    : found.get(section) ? SectionResult.FOUND : SectionResult.EMPTY;
            allFound &= result == SectionResult.FOUND;
            items.add(new SectionItem(section, result));
        }
        return new SectionsOutcome(allFound ? RuleStatus.NO_ISSUE_FOUND : RuleStatus.REVIEW_NEEDED, items);
    }

    private static String cleaned(String line) {
        String text = LEADING_HASHES.matcher(line).replaceFirst("");
        text = LEADING_NUMBER.matcher(text.trim()).replaceFirst("");
        return text.replace("*", "").replace("_", " ").trim();
    }

    private static int firstColon(String text) {
        int ascii = text.indexOf(':');
        int wide = text.indexOf('：');
        if (ascii < 0) {
            return wide;
        }
        return wide < 0 ? ascii : Math.min(ascii, wide);
    }

    /** The section a heading text names, or null when it is not exactly the name of one. */
    private static RequiredSection sectionOf(String head) {
        String text = TRAILING_MARKS.matcher(BRACKETS.matcher(head).replaceAll(" "))
                .replaceFirst("").toLowerCase(Locale.ROOT).trim();
        if (text.isEmpty()) {
            return null;
        }
        String[] parts = PART_SEPARATOR.split(text);
        for (RequiredSection section : RequiredSection.values()) {
            boolean named = false;
            boolean onlyKnown = true;
            for (String part : parts) {
                String name = part.trim();
                boolean isName = section.names().contains(name);
                named |= isName;
                onlyKnown &= isName || ADDITIONS.contains(name);
            }
            if (named && onlyKnown) {
                return section;
            }
        }
        return null;
    }
}
