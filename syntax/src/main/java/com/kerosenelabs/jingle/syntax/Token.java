package com.kerosenelabs.jingle.syntax;

import java.util.Objects;

/**
 * An immutable lexical or layout token located in a Jingle source file.
 *
 * <p>Positions are zero-based UTF-16 code units matching LSP conventions. A token never spans
 * multiple lines. One-based human-readable locations are available through {@link #location()}.</p>
 *
 * @param kind   classification of the token
 * @param text   exact source slice (empty for synthetic layout/newline/EOF markers)
 * @param line   zero-based line index
 * @param column zero-based starting column in UTF-16 code units
 * @param file   optional logical source file name, or {@code null} for unnamed snippets
 */
public record Token(TokenKind kind, String text, int line, int column, String file) {
    /**
     * Canonical constructor validating non-null {@code kind} and {@code text}.
     *
     * @throws NullPointerException if {@code kind} or {@code text} is {@code null}
     */
    public Token {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(text, "text must not be null");
    }

    /**
     * Convenience constructor for tokens without an associated file name.
     *
     * @param kind   token classification
     * @param text   exact source slice
     * @param line   zero-based line index
     * @param column zero-based column index
     */
    public Token(TokenKind kind, String text, int line, int column) {
        this(kind, text, line, column, null);
    }

    /**
     * Returns the exclusive ending column of this token.
     *
     * @return {@code column + text.length()}
     */
    public int endColumn() {
        return column + text.length();
    }

    /**
     * Formats this token's position as a one-based {@code "file:line:column"} string.
     *
     * @return human-readable location string
     */
    public String location() {
        return (file == null ? "" : file + ":") + (line + 1) + ":" + (column + 1);
    }

    /**
     * Checks whether this token's raw text exactly matches {@code expected}.
     *
     * @param expected text to compare against
     * @return {@code true} if {@code text.equals(expected)}
     */
    public boolean isText(String expected) {
        return text.equals(expected);
    }

    /**
     * Reports whether this token is a {@link TokenKind#NAME}.
     *
     * @return {@code true} if {@code kind == TokenKind.NAME}
     */
    public boolean isName() {
        return kind == TokenKind.NAME;
    }

    /**
     * Reports whether this token is a {@link TokenKind#STRING}.
     *
     * @return {@code true} if {@code kind == TokenKind.STRING}
     */
    public boolean isString() {
        return kind == TokenKind.STRING;
    }

    /**
     * Reports whether this token is a {@link TokenKind#INTEGER}.
     *
     * @return {@code true} if {@code kind == TokenKind.INTEGER}
     */
    public boolean isInteger() {
        return kind == TokenKind.INTEGER;
    }

    /**
     * Reports whether this token marks an end-of-line boundary.
     *
     * @return {@code true} if {@code kind == TokenKind.NEWLINE}
     */
    public boolean isNewline() {
        return kind == TokenKind.NEWLINE;
    }

    /**
     * Reports whether this token marks the end of the source file.
     *
     * @return {@code true} if {@code kind == TokenKind.EOF}
     */
    public boolean isEndOfFile() {
        return kind == TokenKind.EOF;
    }

    /**
     * Computes a single-token {@link SourceSpan} covering this token.
     *
     * @return immutable span from {@code (line, column)} to {@code (line, endColumn)}
     */
    public SourceSpan span() {
        return SourceSpan.of(this);
    }
}
