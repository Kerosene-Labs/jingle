package com.kerosenelabs.jingle;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** A source failure at a one-based line and column, before any request is handled. */
public final class SourceError extends IllegalArgumentException {
    /**
     * Single source diagnostic at a one-based line and column.
     *
     * @param code    Jingle diagnostic code (for example, {@code "JGL108"})
     * @param line    one-based line number
     * @param column  one-based column number
     * @param length  token length in UTF-16 code units
     * @param message human-readable error message
     */
    public record Diagnostic(String code, int line, int column, int length, String message) {}

    /** Kind of mismatch between a typed success return and its declared response shape. */
    public enum Mismatch { MISSING, UNEXPECTED, WRONG_TYPE }

    /**
     * Structured details of a response field mismatch against a declared {@code type}.
     *
     * @param endpoint    endpoint name ({@code METHOD /path})
     * @param type        declared response shape name
     * @param name        field name
     * @param reason      mismatch classification
     * @param expected    expected Jingle type spelling, or {@code null} for unexpected fields
     * @param actual      actual Jingle type spelling, or {@code null} for missing fields
     * @param declaration source span of the shape or field declaration
     */
    public record FieldMismatch(String endpoint, String type, String name, Mismatch reason, String expected, String actual,
                                SemanticModel.Span declaration) {}

    /** Parameter information from the current parse survives an unfinished call. */
    public record IncompleteCall(SemanticModel.Signature signature, SemanticModel.ArgumentList positions) {}

    static final String UNUSED_IMPORT = "JGL206";

    private final Diagnostic diagnostic;
    private final IncompleteCall call;
    private final FieldMismatch field;
    private final String file;
    private final String token;
    private final List<String> candidates;
    private final String importLine;
    private final List<SourceError> failures;
    private final SemanticModel linkedModel;

    /**
     * Creates an {@code unknown name} diagnostic ({@code JGL108}) without an import suggestion.
     *
     * @param token   unresolved identifier token
     * @param visible names visible at {@code token}
     * @return constructed {@link SourceError}
     */
    static SourceError unknown(Lexer.Token token, Set<String> visible) {
        return unknown(token, visible, null, null);
    }

    /** The import line is null when there is none to offer. Blocking is what already has the name in this file. */
    static SourceError unknown(Lexer.Token token, Set<String> visible, String importLine, Lexer.Token blocking) {
        return missing(token, "JGL108", "Unknown name '" + token.text() + "'.", "helper", visible, importLine, blocking);
    }

    /**
     * Creates an {@code unknown response type} diagnostic ({@code JGL203}) with optional import suggestion or collision info.
     *
     * @param token      unresolved type name token
     * @param visible    type names visible at {@code token}
     * @param importLine suggested import statement, or {@code null}
     * @param blocking   conflicting local declaration token, or {@code null}
     * @return constructed {@link SourceError}
     */
    static SourceError unknownType(Lexer.Token token, Set<String> visible, String importLine, Lexer.Token blocking) {
        return missing(token, "JGL203", "Unknown response type '" + token.text() + "'.", "type", visible, importLine,
                blocking);
    }

    private static SourceError missing(Lexer.Token token, String code, String message, String kind, Set<String> visible,
                                       String importLine, Lexer.Token blocking) {
        if (importLine != null) message += " Add '" + importLine + "'.";
        else if (blocking != null) message += " This file already uses that name for '" + blocking.location()
                + "', so the " + kind + " can't be imported. Rename one of them.";
        return new SourceError(token, code, message, List.copyOf(visible), null, importLine);
    }

    /** The name can be imported, but not as written. */
    static SourceError wrongImport(Lexer.Token token, String message, String importLine) {
        return new SourceError(token, "JGL205", message, List.of(), null, importLine);
    }

    /**
     * Creates a project layout error ({@code JGL202}) associated with a file or directory path.
     *
     * @param file    offending file or directory key
     * @param message diagnostic message
     * @return constructed {@link SourceError}
     */
    public static SourceError layout(String file, String message) {
        return new SourceError(new Lexer.Token(Lexer.Kind.INVALID, "", 0, 0, file), "JGL202", message);
    }

