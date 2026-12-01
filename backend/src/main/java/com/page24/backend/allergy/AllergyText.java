package com.page24.backend.allergy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * How the free-text allergy fields are read: split into entries, compared and combined. Everything that has to agree
 * about them uses this class. The text is patient data and must not be logged.
 */
public final class AllergyText {

    /** What a source stores when it says explicitly that there are none. An empty field means "not recorded". */
    public static final String NONE_KNOWN = "No known allergies";

    /** What a source stores when there are allergies (or something about them) that could not be read. */
    public static final String UNSPECIFIED = "Known allergies, not specified";

    private static final Set<String> NONE_KNOWN_FORMS = Set.of(
            "no known allergies", "no known drug allergies", "no known medication allergies", "no allergies",
            "nka", "nkda", "nkma", "none", "none known", "无", "无过敏", "无已知过敏");

    // The fixed phrase contains a comma, so it is taken out before the text is split.
    private static final Pattern UNSPECIFIED_PHRASE =
            Pattern.compile("known allergies\\s*,\\s*not specified", Pattern.CASE_INSENSITIVE);
    private static final String PLACEHOLDER = "\u0000";
    private static final String SEPARATORS = ";,\n\r；，、";

    private AllergyText() {
    }

    /** The entries of a field. Separators inside brackets ("Penicillin (rash, hives)") do not split. */
    public static List<String> items(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String prepared = UNSPECIFIED_PHRASE.matcher(text).replaceAll(PLACEHOLDER);
        boolean brackets = bracketsBalanced(prepared);
        List<String> items = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < prepared.length(); i++) {
            char c = prepared.charAt(i);
            if (brackets) {
                depth += bracketStep(c);
            }
            if (depth == 0 && SEPARATORS.indexOf(c) >= 0) {
                addItem(items, current);
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        addItem(items, current);
        return items;
    }

    /** True for the ways of writing "there are no known allergies". */
    public static boolean isNoneKnown(String item) {
        return NONE_KNOWN_FORMS.contains(normalize(item));
    }

    /** Joins entries into one field; null when there is nothing to keep. */
    public static String join(List<String> items) {
        if (items == null) {
            return null;
        }
        String joined = items.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .collect(Collectors.joining("; "));
        return joined.isEmpty() ? null : joined;
    }

    /** The same entries, ignoring case, spacing and order. All ways of writing "none known" count as one. */
    public static boolean same(String first, String second) {
        return keys(first).equals(keys(second));
    }

    /**
     * The patient record together with what orders reported that was never written to it. "None known" can never take
     * away a named allergy, wherever either of them stands. Only the record can establish "none known": a value on an
     * order may come from a request whose patient identity was not confirmed.
     *
     * @param record   the patient's allergy field
     * @param reported the values kept on the patient's orders, oldest first
     * @return the record as it is when the orders add nothing; otherwise all named entries, record first
     */
    public static String combine(String record, List<String> reported) {
        List<String> added = reported.stream()
                .flatMap(text -> items(text).stream())
                .filter(item -> !isNoneKnown(item))
                .toList();
        if (added.isEmpty()) {
            return record;
        }
        Map<String, String> merged = new LinkedHashMap<>();
        items(record).stream()
                .filter(item -> !isNoneKnown(item))
                .forEach(item -> merged.putIfAbsent(normalize(item), item));
        added.forEach(item -> merged.putIfAbsent(normalize(item), item));
        return String.join("; ", merged.values());
    }

    private static Set<String> keys(String text) {
        return items(text).stream()
                .map(item -> isNoneKnown(item) ? normalize(NONE_KNOWN) : normalize(item))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static String normalize(String item) {
        String key = item.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        while (key.endsWith(".") || key.endsWith("。")) {
            key = key.substring(0, key.length() - 1).trim();
        }
        return key;
    }

    private static void addItem(List<String> items, StringBuilder current) {
        String item = current.toString().replace(PLACEHOLDER, UNSPECIFIED).trim();
        if (!item.isEmpty()) {
            items.add(item);
        }
    }

    private static boolean bracketsBalanced(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            depth += bracketStep(text.charAt(i));
            if (depth < 0) {
                return false;
            }
        }
        return depth == 0;
    }

    private static int bracketStep(char c) {
        if (c == '(' || c == '（') {
            return 1;
        }
        return c == ')' || c == '）' ? -1 : 0;
    }
}
