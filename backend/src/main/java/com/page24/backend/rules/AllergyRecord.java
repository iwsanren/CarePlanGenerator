package com.page24.backend.rules;

import com.page24.backend.allergy.AllergyText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An allergy field read for the check: which entries can be looked for, how many could not be read, and whether it
 * says "no known allergies". The field is free text, so the rules are cautious. What it cannot read it counts, and
 * never guesses.
 *
 * <ul>
 *   <li>Entries are split like everywhere else ({@link AllergyText#items}), then once more on "/" and on the word
 *       "and", outside brackets. A fixed way of writing a whole entry ("n/a", "NKDA") is recognised before that.</li>
 *   <li>A reaction note ("Penicillin (hives)", "Penicillin: rash", "Penicillin - rash") and a salt ("morphine
 *       sulfate") are dropped; what is left is the name.</li>
 *   <li>A name with a drug of {@link DrugGroups} in it is looked for under all the names of that group. Another
 *       short name (up to four plain words) is looked for as written. Anything else, a negative or "tolerates"
 *       statement, a long sentence, a name in another script, cannot be read.</li>
 * </ul>
 * The text is patient data and must not be logged.
 */
final class AllergyRecord {

    /** One readable entry. */
    record Entry(String name, List<List<String>> terms, boolean tableDrug) {

        /** The length in tokens of the longest term of this entry at {@code index}, or 0. */
        int matchAt(List<PlanTokens.Token> tokens, int index) {
            int longest = 0;
            for (List<String> term : terms) {
                longest = Math.max(longest, PlanTokens.matchLength(tokens, index, term));
            }
            return longest;
        }
    }

    private static final Set<String> NOT_DOCUMENTED = Set.of(
            "unknown", "unknown allergies", "not documented", "not known", "n/a", "na", "不详", "未知");
    private static final Set<String> NOT_A_NAME = Set.of(
            "no", "not", "denies", "denied", "without", "tolerates", "tolerated", "tolerating", "negative", "never");
    private static final Set<String> SALTS = Set.of(
            "sulfate", "hydrochloride", "hcl", "sodium", "potassium", "phosphate", "acetate", "tartrate", "maleate",
            "mesylate", "succinate", "citrate", "bromide", "besylate");
    private static final Pattern BRACKETS = Pattern.compile("\\([^)]*\\)|（[^）]*）");
    private static final Pattern REACTION = Pattern.compile(":|：|\\s[-–—]\\s");
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 '.\\-]*");
    private static final int MAX_NAME_WORDS = 4;

    private final List<Entry> entries;
    private final int unreadable;
    private final boolean noneKnown;

    private AllergyRecord(List<Entry> entries, int unreadable, boolean noneKnown) {
        this.entries = entries;
        this.unreadable = unreadable;
        this.noneKnown = noneKnown;
    }

    static AllergyRecord parse(String text) {
        Map<String, Entry> entries = new LinkedHashMap<>();
        int unreadable = 0;
        boolean noneKnown = false;
        for (String item : AllergyText.items(text)) {
            for (String piece : pieces(item)) {
                if (AllergyText.isNoneKnown(piece)) {
                    noneKnown = true;
                } else if (NOT_DOCUMENTED.contains(normalize(piece))) {
                    continue;
                } else if (normalize(piece).equals(normalize(AllergyText.UNSPECIFIED))) {
                    unreadable++;
                } else {
                    Entry entry = readEntry(piece);
                    if (entry == null) {
                        unreadable++;
                    } else {
                        entries.putIfAbsent(normalize(entry.name()), entry);
                    }
                }
            }
        }
        return new AllergyRecord(List.copyOf(entries.values()), unreadable, noneKnown);
    }

    List<Entry> entries() {
        return entries;
    }

    int unreadable() {
        return unreadable;
    }

    boolean noneKnown() {
        return noneKnown;
    }

    // ----- one entry -----

    private static Entry readEntry(String piece) {
        String name = nameOf(piece);
        List<PlanTokens.Token> tokens = PlanTokens.of(name).stream().filter(PlanTokens.Token::isWord).toList();
        if (tokens.isEmpty() || tokens.stream().anyMatch(token -> NOT_A_NAME.contains(token.text()))) {
            return null;
        }
        List<List<String>> group = DrugGroups.termsOfGroupsIn(tokens);
        if (!group.isEmpty()) {
            return new Entry(name, group, true);
        }
        if (tokens.size() <= MAX_NAME_WORDS && PLAIN_NAME.matcher(name).matches()) {
            return new Entry(name, List.of(tokens.stream().map(PlanTokens.Token::text).toList()), false);
        }
        return null;
    }

    /** The name without the reaction note and the salt. */
    private static String nameOf(String piece) {
        String name = BRACKETS.matcher(piece).replaceAll(" ");
        java.util.regex.Matcher reaction = REACTION.matcher(name);
        if (reaction.find()) {
            name = name.substring(0, reaction.start());
        }
        List<String> words = new ArrayList<>(List.of(name.trim().split("\\s+")));
        while (words.size() > 1 && SALTS.contains(words.get(words.size() - 1).toLowerCase(Locale.ROOT))) {
            words.remove(words.size() - 1);
        }
        return String.join(" ", words).trim();
    }

    // ----- splitting -----

    /** One entry as one or more pieces: split on "/" and on the word "and" outside brackets, unless it is fixed. */
    private static List<String> pieces(String item) {
        if (isFixed(item)) {
            return List.of(item);
        }
        boolean brackets = balanced(item);
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        int i = 0;
        while (i < item.length()) {
            char c = item.charAt(i);
            if (brackets) {
                depth += bracketStep(c);
            }
            int skip = depth == 0 ? separatorLength(item, i) : 0;
            if (skip > 0) {
                pieces.add(current.toString());
                current.setLength(0);
                i += skip;
            } else {
                current.append(c);
                i++;
            }
        }
        pieces.add(current.toString());
        return pieces.stream().map(String::trim).filter(piece -> !piece.isEmpty()).toList();
    }

    private static boolean isFixed(String item) {
        String key = normalize(item);
        return AllergyText.isNoneKnown(item) || NOT_DOCUMENTED.contains(key)
                || key.equals(normalize(AllergyText.UNSPECIFIED));
    }

    /** The length of the separator at {@code index} ("/", "and" as a whole word, "and/or"), or 0. */
    private static int separatorLength(String text, int index) {
        if (text.charAt(index) == '/') {
            return 1;
        }
        boolean word = text.regionMatches(true, index, "and", 0, 3)
                && (index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1)))
                && (index + 3 == text.length() || !Character.isLetterOrDigit(text.charAt(index + 3)));
        if (!word) {
            return 0;
        }
        return text.regionMatches(true, index + 3, "/or", 0, 3) ? 6 : 3;
    }

    private static boolean balanced(String text) {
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

    private static String normalize(String text) {
        String key = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        while (key.endsWith(".") || key.endsWith("。")) {
            key = key.substring(0, key.length() - 1).trim();
        }
        return key;
    }
}
