package com.kerosenelabs.jingle.syntax;

/**
 * Structured, one-based diagnostic produced by the lexer, layout pass, or syntax parser.
 *
 * @param code    stable diagnostic code (for example, {@code "JGL001"}, {@code "JGL003"}, {@code "JGL104"})
 * @param file    optional logical source file name
 * @param line    one-based line number
 * @param column  one-based column number
 * @param length  character width of the offending token (zero for synthetic markers)
 * @param message concise, actionable explanation
 */
public record SyntaxDiagnostic(String code, String file, int line, int column, int length, String message) {
    /**
     * Builds a diagnostic anchored at the given {@link Token}.
     *
     * @param token   offending token
     * @param code    stable diagnostic code
     * @param message actionable explanation
     * @return one-based diagnostic
     */
    public static SyntaxDiagnostic at(Token token, String code, String message) {
        return new SyntaxDiagnostic(code, token.file(), token.line() + 1, token.column() + 1,
                token.text().length(), message);
    }

    /**
     * Formats this diagnostic as {@code "[CODE] file:line:column message"}.
     *
     * @return single-line formatted diagnostic
     */
    public String format() {
        String loc = (file == null ? "" : file + ":") + line + ":" + column;
        return "[" + code + "] " + loc + " " + message;
    }
}
