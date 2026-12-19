package com.kerosenelabs.jingle;

import java.util.List;
import java.util.Set;

/** A source failure at a one-based line and column, before any request is handled. */
public final class SourceError extends IllegalArgumentException {
    public record Diagnostic(String code, int line, int column, int length, String message) {}

    public enum Mismatch { MISSING, UNEXPECTED, WRONG_TYPE }
    public record FieldMismatch(String endpoint, String type, String name, Mismatch reason, String expected, String actual,
                                SemanticModel.Span declaration) {}

    /** Parameter information from the current parse survives an unfinished call. */
    public record IncompleteCall(SemanticModel.Signature signature, SemanticModel.ArgumentList positions) {}

    private final Diagnostic diagnostic;
    private final IncompleteCall call;
    private final FieldMismatch field;
    private final String file;
    private final String token;
    private final List<String> candidates;
    private final List<SourceError> failures;
    private final SemanticModel linkedModel;

    static SourceError unknown(Lexer.Token token, Set<String> visible) {
        return new SourceError(token, "JGL108", "Unknown name '" + token.text() + "'.", List.copyOf(visible));
    }

    public static SourceError layout(String file, String message) {
        return new SourceError(new Lexer.Token(Lexer.Kind.INVALID, "", 0, 0, file), "JGL202", message);
    }

    SourceError(Lexer.Token token, String code, String message) {
        this(token, code, message, List.of());
    }

    SourceError(Lexer.Token token, String code, String message, List<String> candidates) {
        this(token, code, message, candidates, null);
    }

    SourceError(Lexer.Token token, String message, FieldMismatch field) {
        this(token, "JGL204", message, List.of(), field);
    }

    private SourceError(Lexer.Token token, String code, String message, List<String> candidates, FieldMismatch field) {
        super(message);
        this.field = field;
        this.call = null;
        this.failures = List.of();
        this.linkedModel = null;
        this.token = token.text();
        this.candidates = List.copyOf(candidates);
        file = token.file();
        diagnostic = new Diagnostic(code, token.line() + 1, token.column() + 1, token.text().length(), message);
    }

    private SourceError(SourceError primary, List<SourceError> failures, IncompleteCall call, SemanticModel linkedModel) {
        super(primary.getMessage());
        this.failures = List.copyOf(failures);
        this.linkedModel = linkedModel;
        this.call = call;
        diagnostic = primary.diagnostic;
        field = primary.field;
        file = primary.file;
        token = primary.token;
        candidates = primary.candidates;
    }

    static void reject(List<SourceError> failures) {
        reject(failures, null);
    }

    static void reject(List<SourceError> failures, SemanticModel linkedModel) {
        if (failures.size() == 1 && linkedModel == null) throw failures.getFirst();
        if (!failures.isEmpty()) {
            var first = failures.getFirst();
            throw new SourceError(first, failures, first.call, linkedModel);
        }
    }

    SourceError inCall(Ast.Definition function, List<Lexer.Token> separators, Lexer.Token end) {
        if (call != null) return this;
        return new SourceError(this, List.of(), new IncompleteCall(SemanticModel.Signature.of(function),
                SemanticModel.ArgumentList.of(separators, end)), null);
    }

    /** Independent endpoint and response failures, or one blocking parse or declaration error. */
    public List<SourceError> failures() {
        return failures.isEmpty() ? List.of(this) : failures;
    }

    /** Current bindings for navigation only when every endpoint resolved and only response shapes failed. */
    public SemanticModel linkedModel() { return linkedModel; }

    public String token() { return token; }

    public IncompleteCall call() { return call; }

    /** Present for a typed response mismatch. Missing fields lack an actual type, extra fields an expected type. */
    public FieldMismatch field() { return field; }

    /** Visible names at an unresolved reference. Never include sibling scopes. */
    public List<String> candidates() { return candidates; }

    public Diagnostic diagnostic() {
        return diagnostic;
    }

    /** Source key supplied to parseFiles, or null for anonymous source. */
    public String file() {
        return file;
    }
}
