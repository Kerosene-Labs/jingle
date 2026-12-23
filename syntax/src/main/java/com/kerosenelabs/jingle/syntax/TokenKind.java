package com.kerosenelabs.jingle.syntax;

/**
 * Classification of lexical and synthetic layout tokens produced from Jingle source code.
 *
 * <p>{@link #INDENT} and {@link #DEDENT} are synthetic block markers emitted by
 * {@link IndentationLayout}; they are not emitted directly by {@link Scanner}.</p>
 */
public enum TokenKind {
    /** Language keyword such as {@code resource}, {@code access}, {@code endpoint}, or {@code return}. */
    KEYWORD,
    /** Built-in scalar or container type keyword such as {@code Text}, {@code Number}, or {@code List}. */
    TYPE,
    /** Boolean literal ({@code true} or {@code false}). */
    BOOLEAN,
    /** Signed integer literal token. */
    INTEGER,
    /** Double-quoted string literal (retaining quotes and escapes verbatim). */
    STRING,
    /** User-defined identifier such as a resource, field, function, or variable name. */
    NAME,
    /** Single-character punctuation symbol configured by {@link LexerRules#punctuation()} (by default {@code { } [ ] : , + ( )}). */
    SYMBOL,
    /** Line comment beginning with {@code #} and running to end of line. */
    COMMENT,
    /** Unrecognized character preserved so editors and diagnostics can point at it. */
    INVALID,
    /** End-of-line marker. */
    NEWLINE,
    /** Synthetic marker emitted when a block increases indentation. */
    INDENT,
    /** Synthetic marker emitted when one or more blocks close. */
    DEDENT,
    /** Synthetic marker appended once at the end of the token stream. */
    EOF
}
