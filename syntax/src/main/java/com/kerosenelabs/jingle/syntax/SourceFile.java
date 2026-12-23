package com.kerosenelabs.jingle.syntax;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Immutable representation of a single Jingle source document.
 *
 * <p>Holds the optional logical file name (used in diagnostics and spans) together with the raw
 * UTF-16 source text. Line splitting supports LF, CRLF, and CR endings consistently across the
 * lexer, layout pass, and parser.</p>
 *
 * @param name    optional logical path or display name (for example, {@code "resources/deals/deal.jgl"}), or {@code null}
 * @param content non-null source text of the document
 */
public record SourceFile(String name, String content) {
    /**
     * Canonical constructor enforcing non-null source text.
     *
     * @throws NullPointerException if {@code content} is {@code null}
     */
    public SourceFile {
        Objects.requireNonNull(content, "content must not be null");
    }

    /**
     * Wraps an unnamed in-memory source snippet.
     *
     * @param content source text
     * @return a {@code SourceFile} with a {@code null} name
     */
    public static SourceFile anonymous(String content) {
        return new SourceFile(null, content);
    }

    /**
     * Returns all logical lines in this source file without line terminators.
     *
     * @return immutable list of lines (always contains at least one element)
     */
    public List<String> lines() {
        return Arrays.asList(content.split("\r\n|\r|\n", -1));
    }

    /**
     * Returns the raw text of the given zero-based line, or an empty string if out of bounds.
     *
     * @param zeroBasedLine zero-based line index
     * @return line text without its trailing newline
     */
    public String lineText(int zeroBasedLine) {
        String[] split = content.split("\r\n|\r|\n", -1);
        if (zeroBasedLine < 0 || zeroBasedLine >= split.length) return "";
        return split[zeroBasedLine];
    }

    /**
     * Formats a one-based human-readable location string for this file.
     *
     * @param zeroBasedLine   zero-based line index
     * @param zeroBasedColumn zero-based UTF-16 column index
     * @return location formatted as {@code "file:line:col"} or {@code "line:col"}
     */
    public String formatLocation(int zeroBasedLine, int zeroBasedColumn) {
        return (name == null ? "" : name + ":") + (zeroBasedLine + 1) + ":" + (zeroBasedColumn + 1);
    }
}
