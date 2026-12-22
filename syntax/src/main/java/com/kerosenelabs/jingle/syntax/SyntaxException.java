package com.kerosenelabs.jingle.syntax;

import java.util.Objects;

/**
 * Exception raised when Jingle source code fails lexical scanning, indentation layout, or syntax parsing.
 */
public final class SyntaxException extends IllegalArgumentException {
    private final SyntaxDiagnostic diagnostic;
    private final Token token;

    /**
     * Constructs a syntax exception anchored at {@code token}.
     *
     * @param token   offending token
     * @param code    stable diagnostic code (for example, {@code "JGL001"})
     * @param message human-readable explanation
     */
    public SyntaxException(Token token, String code, String message) {
        super(Objects.requireNonNull(message, "message must not be null"));
        this.token = Objects.requireNonNull(token, "token must not be null");
        this.diagnostic = SyntaxDiagnostic.at(token, code, message);
    }

    /**
     * Returns the structured one-based diagnostic describing this failure.
     *
     * @return diagnostic record
     */
    public SyntaxDiagnostic diagnostic() {
        return diagnostic;
    }

    /**
     * Returns the offending token at which the failure was detected.
     *
     * @return offending token
     */
    public Token token() {
        return token;
    }
}
