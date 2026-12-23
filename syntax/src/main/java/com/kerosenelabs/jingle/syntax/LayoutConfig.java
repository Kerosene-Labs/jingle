package com.kerosenelabs.jingle.syntax;

import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Language-agnostic configuration for {@link IndentationLayout}.
 *
 * @param width                       positive number of spaces per indentation level
 * @param blockOpeners                leading token texts that require an indented body on the next line
 * @param extraBlockOpener            optional predicate receiving {@code (first, second)} tokens on a line
 *                                    for multi-word block headers
 * @param deprecatedTerminator        optional legacy closing keyword (for example, {@code "end"}) to reject
 *                                    with a helpful message, or {@code null} to disable
 * @param deprecatedTerminatorMessage message emitted when {@code deprecatedTerminator} is encountered
 * @param syntaxErrorCode             diagnostic code used for deprecated terminators (default {@code "SYN001"})
 * @param indentErrorCode             diagnostic code used for indentation violations (default {@code "SYN003"})
 */
public record LayoutConfig(
        int width,
        Set<String> blockOpeners,
        BiPredicate<Token, Token> extraBlockOpener,
        String deprecatedTerminator,
        String deprecatedTerminatorMessage,
        String syntaxErrorCode,
        String indentErrorCode
) {
    /**
     * Canonical constructor validating width and non-null collections and diagnostic codes.
     *
     * <p>Copies {@code blockOpeners} defensively and substitutes a no-op predicate when
     * {@code extraBlockOpener} is {@code null}.</p>
     *
     * @throws IllegalArgumentException if {@code width} is not positive
     * @throws NullPointerException     if {@code blockOpeners}, {@code syntaxErrorCode}, or
     *                                  {@code indentErrorCode} is {@code null}
     */
    public LayoutConfig {
        if (width <= 0) throw new IllegalArgumentException("width must be positive");
        blockOpeners = Set.copyOf(Objects.requireNonNull(blockOpeners, "blockOpeners must not be null"));
        extraBlockOpener = extraBlockOpener == null ? (a, b) -> false : extraBlockOpener;
        Objects.requireNonNull(syntaxErrorCode, "syntaxErrorCode must not be null");
        Objects.requireNonNull(indentErrorCode, "indentErrorCode must not be null");
    }

    /**
     * Builds a simple {@code LayoutConfig} using neutral diagnostic codes ({@code SYN001} / {@code SYN003}).
     *
     * @param width        positive spaces per indentation level
     * @param blockOpeners keywords requiring an indented body
     * @return configured {@code LayoutConfig}
     */
    public static LayoutConfig simple(int width, Set<String> blockOpeners) {
        return new LayoutConfig(width, blockOpeners, (a, b) -> false, null, null, "SYN001", "SYN003");
    }
}
