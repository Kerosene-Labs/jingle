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

/** Resolve names by source identity, including shadowing, private helpers and response fields. */
public final class SemanticTools {
    public record Selection(Symbol declaration, Span site) {}
    public record Completion(String name, Kind kind, String detail) {}
    public record SignatureHelp(Signature function, int activeParameter) {
        public List<String> labels() {
            return function.parameters().stream().map(p -> p.name() + " as " + p.type()).toList();
        }

        public String label() {
            return "function " + function.name() + "(" + String.join(", ", labels()) + ") returns " + function.resultType();
        }
    }

    private final StaticAnalysis analysis;
    private final Map<String, List<Selection>> occurrences = new HashMap<>();
    private final Map<Span, List<Symbol>> members = new HashMap<>();

    public SemanticTools(StaticAnalysis analysis) {
        this.analysis = analysis;
        for (var symbol : analysis.model().symbols()) {
            index(symbol, symbol.at());
            if (symbol.owner() != null) members.computeIfAbsent(symbol.owner(), ignored -> new ArrayList<>()).add(symbol);
        }
        for (var ref : analysis.model().references()) index(analysis.declaration(ref.target()), ref.at());
    }

    SemanticModel model() { return analysis.model(); }

    private void index(Symbol symbol, Span site) {
        occurrences.computeIfAbsent(site.file(), ignored -> new ArrayList<>()).add(new Selection(symbol, site));
    }

    public Optional<Selection> at(String file, Position position) {
        // A path placeholder lies inside the larger endpoint template.
        Selection result = null;
        for (var occurrence : occurrences.getOrDefault(file, List.of())) {
            if (occurrence.site().contains(file, position)
                    && (result == null || occurrence.declaration().kind() != Kind.ENDPOINT)) result = occurrence;
        }
        return Optional.ofNullable(result);
    }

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

    private Signature function(Symbol symbol) {
        var parameters = members.getOrDefault(symbol.at(), List.of()).stream()
                .filter(p -> p.kind() == Kind.PARAMETER).map(p -> new Parameter(p.name(), p.type())).toList();
        return new Signature(symbol.name(), symbol.type(), parameters);
    }

    /** Source order makes the last enclosing argument list the innermost call. */
    public Optional<SignatureHelp> signatureAt(String file, Position point) {
        CallSite current = null;
        for (var site : analysis.model().calls()) {
            if (inside(site.positions(), file, point)) current = site;
        }
        if (current == null) return Optional.empty();
        var function = function(analysis.declaration(current.call().target()));
        return Optional.of(help(function, current.positions(), point));
    }

    public static Optional<SignatureHelp> signatureAt(List<SourceError> errors, String file, Position point) {
        for (var error : errors) {
            var call = error.call();
            if (call != null && inside(call.positions(), file, point)) {
                return Optional.of(help(call.signature(), call.positions(), point));
            }
        }
        return Optional.empty();
    }

    private static boolean inside(ArgumentList list, String file, Position point) {
        return file.equals(list.file()) && list.starts().getFirst().compareTo(point) <= 0 && point.compareTo(list.close()) <= 0;
    }

    private static SignatureHelp help(Signature signature, ArgumentList list, Position point) {
        int active = 0;
        while (active + 1 < list.starts().size() && list.starts().get(active + 1).compareTo(point) <= 0) active++;
        return new SignatureHelp(signature, Math.min(active, signature.parameters().size() - 1));
    }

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

    private static String formatAccess(String access) {
        if (access == null || access.equals("public")) return "Public access";
        if (access.equals("authenticated")) return "Authenticated access";
        if (access.startsWith("role:")) return "Role '" + access.substring("role:".length()) + "' access";
        return access;
    }

    /** Locals in scope and the top-level names that the file declares or imports. */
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

    public List<Span> references(Symbol symbol, boolean includeDeclaration) {
        var result = new ArrayList<Span>();
        if (includeDeclaration) result.add(symbol.at());
        for (var ref : analysis.references(symbol)) result.add(ref.at());
        return List.copyOf(result);
    }
}
