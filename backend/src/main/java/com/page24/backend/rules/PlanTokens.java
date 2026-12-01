package com.page24.backend.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cuts a piece of text into lower-case words and the few punctuation marks the allergy rules read ("(", ")", "/", ":",
 * "-"). Words inside brackets are marked, because a reaction note such as "(hives and swelling)" must neither break
 * the line of words around it nor be read as part of it.
 */
final class PlanTokens {

    /** One word or punctuation mark. */
    record Token(String text, boolean inParen) {

        boolean isWord() {
            return Character.isLetterOrDigit(text.charAt(0));
        }

        boolean isBracket() {
            return text.equals("(") || text.equals(")");
        }
    }

    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)?|[()（）/:：\\-–]");

    private PlanTokens() {
    }

    static List<Token> of(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        boolean balanced = bracketsBalanced(lower);
        List<Token> tokens = new ArrayList<>();
        int depth = 0;
        Matcher matcher = TOKEN.matcher(lower);
        while (matcher.find()) {
            String token = normalized(matcher.group());
            boolean opening = token.equals("(");
            if (balanced && opening) {
                depth++;
            }
            tokens.add(new Token(token, depth > 0));
            if (balanced && token.equals(")")) {
                depth--;
            }
        }
        return tokens;
    }

    /** The length in tokens of {@code term} (its words, the last one also in the plural) at {@code index}, or 0. */
    static int matchLength(List<Token> tokens, int index, List<String> term) {
        int length = term.size();
        if (index + length > tokens.size()) {
            return 0;
        }
        for (int k = 0; k < length; k++) {
            String word = tokens.get(index + k).text();
            String expected = term.get(k);
            boolean last = k == length - 1;
            if (!word.equals(expected) && !(last && word.equals(expected + "s"))) {
                return 0;
            }
        }
        return length;
    }

    private static String normalized(String token) {
        return switch (token) {
            case "（" -> "(";
            case "）" -> ")";
            case "：" -> ":";
            case "–" -> "-";
            default -> token;
        };
    }

    private static boolean bracketsBalanced(String text) {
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
