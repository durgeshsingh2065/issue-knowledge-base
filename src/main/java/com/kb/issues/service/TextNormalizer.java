package com.kb.issues.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Text helpers shared by validation and search: tokenizing, stemming, fuzzy comparison, query parsing.
 */
public final class TextNormalizer {

    /** A token is a run of letters/digits (so "java.lang.OutOfMemoryError" -> java, lang, outofmemoryerror). */
    public static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+");
    public static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final int MAX_QUERY_TOKENS = 20;

    /** Words that carry no search meaning ("how to resolve ..."). */
    private static final Set<String> STOP_WORDS = Set.copyOf(Arrays.asList(
            "a", "an", "the", "and", "or", "of", "to", "in", "on", "at", "for", "from", "with", "by",
            "is", "are", "was", "were", "be", "been", "it", "its", "this", "that", "these", "those",
            "how", "what", "why", "when", "where", "which", "who", "do", "does", "did", "can", "could",
            "should", "would", "will", "i", "we", "you", "my", "our", "your", "me", "not", "no", "as",
            "if", "then", "than", "so", "into", "about", "over", "under", "up",
            "resolve", "resolves", "resolved", "resolving", "fix", "fixes", "fixed", "fixing",
            "solve", "solves", "solved", "solving", "issue", "issues", "problem", "problems",
            "help", "please", "get", "getting", "way", "steps"));

    private TextNormalizer() {
    }

    /** Parsed search query: every token, and the meaningful terms (stop words removed). */
    public record ParsedQuery(List<String> allTokens, List<String> terms) {
    }

    public static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null) {
            return tokens;
        }
        var m = TOKEN.matcher(text);
        while (m.find()) {
            tokens.add(m.group().toLowerCase(Locale.ROOT));
        }
        return tokens;
    }

    /** Lower-case text with everything except letters/digits removed ("Out of Memory" -> "outofmemory"). */
    public static String compact(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                sb.appendCodePoint(Character.toLowerCase(cp));
            }
        }
        return sb.toString();
    }

    /** Key used for duplicate-topic detection: trimmed, whitespace collapsed, case-insensitive. */
    public static String topicKey(String topic) {
        if (topic == null) {
            return "";
        }
        return WHITESPACE.matcher(topic.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    public static ParsedQuery parse(String query) {
        List<String> all = tokenize(query);
        if (all.size() > MAX_QUERY_TOKENS) {
            all = new ArrayList<>(all.subList(0, MAX_QUERY_TOKENS));
        }
        Set<String> terms = new LinkedHashSet<>();
        for (String t : all) {
            if (!STOP_WORDS.contains(t)) {
                terms.add(t);
            }
        }
        if (terms.isEmpty()) {
            terms.addAll(all);
        }
        return new ParsedQuery(all, new ArrayList<>(terms));
    }

    /** Very light suffix stemmer: "resolved", "resolving", "resolve" -> "resolv". */
    public static String stem(String word) {
        String s = word;
        if (s.length() > 4 && s.endsWith("ies")) {
            return s.substring(0, s.length() - 3) + "y";
        }
        if (s.length() > 5 && s.endsWith("ing")) {
            s = s.substring(0, s.length() - 3);
        } else if (s.length() > 4 && s.endsWith("ed")) {
            s = s.substring(0, s.length() - 2);
        } else if (s.length() > 5 && s.endsWith("ions")) {
            s = s.substring(0, s.length() - 4);
        } else if (s.length() > 5 && s.endsWith("ion")) {
            s = s.substring(0, s.length() - 3);
        } else if (s.length() > 4 && s.endsWith("es")) {
            s = s.substring(0, s.length() - 2);
        } else if (s.length() > 3 && s.endsWith("s") && !s.endsWith("ss")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.length() > 4 && s.endsWith("e")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /**
     * How well a document token matches a query term, 0 (no match) .. 1 (exact).
     * Exact 1.0, same stem 0.9, word beginning 0.7, inside a word (terms of 6+ letters) 0.55, typo-tolerant 0.5,
     * term contains a longer token 0.4 (weak supporting evidence).
     */
    public static double matchWeight(String term, String token) {
        if (token.equals(term)) {
            return 1.0;
        }
        String ts = stem(term);
        if (ts.length() >= 3 && ts.equals(stem(token))) {
            return 0.9;
        }
        if (term.length() >= 3 && token.startsWith(term)) {
            return 0.7; // word beginning: "rebalanc" ~ "rebalancing"
        }
        if (term.length() >= 6 && token.contains(term)) {
            return 0.55; // inside a longer word, only for long terms
        }
        int maxDist = term.length() >= 8 ? 2 : (term.length() >= 5 ? 1 : 0);
        if (maxDist > 0 && token.length() >= 5 && Math.abs(token.length() - term.length()) <= maxDist
                && withinDistance(term, token, maxDist)) {
            return 0.5;
        }
        if (token.length() >= 5 && term.contains(token)) {
            return 0.4;
        }
        return 0.0;
    }

    /** Bounded Levenshtein: true when the edit distance of a and b is at most {@code max}. */
    static boolean withinDistance(String a, String b, int max) {
        int n = a.length();
        int m = b.length();
        if (Math.abs(n - m) > max) {
            return false;
        }
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            int rowMin = cur[0];
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                rowMin = Math.min(rowMin, cur[j]);
            }
            if (rowMin > max) {
                return false;
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return prev[m] <= max;
    }
}
