package com.kerosenelabs.jingle;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The scaffolder and the project loader must agree before either touches a definition. */
public final class ResourceNames {
    /** Reserved supporting file stems under a resource directory that cannot be used as resource names. */
    public static final Set<String> SUPPORT = Set.of("service", "validation", "policy", "events", "errors", "tests");
    private static final Set<String> RESERVED = Set.of("event", "error", "test");
    private static final Map<String, String> SPECIAL = Map.of(
            "person", "people", "child", "children", "mouse", "mice",
            "equipment", "equipment", "health", "health", "authentication", "authentication",
            "analysis", "analyses", "data", "data", "news", "news");

    /**
     * Converts a PascalCase resource name into a lowercase snake_case file stem.
     *
     * @param name resource name in PascalCase
     * @return snake_case stem
     */
    public static String stem(String name) {
        return name.replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    /**
     * Converts a snake_case resource stem into its pluralized directory and table name.
     *
     * @param stem singular snake_case resource stem
     * @return pluralized directory/table name
     */
    public static String directory(String stem) {
        int start = stem.lastIndexOf('_') + 1;
        String word = stem.substring(start);
        String plural = SPECIAL.get(word);
        if (plural == null) {
            if (word.matches(".*[^aeiou]y")) plural = word.substring(0, word.length() - 1) + "ies";
            else if (word.matches(".*(s|x|z|ch|sh)")) plural = word + "es";
            else plural = word + "s";
        }
        return stem.substring(0, start) + plural;
    }

    /**
     * Validates a resource name and returns its lowercase snake_case stem.
     *
     * @param name candidate PascalCase resource name
     * @return snake_case stem
     * @throws SourceError with {@code JGL201} if the name is reserved or not PascalCase
     */
    public static String checkedStem(String name) {
        validate(new Lexer.Token(Lexer.Kind.NAME, name, 0, 0, "NAME"));
        return stem(name);
    }

    /**
     * Validates that a resource declaration token uses an unreserved PascalCase identifier.
     *
     * @param name resource name token to validate
     * @throws SourceError with {@code JGL201} if the name is reserved or not PascalCase
     */
    static void validate(Lexer.Token name) {
        String stem = stem(name.text());
        if (SUPPORT.contains(stem) || RESERVED.contains(stem) || Lexer.wordKind(name.text()) != Lexer.Kind.NAME) {
            throw new SourceError(name, "JGL201", "Reserved resource name '" + name.text() + "'.");
        }
        if (!name.text().matches("[A-Z][a-zA-Z0-9]*")) {
            throw new SourceError(name, "JGL201", "Use a PascalCase resource name.");
        }
    }

    /** Prevents instantiation of this naming utility. */
    private ResourceNames() {}
}
