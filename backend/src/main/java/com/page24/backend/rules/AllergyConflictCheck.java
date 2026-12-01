package com.page24.backend.rules;

import com.page24.backend.rules.PlanTokens.Token;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Looks in the order medication and in the plan for the drugs of an allergy record, and tells apart the plan that
 * <em>names</em> an allergy from the plan that <em>gives</em> the drug.
 *
 * <p>The plan is cut into clauses at full stops, semicolons, line ends and commas. A drug word of the record (or of
 * its group, see {@link DrugGroups}) in a clause is
 * <ul>
 *   <li>a {@link FindingKind#MENTION} when a cue sits right next to it: before it "allergic to", "allergy to",
 *       "anaphylaxis to", "Allergies:", "history of reaction to", "avoid", "do not give|use|administer"; after it
 *       "allergy", "-free", "(is) contraindicated", "should be avoided". "Right next to" means that only "all", "any",
 *       brackets and other drug names joined by "and", "or" or "/" stand in between;</li>
 *   <li>a {@link FindingKind#CONTRADICTS_RECORD} when the cue is an allergy statement that is negated next to it
 *       ("denies penicillin allergy", "no known allergy to amoxicillin", "penicillin allergy ruled out"), and also
 *       when the plan says "no known drug allergies" while the record has a drug of the table;</li>
 *   <li>a {@link FindingKind#CONFLICT} in every other case, also when the cue is behind "monitor for", "watch for",
 *       "assess for", because that sentence is about the drug being in use.</li>
 * </ul>
 * After "Allergies:" and "allergic to" a comma continues the list of names ("Allergic to penicillin, sulfa"), as long
 * as the next part is a short name without a verb; "Allergic to penicillin, give amoxicillin" is not. The drug of the
 * order is always a conflict.
 *
 * <p>Known to be wrong sometimes: a plan that says a drug was stopped is reported; "Avoid ibuprofen, naproxen" reports
 * naproxen; "Avoid use of amoxicillin" reports amoxicillin. When in doubt the check reports. The text is patient data
 * and must not be logged.
 */
final class AllergyConflictCheck {

    private record Cue(List<String> words, boolean allergyStatement, boolean extendsList) {

        static Cue of(boolean allergyStatement, boolean extendsList, String words) {
            return new Cue(List.of(words.split(" ")), allergyStatement, extendsList);
        }
    }

    /** What a list started by "allergic to" gives to the parts after a comma. */
    private record Inherited(boolean blocked, boolean negated) {
    }

    private static final List<Cue> CUES_BEFORE = List.of(
            Cue.of(true, true, "allergic to"),
            Cue.of(true, true, "allergy to"),
            Cue.of(true, true, "allergies to"),
            Cue.of(true, true, "allergies :"),
            Cue.of(true, true, "allergy :"),
            Cue.of(true, false, "allergic reaction to"),
            Cue.of(true, false, "anaphylaxis to"),
            Cue.of(true, false, "history of reaction to"),
            Cue.of(true, false, "history of allergy to"),
            Cue.of(true, false, "history of allergic reaction to"),
            Cue.of(true, false, "history of anaphylaxis to"),
            Cue.of(true, false, "history of hypersensitivity to"),
            Cue.of(false, false, "avoid"),
            Cue.of(false, false, "do not give"),
            Cue.of(false, false, "do not use"),
            Cue.of(false, false, "do not administer"),
            Cue.of(false, false, "don't give"),
            Cue.of(false, false, "don't use"),
            Cue.of(false, false, "don't administer"));

    private static final List<Cue> CUES_AFTER = List.of(
            Cue.of(true, false, "allergy"),
            Cue.of(true, false, "allergies"),
            Cue.of(false, false, "- free"),
            Cue.of(false, false, "contraindicated"),
            Cue.of(false, false, "is contraindicated"),
            Cue.of(false, false, "are contraindicated"),
            Cue.of(false, false, "should be avoided"),
            Cue.of(false, false, "must be avoided"));

    private static final Set<String> JOINERS = Set.of("and", "or", "/", "all", "any");
    private static final Set<String> NEGATIONS = Set.of("no", "not", "denies", "denied", "denying", "without");
    private static final Set<String> BETWEEN_NEGATION_AND_ALLERGY = Set.of(
            "known", "drug", "drugs", "medication", "medications", "history", "of");
    private static final Set<String> MONITORING = Set.of(
            "monitor", "monitoring", "watch", "assess", "assessing", "observe", "screen", "check", "evaluate");
    private static final Set<String> AFTER_ALLERGY = Set.of("was", "is", "has", "have", "been", "were", "are", "being");
    private static final Set<String> NO_DRUG_ALLERGY_WORDS = Set.of("drug", "drugs", "medication", "medications");
    private static final Set<String> NO_ALLERGY_ABBREVIATIONS = Set.of("nkda", "nka", "nkma");
    private static final Set<String> NOT_A_NAME = Set.of(
            "give", "given", "gives", "giving", "start", "started", "starting", "use", "used", "using", "administer",
            "administered", "initiate", "begin", "continue", "resume", "premedicate", "prescribe", "prescribed",
            "order", "ordered", "take", "taking", "switch", "replace", "instead", "but", "then", "with", "for", "if",
            "when", "while", "monitor", "assess", "watch", "avoid", "plan", "recommend", "recommended", "consider",
            "is", "are", "was", "were", "has", "have", "had", "on", "at", "by", "from", "will", "should", "can", "may",
            "must", "not", "no", "patient", "reports", "reported", "due", "because");
    private static final Pattern SENTENCE_END = Pattern.compile("[;；。]|\\.(?=\\s|$)");
    private static final String COMMAS = ",，、";
    private static final int MAX_LIST_WORDS = 4;
    /** How many words away from a term the cues are looked for; keeps a very long clause from costing much. */
    private static final int LOOK_LIMIT = 40;

    private AllergyConflictCheck() {
    }

    /**
     * All findings, the medication of the order first, then the plan in reading order. The same finding twice on a
     * line is kept once.
     */
    static List<AllergyFinding> findings(String content, String medication, List<AllergyRecord.Entry> entries) {
        Set<AllergyFinding> found = new LinkedHashSet<>();
        if (medication != null) {
            new PartScan(PlanTokens.of(medication), entries, 0, found).orderMedication();
        }
        String[] lines = content == null ? new String[0] : content.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            for (String sentence : SENTENCE_END.split(lines[index])) {
                Inherited inherited = null;
                for (String part : splitOutsideBrackets(sentence)) {
                    PartScan scan = new PartScan(PlanTokens.of(part), entries, index + 1, found);
                    inherited = scan.plan(inherited);
                }
            }
        }
        return List.copyOf(found);
    }

    /** One clause of the plan, or the medication of the order, read against the entries of the record. */
    private static final class PartScan {

        private final List<Token> tokens;
        private final int size;
        private final boolean[] drug;
        private final List<AllergyRecord.Entry> entries;
        private final int line;
        private final Set<AllergyFinding> found;

        PartScan(List<Token> tokens, List<AllergyRecord.Entry> entries, int line, Set<AllergyFinding> found) {
            this.tokens = tokens;
            this.size = tokens.size();
            this.entries = entries;
            this.line = line;
            this.found = found;
            this.drug = new boolean[size];
            for (int i = 0; i < size; i++) {
                int length = DrugGroups.tableMatchAt(tokens, i);
                for (AllergyRecord.Entry entry : entries) {
                    length = Math.max(length, entry.matchAt(tokens, i));
                }
                for (int k = 0; k < length; k++) {
                    drug[i + k] = true;
                }
            }
        }

        void orderMedication() {
            forEachTermOfTheRecord((entry, start, length) -> found.add(new AllergyFinding(
                    FindingKind.CONFLICT, entry.name(), termText(start, length), FindingLocation.ORDER_MEDICATION,
                    0)));
        }

        /** Reads the clause; returns what a following part after a comma inherits, or null. */
        Inherited plan(Inherited inherited) {
            boolean listItem = inherited != null && isList(0);
            forEachTermOfTheRecord((entry, start, length) -> {
                FindingKind kind = kindOfTerm(start, length, listItem ? inherited : null);
                found.add(new AllergyFinding(kind, entry.name(), termText(start, length), FindingLocation.PLAN, line));
            });
            noKnownDrugAllergies();
            Inherited own = listStartedHere();
            if (own != null) {
                return own;
            }
            return listItem ? inherited : null;
        }

        // ----- terms of the record -----

        private interface TermVisitor {
            void visit(AllergyRecord.Entry entry, int start, int length);
        }

        private void forEachTermOfTheRecord(TermVisitor visitor) {
            for (int i = 0; i < size; i++) {
                for (AllergyRecord.Entry entry : entries) {
                    int length = entry.matchAt(tokens, i);
                    if (length > 0) {
                        visitor.visit(entry, i, length);
                    }
                }
            }
        }

        private String termText(int start, int length) {
            List<String> words = new ArrayList<>();
            for (int k = start; k < start + length; k++) {
                words.add(tokens.get(k).text());
            }
            return String.join(" ", words);
        }

        // ----- what stands next to a term -----

        private FindingKind kindOfTerm(int start, int length, Inherited inherited) {
            int end = skipJoinersBackwards(start - 1);
            Cue before = cueBefore(end);
            if (before != null) {
                int cueStart = end - before.words().size() + 1;
                return kind(before.allergyStatement(), blockedBefore(cueStart), negatedBefore(cueStart));
            }
            int after = skipJoinersForwards(start + length);
            Cue behind = cueAfter(after);
            if (behind != null) {
                boolean negated = negatedBefore(start) || negatedAfter(after + behind.words().size());
                return kind(behind.allergyStatement(), blockedBefore(start), negated);
            }
            if (inherited != null) {
                return kind(true, inherited.blocked(), inherited.negated());
            }
            return FindingKind.CONFLICT;
        }

        private static FindingKind kind(boolean allergyStatement, boolean blocked, boolean negated) {
            if (blocked) {
                return FindingKind.CONFLICT;
            }
            return allergyStatement && negated ? FindingKind.CONTRADICTS_RECORD : FindingKind.MENTION;
        }

        /** The index of the last token before {@code from} (inclusive) that is not one of the joined names. */
        private int skipJoinersBackwards(int from) {
            int p = from;
            while (p >= 0 && from - p < LOOK_LIMIT && isJoiner(p)) {
                p--;
            }
            return p;
        }

        private int skipJoinersForwards(int from) {
            int q = from;
            while (q < size && q - from < LOOK_LIMIT && isJoiner(q)) {
                q++;
            }
            return q;
        }

        private boolean isJoiner(int index) {
            Token token = tokens.get(index);
            return token.inParen() || token.isBracket() || JOINERS.contains(token.text()) || drug[index];
        }

        /** The longest cue that ends at {@code end}, or null. */
        private Cue cueBefore(int end) {
            Cue best = null;
            for (Cue cue : CUES_BEFORE) {
                int start = end - cue.words().size() + 1;
                if (start >= 0 && matches(cue, start) && (best == null || cue.words().size() > best.words().size())) {
                    best = cue;
                }
            }
            return best;
        }

        private Cue cueAfter(int start) {
            Cue best = null;
            for (Cue cue : CUES_AFTER) {
                if (matches(cue, start) && (best == null || cue.words().size() > best.words().size())) {
                    best = cue;
                }
            }
            return best;
        }

        private boolean matches(Cue cue, int start) {
            if (start < 0 || start + cue.words().size() > size) {
                return false;
            }
            for (int k = 0; k < cue.words().size(); k++) {
                if (!tokens.get(start + k).text().equals(cue.words().get(k))) {
                    return false;
                }
            }
            return true;
        }

        /** "Monitor for", "watch for", "assess for" ... before {@code limit} in the same clause. */
        private boolean blockedBefore(int limit) {
            for (int k = Math.min(limit, size) - 1; k > 0 && limit - k <= LOOK_LIMIT; k--) {
                String text = tokens.get(k).text();
                if (text.equals(":")) {
                    return false;
                }
                if (text.equals("for") && MONITORING.contains(tokens.get(k - 1).text())) {
                    return true;
                }
            }
            return false;
        }

        /** A negation right before {@code limit}: "no", "not", "denies", "without", "negative for", "ruled out". */
        private boolean negatedBefore(int limit) {
            int p = limit - 1;
            while (p >= 0 && limit - p <= LOOK_LIMIT
                    && (isJoiner(p) || BETWEEN_NEGATION_AND_ALLERGY.contains(tokens.get(p).text()))) {
                p--;
            }
            if (p < 0) {
                return false;
            }
            String text = tokens.get(p).text();
            String previous = p > 0 ? tokens.get(p - 1).text() : "";
            return NEGATIONS.contains(text) || (text.equals("for") && previous.equals("negative"))
                    || (text.equals("out") && previous.equals("ruled"));
        }

        /** "ruled out", "excluded", "absent", "not present", "negative" right after the allergy word. */
        private boolean negatedAfter(int from) {
            int q = from;
            while (q < size && AFTER_ALLERGY.contains(tokens.get(q).text())) {
                q++;
            }
            if (q >= size) {
                return false;
            }
            String text = tokens.get(q).text();
            String next = q + 1 < size ? tokens.get(q + 1).text() : "";
            return text.equals("excluded") || text.equals("absent") || text.equals("negative")
                    || (text.equals("ruled") && next.equals("out")) || (text.equals("not") && next.equals("present"));
        }

        // ----- lists after a comma -----

        /**
         * When this clause ends in "allergic to" or "Allergies:" followed only by names, the parts after the next
         * comma that are names too belong to that list.
         */
        private Inherited listStartedHere() {
            for (int end = size - 1; end >= 0; end--) {
                for (Cue cue : CUES_BEFORE) {
                    int start = end - cue.words().size() + 1;
                    if (cue.extendsList() && start >= 0 && matches(cue, start) && isList(end + 1)) {
                        return new Inherited(blockedBefore(start), negatedBefore(start));
                    }
                }
            }
            return null;
        }

        /** True when everything from {@code from} on is a short list of names: no verb, no number, not empty. */
        private boolean isList(int from) {
            int words = 0;
            for (int k = from; k < size; k++) {
                Token token = tokens.get(k);
                if (token.inParen() || token.isBracket() || JOINERS.contains(token.text())) {
                    continue;
                }
                boolean name = token.isWord() && token.text().chars().allMatch(Character::isLetter)
                        && !NOT_A_NAME.contains(token.text());
                if (!name && !token.text().equals("-")) {
                    return false;
                }
                if (name && ++words > MAX_LIST_WORDS) {
                    return false;
                }
            }
            return words > 0;
        }

        // ----- "no known drug allergies" -----

        private void noKnownDrugAllergies() {
            for (int i = 0; i < size; i++) {
                int length = noAllergiesPhraseAt(i);
                if (length > 0) {
                    String phrase = termText(i, length);
                    for (AllergyRecord.Entry entry : entries) {
                        if (entry.tableDrug()) {
                            found.add(new AllergyFinding(FindingKind.CONTRADICTS_RECORD, entry.name(), phrase,
                                    FindingLocation.PLAN, line));
                        }
                    }
                }
            }
        }

        /** The length of "NKDA" or "no (known) (drug) allergies" at {@code index}, or 0; not "no allergy to ...". */
        private int noAllergiesPhraseAt(int index) {
            String first = tokens.get(index).text();
            if (NO_ALLERGY_ABBREVIATIONS.contains(first)) {
                return 1;
            }
            if (!first.equals("no")) {
                return 0;
            }
            int q = index + 1;
            q += wordAt(q, "known") ? 1 : 0;
            q += q < size && NO_DRUG_ALLERGY_WORDS.contains(tokens.get(q).text()) ? 1 : 0;
            if (!(wordAt(q, "allergies") || wordAt(q, "allergy")) || wordAt(q + 1, "to")) {
                return 0;
            }
            return q + 1 - index;
        }

        private boolean wordAt(int index, String word) {
            return index < size && tokens.get(index).text().equals(word);
        }
    }

    /** Splits at commas that are not inside brackets (all of them when the brackets do not match up). */
    private static List<String> splitOutsideBrackets(String text) {
        boolean brackets = balanced(text);
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (brackets && (c == '(' || c == '（')) {
                depth++;
            } else if (brackets && (c == ')' || c == '）')) {
                depth--;
            }
            if (depth == 0 && COMMAS.indexOf(c) >= 0) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString());
        return parts;
    }

    private static boolean balanced(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '（') {
                depth++;
            } else if ((c == ')' || c == '）') && --depth < 0) {
                return false;
            }
        }
        return depth == 0;
    }
}
