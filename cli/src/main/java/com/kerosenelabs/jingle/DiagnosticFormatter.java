package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.analysis.StaticAnalysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * Formats and sanitizes Jingle {@link SourceError} diagnostics for terminal output.
 *
 * <p>Replaces ANSI/control characters (other than tabs) so untrusted source text or filenames
 * cannot inject terminal escape sequences.</p>
 */
final class DiagnosticFormatter {
    /** Prevents instantiation of this static utility class. */
    private DiagnosticFormatter() {}

    /**
     * Prints a formatted diagnostic (including the offending source line when readable) to {@code stderr}.
     *
     * @param failure diagnostic error to render
     * @param console terminal styling helper
     */
    static void print(SourceError failure, Console console) {
        String sourceLine = null;
        if (failure.file() != null) {
            try {
                Path path = Path.of(failure.file());
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    int target = failure.diagnostic().line() - 1;
                    try (var lines = Files.lines(path)) {
                        sourceLine = lines.skip(Math.max(0, target)).findFirst().orElse(null);
                    }
                }
            } catch (IOException | InvalidPathException ignored) {
                // Fall back to header-only diagnostic if the file cannot be read.
            }
        }
        System.err.print(format(failure, sourceLine, console));
    }

    /**
     * Replaces control characters (except {@code '\t'}) with {@code '?'} to prevent terminal escape injection.
     *
     * @param raw possibly untrusted terminal text
     * @return sanitized string, or {@code null} if {@code raw} is {@code null}
     */
    static String sanitize(String raw) {
        if (raw == null) return null;
        var out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\t' || (ch >= ' ' && ch != 127 && !(ch >= 0x80 && ch <= 0x9F))) {
                out.append(ch);
            } else {
                out.append('?');
            }
        }
        return out.toString();
    }

    /**
     * Renders a Rust-style diagnostic block with location, error code, caret underline, and optional import hint.
     *
     * @param failure    diagnostic error to render
     * @param sourceLine optional offending line text (may be {@code null})
     * @param console    terminal styling helper
     * @return formatted multi-line diagnostic text
     */
    static String format(SourceError failure, String sourceLine, Console console) {
        var problem = failure.diagnostic();
        var sb = new StringBuilder();
        String location = "%s:%d:%d".formatted(sanitize(String.valueOf(failure.file())),
                problem.line(), problem.column());
        String code = "[" + problem.code() + "]";
        sb.append(console.cyan(location)).append(' ')
                .append(console.bold(console.red(code))).append(' ')
                .append(sanitize(StaticAnalysis.message(failure))).append('\n');
        if (sourceLine != null) {
            String safeLine = sanitize(sourceLine);
            String lineNo = String.valueOf(problem.line());
            String pad = " ".repeat(lineNo.length());
            int col = Math.max(0, problem.column() - 1);
            int width = Math.max(1, problem.length());
            String carets = " ".repeat(col) + "^".repeat(width);
            sb.append(console.dim(pad + " |")).append('\n');
            sb.append(console.cyan(lineNo)).append(console.dim(" | ")).append(safeLine).append('\n');
            sb.append(console.dim(pad + " | ")).append(console.bold(console.red(carets))).append('\n');
            if (failure.importLine() != null) {
                sb.append(console.dim(pad + " = ")).append(console.gold("hint: "))
                        .append("add ").append(console.cyan(sanitize(failure.importLine()))).append('\n');
            }
        }
        return sb.toString();
    }
}