    /**
     * Creates a source error at {@code token} with no candidate suggestions.
     *
     * @param token   offending source token
     * @param code    diagnostic code
     * @param message error message
     */
    SourceError(Lexer.Token token, String code, String message) {
        this(token, code, message, List.of());
    }

    /**
     * Creates a source error at {@code token} with completion/repair candidate names.
     *
     * @param token      offending source token
     * @param code       diagnostic code
     * @param message    error message
     * @param candidates visible candidate names
     */
    SourceError(Lexer.Token token, String code, String message, List<String> candidates) {
        this(token, code, message, candidates, null, null);
    }

    /**
     * Creates a response field mismatch error ({@code JGL204}) at {@code token}.
     *
     * @param token   offending source token
     * @param message error message
     * @param field   structured field mismatch metadata
     */
    SourceError(Lexer.Token token, String message, FieldMismatch field) {
        this(token, "JGL204", message, List.of(), field, null);
    }

    private SourceError(Lexer.Token token, String code, String message, List<String> candidates, FieldMismatch field,
                        String importLine) {
        super(message);
        this.importLine = importLine;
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
        importLine = primary.importLine;
        file = primary.file;
        token = primary.token;
        candidates = primary.candidates;
    }

    /** Keep navigation usable while changing a response or its imports. No executable Program escapes a failed check. */
    static void reject(List<SourceError> failures, List<Ast.Scope> scopes, Collection<Ast.Shape> shapes) {
        if (failures.isEmpty()) return;
        boolean fullyLinked = failures.stream().allMatch(SourceError::keepsLinks);
        if (failures.size() == 1 && !fullyLinked) throw failures.getFirst();
        var first = failures.getFirst();
        throw new SourceError(first, failures, first.call, fullyLinked ? SemanticModel.linked(scopes, shapes) : null);
    }

    /** Every name still resolves when only response fields or unused imports are wrong. */
    private boolean keepsLinks() {
        return field != null || diagnostic.code().equals(UNUSED_IMPORT);
    }

    /**
     * Attaches incomplete-call signature and argument-position metadata when an error occurs inside a call.
     *
     * @param function   target function definition being called
     * @param separators opening parenthesis and comma tokens seen so far
     * @param end        closing or failing token marking the end of parsed arguments
     * @return copy with call metadata, or {@code this} if already attached
     */
    SourceError inCall(Ast.Definition function, List<Lexer.Token> separators, Lexer.Token end) {
        if (call != null) return this;
        return new SourceError(this, List.of(), new IncompleteCall(SemanticModel.Signature.of(function),
                SemanticModel.ArgumentList.of(separators, end)), null);
    }

    /** Independent endpoint, response and unused import failures, or one blocking parse or declaration error. */
    public List<SourceError> failures() {
        return failures.isEmpty() ? List.of(this) : failures;
    }

    /** Current bindings for navigation only when every endpoint resolved. Response shapes and unused imports may fail. */
    public SemanticModel linkedModel() { return linkedModel; }

    /**
     * Returns the raw text of the offending token.
     *
     * @return token text
     */
    public String token() { return token; }

    /**
     * Returns incomplete-call metadata when the failure occurred while parsing a function call.
     *
     * @return incomplete call info, or {@code null}
     */
    public IncompleteCall call() { return call; }

    /** Present for a typed response mismatch. Missing fields lack an actual type, extra fields an expected type. */
    public FieldMismatch field() { return field; }

    /** Visible names at an unresolved reference, or names its file can import instead. Never include sibling scopes. */
    public List<String> candidates() { return candidates; }

    /** The complete import line that makes this name available, or null when there is none. */
    public String importLine() { return importLine; }

    /**
     * Returns the primary diagnostic record for this error.
     *
     * @return one-based source diagnostic
     */
    public Diagnostic diagnostic() {
        return diagnostic;
    }

    /** Source key supplied to parseFiles, or null for anonymous source. */
    public String file() {
        return file;
    }
}
