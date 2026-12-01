package com.page24.backend.rules;

import java.util.ArrayList;
import java.util.List;

/**
 * The drug names the allergy check knows are the same thing: members of one group match each other (an allergy to
 * "penicillin" matches a plan that gives "amoxicillin"). Whole words only, any case, plural allowed.
 *
 * <p>This is a small table for the demo. It has not been checked clinically, and it is far from complete: a drug that
 * is not here is only found when the record names exactly that word. Cross-reactions between groups (penicillin and
 * cephalosporins) are not covered.
 */
final class DrugGroups {

    private static final List<List<List<String>>> GROUPS = List.of(
            group("penicillin", "amoxicillin", "ampicillin", "piperacillin", "nafcillin", "oxacillin",
                    "dicloxacillin", "augmentin", "zosyn"),
            group("sulfa", "sulfonamide", "sulfamethoxazole", "sulfadiazine", "sulfasalazine", "bactrim", "septra"),
            group("nsaid", "aspirin", "ibuprofen", "naproxen", "ketorolac", "diclofenac", "indomethacin",
                    "meloxicam", "celecoxib", "advil", "motrin", "aleve", "toradol"),
            group("acetaminophen", "paracetamol", "tylenol"),
            group("diphenhydramine", "benadryl"),
            group("ivig", "immune globulin", "privigen", "gammagard", "octagam"),
            group("rituximab", "rituxan"),
            group("ocrelizumab", "ocrevus"),
            group("infliximab", "remicade"));

    private DrugGroups() {
    }

    /** The terms of every group that has a member in {@code tokens}; empty when none does. */
    static List<List<String>> termsOfGroupsIn(List<PlanTokens.Token> tokens) {
        List<List<String>> terms = new ArrayList<>();
        for (List<List<String>> group : GROUPS) {
            if (anyAt(tokens, group)) {
                terms.addAll(group);
            }
        }
        return terms;
    }

    /** The length of the longest table term at {@code index}, or 0. */
    static int tableMatchAt(List<PlanTokens.Token> tokens, int index) {
        int longest = 0;
        for (List<List<String>> group : GROUPS) {
            for (List<String> term : group) {
                longest = Math.max(longest, PlanTokens.matchLength(tokens, index, term));
            }
        }
        return longest;
    }

    private static boolean anyAt(List<PlanTokens.Token> tokens, List<List<String>> group) {
        for (int i = 0; i < tokens.size(); i++) {
            for (List<String> term : group) {
                if (PlanTokens.matchLength(tokens, i, term) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<List<String>> group(String... terms) {
        List<List<String>> group = new ArrayList<>();
        for (String term : terms) {
            group.add(List.of(term.split(" ")));
        }
        return List.copyOf(group);
    }
}
