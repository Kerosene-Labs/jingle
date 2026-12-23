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

    /**
     * Parameter signature and argument-slot positions surviving an unfinished function call.
     *
     * @param signature target function signature
     * @param positions argument slot start/close positions parsed so far
     */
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

    /**
     * Creates an {@code unknown name} diagnostic ({@code JGL108}). {@code importLine} is {@code null}
     * when no valid import can be offered; {@code blocking} identifies a conflicting local name in this file.
     *
     * @param token      unresolved identifier token
     * @param visible    names visible at {@code token}
     * @param importLine suggested import statement, or {@code null}
     * @param blocking   conflicting local declaration token, or {@code null}
     * @return constructed {@link SourceError}
     */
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

    /**
     * Shared builder for unresolved name and response-type diagnostics, appending either an import
     * suggestion or a local-name collision explanation.
     *
     * @param token      unresolved token
     * @param code       diagnostic code ({@code JGL108} or {@code JGL203})
     * @param message    base error message
     * @param kind       noun describing the target ({@code "helper"} or {@code "type"})
     * @param visible    visible candidate names
     * @param importLine suggested import statement, or {@code null}
     * @param blocking   conflicting declaration token in this file, or {@code null}
     * @return constructed {@link SourceError}
     */
    private static SourceError missing(Lexer.Token token, String code, String message, String kind, Set<String> visible,
                                       String importLine, Lexer.Token blocking) {
        if (importLine != null) message += " Add '" + importLine + "'.";
        else if (blocking != null) message += " This file already uses that name for '" + blocking.location()
                + "', so the " + kind + " can't be imported. Rename one of them.";
        return new SourceError(token, code, message, List.copyOf(visible), null, importLine);
    }

    /**
     * Creates a {@code JGL205} error when a symbol is importable but the import statement is invalid as written.
     *
     * @param token      offending import name or path token
     * @param message    diagnostic message
     * @param importLine suggested replacement import statement
     * @return constructed {@link SourceError}
     */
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

    /**
     * Constructs a primary {@link SourceError} from a source token and optional metadata.
     *
     * @param token      offending source token
     * @param code       diagnostic code
     * @param message    error message
     * @param candidates visible candidate names for completion/repair
     * @param field      response field mismatch metadata, or {@code null}
     * @param importLine suggested import line, or {@code null}
     */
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

    /**
     * Wraps a primary error together with sibling failures, optional incomplete-call metadata, and
     * an optional linked {@link SemanticModel} for editor navigation.
     *
     * @param primary     first diagnostic error
     * @param failures    all collected failures
     * @param call        incomplete-call metadata, or {@code null}
     * @param linkedModel linked semantic model when all names resolved, or {@code null}
     */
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

    /**
     * Throws a {@link SourceError} when {@code failures} is non-empty, attaching a linked
     * {@link SemanticModel} if every failure is only a response mismatch or unused import so editor
     * navigation remains usable. No executable {@link Program} escapes a failed check.
     *
     * @param failures collected failures
     * @param scopes   linked scopes
     * @param shapes   project-wide declared shapes
     * @throws SourceError if {@code failures} is non-empty
     */
    static void reject(List<SourceError> failures, List<Ast.Scope> scopes, Collection<Ast.Shape> shapes) {
        if (failures.isEmpty()) return;
        boolean fullyLinked = failures.stream().allMatch(SourceError::keepsLinks);
        if (failures.size() == 1 && !fullyLinked) throw failures.getFirst();
        var first = failures.getFirst();
        throw new SourceError(first, failures, first.call, fullyLinked ? SemanticModel.linked(scopes, shapes) : null);
    }

    /**
     * Returns {@code true} if this failure does not invalidate symbol links (response field mismatches
     * and unused imports).
     *
     * @return {@code true} when navigation links remain intact
     */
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

    /**
     * Returns independent endpoint, response, and unused-import failures, or a single blocking parse
     * or declaration error.
     *
     * @return non-empty immutable list of failures
     */
    public List<SourceError> failures() {
        return failures.isEmpty() ? List.of(this) : failures;
    }

    /**
     * Returns bindings for editor navigation when every endpoint resolved, even if response shapes
     * or unused imports failed.
     *
     * @return linked semantic model, or {@code null}
     */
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

    /**
     * Returns field mismatch details for a typed response error ({@code JGL204}). Missing fields
     * lack an actual type; unexpected fields lack an expected type.
     *
     * @return field mismatch metadata, or {@code null}
     */
    public FieldMismatch field() { return field; }

    /**
     * Returns visible names at an unresolved reference, or names its file can import instead.
     * Never includes sibling scopes.
     *
     * @return immutable candidate name list
     */
    public List<String> candidates() { return candidates; }

    /**
     * Returns the complete import line that makes this name available, or {@code null} when none exists.
     *
     * @return suggested import statement, or {@code null}
     */
    public String importLine() { return importLine; }

    /**
     * Returns the primary diagnostic record for this error.
     *
     * @return one-based source diagnostic
     */
    public Diagnostic diagnostic() {
        return diagnostic;
    }

    /**
     * Returns the source key supplied to {@link Program#parseFiles}, or {@code null} for anonymous source.
     *
     * @return source key, or {@code null}
     */
    public String file() {
        return file;
    }
}
