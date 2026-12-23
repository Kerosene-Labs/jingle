package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.SemanticModel;
import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.SourceError;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Position-based semantic lookup and formatting utilities over a {@link StaticAnalysis}.
 *
 * <p>Resolves names by source declaration identity so shadowing, private helpers, and response
 * fields are handled accurately for hover, definition, references, completion, and signature help.
 */
public final class SemanticTools {
    /**
     * Selected declaration and the exact occurrence span under a cursor position.
     *
     * @param declaration resolved symbol declaration
     * @param site        occurrence span containing the cursor
     */
    public record Selection(Symbol declaration, Span site) {}

    /**
     * Completion item returned for editor autocomplete.
     *
     * @param name   identifier to insert
     * @param kind   semantic symbol kind
     * @param detail signature or type detail string
     */
    public record Completion(String name, Kind kind, String detail) {}

    /**
     * Active call signature and zero-based parameter index for signature help.
     *
     * @param function        resolved function signature
     * @param activeParameter zero-based index of the active parameter
     */
    public record SignatureHelp(Signature function, int activeParameter) {
        /**
         * Formats each parameter as {@code name as Type}.
         *
         * @return formatted parameter labels in declaration order
         */
        public List<String> labels() {
            return function.parameters().stream().map(p -> p.name() + " as " + p.type()).toList();
        }

        /**
         * Formats the full function signature header.
         *
         * @return display label for the function signature
         */
        public String label() {
            return "function " + function.name() + "(" + String.join(", ", labels()) + ") returns " + function.resultType();
        }
    }

    private final StaticAnalysis analysis;
    private final Map<String, List<Selection>> occurrences = new HashMap<>();
    private final Map<Span, List<Symbol>> members = new HashMap<>();

    /**
     * Indexes declarations, members, and references from {@code analysis} for position-based queries.
     *
     * @param analysis checked static analysis snapshot
     */
    public SemanticTools(StaticAnalysis analysis) {
        this.analysis = analysis;
        for (var symbol : analysis.model().symbols()) {
            index(symbol, symbol.at());
            if (symbol.owner() != null) members.computeIfAbsent(symbol.owner(), ignored -> new ArrayList<>()).add(symbol);
        }
        for (var ref : analysis.model().references()) index(analysis.declaration(ref.target()), ref.at());
    }

    /**
     * Returns the underlying semantic model.
     *
     * @return semantic model from the backed analysis
     */
    SemanticModel model() { return analysis.model(); }

    /**
     * Records one occurrence span for {@code symbol} in the per-file occurrence index.
     *
     * @param symbol resolved declaration
     * @param site   source span of the declaration or reference
     */
    private void index(Symbol symbol, Span site) {
        occurrences.computeIfAbsent(site.file(), ignored -> new ArrayList<>()).add(new Selection(symbol, site));
    }

    /**
     * Finds the innermost symbol occurrence at {@code position} in {@code file}.
     *
     * @param file     project-relative file path
     * @param position zero-based cursor position
     * @return matching selection if present
     */
    public Optional<Selection> at(String file, Position position) {
        // A path placeholder lies inside the larger endpoint template.
        Selection result = null;
        for (var occurrence : occurrences.getOrDefault(file, List.of())) {
            if (occurrence.site().contains(file, position)
                    && (result == null || occurrence.declaration().kind() != Kind.ENDPOINT)) result = occurrence;
        }
        return Optional.ofNullable(result);
    }

    /**
     * Formats a concise Jingle-syntax declaration signature for {@code symbol}.
     *
     * @param symbol declared symbol
     * @return formatted signature text
     */
    public String signature(Symbol symbol) {
        String name = symbol.name();
        return switch (symbol.kind()) {
            case FUNCTION -> new SignatureHelp(function(symbol), 0).label();
            case RESOURCE -> "resource " + name;
            case TYPE -> "type " + name;
            case FIELD -> "has " + name + " as " + symbol.type();
            case ENDPOINT -> name + " returns " + symbol.type();
            case PARAMETER -> "accepts " + name + " as " + symbol.type();
            case INPUT -> "accepts " + name + " as " + symbol.type() + " from "
                    + (symbol.effects().contains(Effect.READ_PATH) ? "path" : symbol.effects().contains(Effect.READ_BODY) ? "body" : "query");
            case PAYLOAD -> "on " + analysis.model().payloadVariantOf(symbol.at()) + " " + name + " (" + symbol.type() + ")";
            case ITERATOR -> "for each " + name + " (" + symbol.type() + ")";
            case LOCAL, CONSTANT -> "let " + name + " as " + symbol.type();
        };
    }

    /**
     * Builds the structured {@link Signature} descriptor for a function symbol from its parameter members.
     *
     * @param symbol function symbol declaration
     * @return signature containing the function name, return type, and ordered parameters
     */
    private Signature function(Symbol symbol) {
        var parameters = members.getOrDefault(symbol.at(), List.of()).stream()
                .filter(p -> p.kind() == Kind.PARAMETER).map(p -> new Parameter(p.name(), p.type())).toList();
        return new Signature(symbol.name(), symbol.type(), parameters);
    }

    /**
     * Resolves signature help for the innermost call whose argument list encloses {@code point}.
     *
     * <p>Calls are stored in source order, so the last enclosing argument list corresponds to the
     * innermost call expression.
     *
     * @param file  project-relative file path
     * @param point zero-based cursor position
     * @return signature help for the active call, or empty if {@code point} is outside all calls
     */
    public Optional<SignatureHelp> signatureAt(String file, Position point) {
        CallSite current = null;
        for (var site : analysis.model().calls()) {
            if (inside(site.positions(), file, point)) current = site;
        }
        if (current == null) return Optional.empty();
        var function = function(analysis.declaration(current.call().target()));
        return Optional.of(help(function, current.positions(), point));
    }

