package com.kerosenelabs.jingle;

/** A source failure at a one-based line and column, before any request is handled. */
public final class SourceError extends IllegalArgumentException {
    public record Diagnostic(String code, int line, int column, int length, String message) {}

    private final Diagnostic diagnostic;
    private final String file;

    SourceError(Lexer.Token token, String code, String message) {
        super(message);
        file = token.file();
        diagnostic = new Diagnostic(code, token.line() + 1, token.column() + 1, token.text().length(), message);
    }

    public Diagnostic diagnostic() {
        return diagnostic;
    }

    /** Source key supplied to parseFiles, or null for anonymous source. */
    public String file() {
        return file;
    }
}
