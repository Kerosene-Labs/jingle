package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.syntax.TokenKind;

import java.util.List;

/**
 * Compatibility facade delegating lexical scanning to {@link JingleGrammar#SCANNER} in {@code jingle-syntax}.
 * Tolerant of unfinished source so the editor and interpreter share one tokenization.
 */
public final class Lexer {
    /** Token categories produced by scanning and layout. */
    public enum Kind { KEYWORD, TYPE, BOOLEAN, INTEGER, STRING, NAME, SYMBOL, COMMENT, INVALID, NEWLINE, INDENT, DEDENT, EOF }

    /**
     * Single lexical or layout token. Positions are zero-based UTF-16 code units; tokens never cross a line.
     *
     * @param kind   token classification
     * @param text   raw source slice for the token
     * @param line   zero-based line index
     * @param column zero-based UTF-16 column offset
     * @param file   optional source key or file path ({@code null} for anonymous sources)
     */
    public record Token(Kind kind, String text, int line, int column, String file) {
        /**
         * Creates an anonymous token without a source file key.
         *
         * @param kind   token classification
         * @param text   raw source slice
         * @param line   zero-based line index
         * @param column zero-based UTF-16 column offset
         */
        public Token(Kind kind, String text, int line, int column) {
            this(kind, text, line, column, null);
        }

        /**
         * Formats the token's one-based location as {@code [file:]line:column}.
         *
         * @return human-readable location string
         */
        String location() {
            return (file == null ? "" : file + ":") + (line + 1) + ":" + (column + 1);
        }
    }

    /** Prevents instantiation of this lexer facade. */
    private Lexer() {}

    /**
     * Tokenizes anonymous Jingle source text without applying indentation layout.
     *
     * @param source raw source text
     * @return scanned token list
     */
    public static List<Token> scan(String source) {
        return scan(source, null);
    }

    /**
     * Tokenizes Jingle source text associated with {@code file} without applying indentation layout.
     *
     * @param source raw source text
     * @param file   source key or file path (may be {@code null})
     * @return scanned token list
     */
    public static List<Token> scan(String source, String file) {
        return JingleGrammar.SCANNER.tokenize(source, file).stream().map(Lexer::fromSyntax).toList();
    }

    /**
     * Classifies an identifier word as a keyword, built-in type, boolean literal, or plain name.
     *
     * @param word identifier text to classify
     * @return resolved token kind
     */
    static Kind wordKind(String word) {
        return mapKind(JingleGrammar.SCANNER.classifyWord(word));
    }

    /**
     * Converts a {@code jingle-syntax} token into a {@link Token}.
     *
     * @param token syntax-module token
     * @return equivalent interpreter token
     */
    static Token fromSyntax(com.kerosenelabs.jingle.syntax.Token token) {
        return new Token(mapKind(token.kind()), token.text(), token.line(), token.column(), token.file());
    }

    /**
     * Converts an interpreter {@link Token} into a {@code jingle-syntax} token.
     *
     * @param token interpreter token
     * @return equivalent syntax-module token
     */
    static com.kerosenelabs.jingle.syntax.Token toSyntax(Token token) {
        return new com.kerosenelabs.jingle.syntax.Token(mapSyntaxKind(token.kind()), token.text(),
                token.line(), token.column(), token.file());
    }

    /** Maps a {@link TokenKind} from {@code jingle-syntax} to the matching {@link Kind}. */
    private static Kind mapKind(TokenKind kind) {
        return Kind.valueOf(kind.name());
    }

    /** Maps an interpreter {@link Kind} to the matching {@code jingle-syntax} {@link TokenKind}. */
    private static TokenKind mapSyntaxKind(Kind kind) {
        return TokenKind.valueOf(kind.name());
    }
}
