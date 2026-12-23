package com.kerosenelabs.jingle.syntax;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable lexical rule table configuring a language-agnostic {@link Scanner}.
 *
 * <p>Supplying distinct {@code LexerRules} instances lets the same {@code Scanner} tokenize
 * multiple DSLs or configuration languages without hardcoding any language keywords or types.</p>
 *
 * @param keywords        reserved word tokens classified as {@link TokenKind#KEYWORD}
 * @param typeNames       built-in type tokens classified as {@link TokenKind#TYPE}
 * @param booleanLiterals boolean literal tokens classified as {@link TokenKind#BOOLEAN}
 * @param commentPrefix   single character starting a line comment (for example, {@code '#'})
 * @param punctuation     characters emitted individually as {@link TokenKind#SYMBOL} tokens
 */
public record LexerRules(
        Set<String> keywords,
        Set<String> typeNames,
        Set<String> booleanLiterals,
        char commentPrefix,
        String punctuation
) {
    /**
     * Canonical constructor validating non-null inputs and copying sets defensively.
     *
     * @throws NullPointerException if {@code keywords}, {@code typeNames}, {@code booleanLiterals},
     *                              or {@code punctuation} is {@code null}
     */
    public LexerRules {
        keywords = Set.copyOf(Objects.requireNonNull(keywords, "keywords must not be null"));
        typeNames = Set.copyOf(Objects.requireNonNull(typeNames, "typeNames must not be null"));
        booleanLiterals = Set.copyOf(Objects.requireNonNull(booleanLiterals, "booleanLiterals must not be null"));
        Objects.requireNonNull(punctuation, "punctuation must not be null");
    }

    /**
     * Classifies an identifier word according to these rules.
     *
     * @param word non-empty identifier word
     * @return {@link TokenKind#TYPE}, {@link TokenKind#BOOLEAN}, {@link TokenKind#KEYWORD}, or {@link TokenKind#NAME}
     */
    public TokenKind classifyWord(String word) {
        if (typeNames.contains(word)) return TokenKind.TYPE;
        if (booleanLiterals.contains(word)) return TokenKind.BOOLEAN;
        return keywords.contains(word) ? TokenKind.KEYWORD : TokenKind.NAME;
    }

    /**
     * Creates minimal default rules with {@code '#'} comments, {@code true}/{@code false} booleans,
     * and common punctuation ({@code {}[]:,+()}).
     *
     * @param keywords  language keywords
     * @param typeNames built-in type names
     * @return configured {@code LexerRules}
     */
    public static LexerRules of(Set<String> keywords, Set<String> typeNames) {
        return new LexerRules(keywords, typeNames, Set.of("true", "false"), '#', "{}[]:,+()");
    }
}
