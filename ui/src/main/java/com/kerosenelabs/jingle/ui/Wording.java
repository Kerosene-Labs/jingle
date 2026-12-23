package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.ResourceNames;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Turns names from Jingle source into words for the people using the console. */
final class Wording {
    private static final Set<String> INITIALISMS = Set.of("id", "url", "api", "sku", "vat", "pdf", "csv");
    private static final Map<String, String> IRREGULAR = Map.of(
            "people", "person", "children", "child", "mice", "mouse", "analyses", "analysis");

    /** Utility class; not instantiable. */
    private Wording() {}

    /**
     * Splits {@code unit_price}, {@code unitPrice}, and {@code unit-price} into lower-case words,
     * keeping known initialisms such as {@code ID} and {@code URL} upper-cased.
     *
     * @param name source identifier
     * @return space-separated words
     */
    static String words(String name) {
        var out = new StringBuilder();
        String spaced = name.replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2").replaceAll("([a-z0-9])([A-Z])", "$1 $2");
        for (String word : spaced.split("[ _-]+")) {
            if (word.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            String lower = word.toLowerCase(Locale.ROOT);
            out.append(INITIALISMS.contains(lower) ? lower.toUpperCase(Locale.ROOT) : lower);
        }
        return out.isEmpty() ? name : out.toString();
    }

    /**
     * Formats an identifier into a capitalized UI label.
     *
     * @param name source identifier
     * @return capitalized label
     */
    static String label(String name) {
        return sentence(words(name));
    }

    /**
     * Capitalizes the first character of {@code words}.
     *
     * @param words phrase to capitalize
     * @return sentence-cased string
     */
    static String sentence(String words) {
        return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    /**
     * Converts {@code words} into a lowercase hyphenated URL slug.
     *
     * @param words phrase to slugify
     * @return URL-safe slug
     */
    static String slug(String words) {
        return words.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
    }

    /**
     * Returns the singular of a plural path segment, or {@code null} when the segment does not name
     * a collection.
     *
     * @param segment raw path segment
     * @return singularized phrase, or {@code null}
     */
    static String singular(String segment) {
        String words = words(segment);
        int start = words.lastIndexOf(' ') + 1;
        String word = words.substring(start);
        if (IRREGULAR.containsKey(word)) return words.substring(0, start) + IRREGULAR.get(word);
        if (ResourceNames.directory(word).equals(word)) return null; // News and health have no singular.
        for (String candidate : candidates(word)) {
            if (!candidate.isEmpty() && !candidate.equals(word) && ResourceNames.directory(candidate).equals(word)) {
                return words.substring(0, start) + candidate;
            }
        }
        return null;
    }

    /**
     * Generates candidate singular forms for a lowercase English plural word by stripping {@code ies},
     * {@code es}, or trailing {@code s}.
     *
     * @param word lowercase word to singularize
     * @return list of candidate singular strings
     */
    private static List<String> candidates(String word) {
        if (word.endsWith("ies")) return List.of(word.substring(0, word.length() - 3) + "y");
        // Addresses, statuses, boxes and dishes drop "es". Messages, houses and sizes drop "s".
        if (word.matches(".*(ss|[^aeo]us|x|ch|sh)es")) return List.of(word.substring(0, word.length() - 2));
        return word.matches(".*[^siu]s") ? List.of(word.substring(0, word.length() - 1)) : List.of();
    }
}
