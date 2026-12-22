package com.kerosenelabs.jingle.syntax;

import java.util.Objects;

/**
 * Immutable source range using zero-based UTF-16 line and column coordinates.
 * The end coordinate is exclusive.
 *
 * @param file        optional logical file path
 * @param startLine   zero-based inclusive start line
 * @param startColumn zero-based inclusive start column
 * @param endLine     zero-based end line
 * @param endColumn   zero-based exclusive end column
 */
public record SourceSpan(String file, int startLine, int startColumn, int endLine, int endColumn) {
    /**
     * Creates a span covering exactly one {@link Token}.
     *
     * @param token source token
     * @return span matching the token's bounds
     */
    public static SourceSpan of(Token token) {
        Objects.requireNonNull(token, "token must not be null");
        return new SourceSpan(token.file(), token.line(), token.column(), token.line(), token.endColumn());
    }

    /**
     * Creates a span starting at {@code start} and ending at the end of {@code end}.
     *
     * @param start starting token (inclusive)
     * @param end   ending token (inclusive)
     * @return combined span
     */
    public static SourceSpan between(Token start, Token end) {
        Objects.requireNonNull(start, "start must not be null");
        Objects.requireNonNull(end, "end must not be null");
        return new SourceSpan(start.file(), start.line(), start.column(), end.line(), end.endColumn());
    }
}