    /**
     * Resolves signature help from diagnostic call metadata when full semantic analysis failed.
     *
     * @param errors source errors from a failed check
     * @param file   project-relative file path
     * @param point  zero-based cursor position
     * @return signature help if {@code point} is inside a recorded call's argument list
     */
    public static Optional<SignatureHelp> signatureAt(List<SourceError> errors, String file, Position point) {
        for (var error : errors) {
            var call = error.call();
            if (call != null && inside(call.positions(), file, point)) {
                return Optional.of(help(call.signature(), call.positions(), point));
            }
        }
        return Optional.empty();
    }

    /**
     * Tests whether {@code point} in {@code file} falls within the inclusive range of {@code list}.
     *
     * @param list  argument list delimiter positions
     * @param file  project-relative file path
     * @param point zero-based cursor position
     * @return {@code true} if {@code point} lies between the opening and closing delimiters of {@code list}
     */
    private static boolean inside(ArgumentList list, String file, Position point) {
        return file.equals(list.file()) && list.starts().getFirst().compareTo(point) <= 0 && point.compareTo(list.close()) <= 0;
    }

    /**
     * Computes the active zero-based parameter index for {@code point} inside {@code list}.
     *
     * @param signature target function signature
     * @param list      argument list positions
     * @param point     zero-based cursor position
     * @return signature help clamped to the last parameter index (or {@code -1} for zero-arg functions)
     */
    private static SignatureHelp help(Signature signature, ArgumentList list, Position point) {
        int active = 0;
        while (active + 1 < list.starts().size() && list.starts().get(active + 1).compareTo(point) <= 0) active++;
        return new SignatureHelp(signature, Math.min(active, signature.parameters().size() - 1));
    }

    /**
     * Formats multi-line hover documentation for {@code symbol}, including effects, purity,
     * captured constants, and endpoint access details.
     *
     * @param symbol declared symbol
     * @return plain-text hover description
     */
    public String hover(Symbol symbol) {
        String text = signature(symbol);
        if (symbol.kind() == Kind.FUNCTION) {
            var summary = analysis.summary(symbol);
            if (summary.effects().contains(Effect.JAVA)) text += "\nCalls Java";
            if (summary.execution() == StaticAnalysis.Execution.ARGUMENTS_ONLY) text += "\nPure, arguments only";
            if (summary.execution() == StaticAnalysis.Execution.REQUIRES_CONSTANTS) {
                text += "\nUses shared values " + summary.captures().stream()
                        .map(Symbol::name).collect(Collectors.joining(", "));
            }
        }
        if (symbol.kind() == Kind.FIELD) {
            var endpoints = analysis.responsesFor(symbol).stream()
                    .map(value -> analysis.declaration(value.field().from()).name()).distinct().toList();
            if (!endpoints.isEmpty()) text += "\nReturned by " + String.join(", ", endpoints);
        }
        if (symbol.kind() == Kind.ENDPOINT) {
            text += "\n" + formatAccess(analysis.model().accessOf(symbol.at())) + ", " + symbol.effects();
        }
        return text;
    }

    /**
     * Formats an endpoint access policy string into a human-readable hover label.
     *
     * @param access access specification ({@code null}, {@code "authenticated"}, {@code "public"},
     *               or {@code "role:<name>"})
     * @return formatted access description
     */
    private static String formatAccess(String access) {
        if (access == null || access.equals("authenticated")) return "Authenticated access";
        if (access.equals("public")) return "Public access";
        if (access.startsWith("role:")) return "Role '" + access.substring("role:".length()) + "' access";
        return access;
    }

    /**
     * Returns completion items visible at {@code position} in {@code file}, combining in-scope locals
     * with top-level declarations declared or imported by {@code file}.
     *
     * <p>When a local binding shadows a top-level name, the local entry wins in the returned list.
     *
     * @param file          project-relative file path
     * @param position      zero-based cursor position
     * @param responseTypes when {@code true}, return only visible {@link Kind#TYPE} declarations
     *                      suitable for an endpoint {@code returns} clause
     * @return immutable list of visible completion items
     */
    public List<Completion> complete(String file, Position position, boolean responseTypes) {
        var visible = new LinkedHashMap<String, Completion>();
        var imported = analysis.model().references().stream()
                .filter(ref -> ref.relation() == Relation.IMPORT && ref.at().file().equals(file))
                .map(Reference::target).collect(Collectors.toSet());
        for (var symbol : analysis.model().symbols()) {
            boolean topLevel = symbol.at().file().equals(file) || imported.contains(symbol.at());
            boolean include = responseTypes ? symbol.kind() == Kind.TYPE && topLevel : switch (symbol.kind()) {
                case FUNCTION, CONSTANT -> topLevel;
                case PARAMETER, INPUT, ITERATOR, PAYLOAD, LOCAL -> symbol.visibility().contains(file, position);
                default -> false;
            };
            if (!include) continue;
            var completion = new Completion(symbol.name(), symbol.kind(), signature(symbol));
            if (symbol.visibility() == null) visible.putIfAbsent(symbol.name(), completion);
            else visible.put(symbol.name(), completion);
        }
        return List.copyOf(visible.values());
    }

    /**
     * Collects all source spans referencing {@code symbol}.
     *
     * @param symbol             target declaration
     * @param includeDeclaration whether to include {@code symbol}'s declaration span
     * @return immutable list of matching source spans
     */
    public List<Span> references(Symbol symbol, boolean includeDeclaration) {
        var result = new ArrayList<Span>();
        if (includeDeclaration) result.add(symbol.at());
        for (var ref : analysis.references(symbol)) result.add(ref.at());
        return List.copyOf(result);
    }
}
