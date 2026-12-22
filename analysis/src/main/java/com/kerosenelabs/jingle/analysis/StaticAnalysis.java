package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.SemanticModel;
import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.project.Sources;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/** A checked snapshot shared by the language server and command line. No protocol or editor state. */
public final class StaticAnalysis {
    /**
     * Non-fatal static analysis warning at a specific source span.
     *
     * @param at      source span of the warning
     * @param code    warning diagnostic code
     * @param message human-readable warning message
     */
    public record Warning(Span at, String code, String message) {}

    /** Pure functions can still depend on shared values or other functions in the same program. */
    public enum Execution { ARGUMENTS_ONLY, REQUIRES_CONSTANTS, LOCAL_ONLY }

    /**
     * Transitive effect and capture summary for a declaration.
     *
     * @param effects  transitive side effects
     * @param captures shared constants transitively referenced by the declaration
     * @param execution execution purity classification
     */
    public record Summary(List<Effect> effects, List<Symbol> captures, Execution execution) {}

    private final SemanticModel model;
    private final Map<Span, Symbol> declarations = new HashMap<>();
    private final Map<Span, List<Reference>> initializers = new HashMap<>();
    private final Map<String, NavigableMap<Position, Reference>> byFile = new HashMap<>();
    private final Map<Span, List<Reference>> uses = new HashMap<>();
    private final Map<Span, Set<Span>> dependencies = new HashMap<>();
    private final Map<Span, Set<Span>> dependents = new HashMap<>();
    private final List<Warning> warnings;

    /**
     * Checks a project directory or single {@code .jgl} file and builds a {@link StaticAnalysis}.
     *
     * @param source path to a project directory or source file
     * @return static analysis for the checked program
     * @throws IOException if source files cannot be read
     */
    public static StaticAnalysis check(Path source) throws IOException {
        return new StaticAnalysis(Sources.check(source));
    }

    /**
     * Builds a static analysis from a checked {@link Program}.
     *
     * @param program checked program to analyze
     */
    public StaticAnalysis(Program program) {
        this(SemanticModel.of(program));
    }

    /**
     * Builds dependency graphs, reference indices, and unused-declaration warnings from {@code model}.
     *
     * @param model linked semantic model
     */
    public StaticAnalysis(SemanticModel model) {
        this.model = model;
        for (Symbol symbol : model.symbols()) {
            declarations.put(symbol.at(), symbol);
            // A change to a declared field or parameter can matter even if its value is never read.
            switch (symbol.kind()) {
                case PAYLOAD, ITERATOR, LOCAL, PARAMETER, INPUT, FIELD -> dependsOn(symbol.owner(), symbol.at());
                case ENDPOINT -> {
                    if (symbol.owner() != null) dependsOn(symbol.at(), symbol.owner());
                }
                default -> {}
            }
        }
        for (Reference ref : model.references()) {
            uses.computeIfAbsent(ref.target(), ignored -> new ArrayList<>()).add(ref);
            // An import only makes a name visible. It is a site to show and rename, not a dependency.
            if (ref.relation() == Relation.IMPORT) continue;
            dependsOn(ref.from(), ref.target());
            byFile.computeIfAbsent(ref.at().file(), ignored -> new TreeMap<>()).put(ref.at().start(), ref);
            Kind owner = declaration(ref.from()).kind();
            if (owner == Kind.PAYLOAD || owner == Kind.ITERATOR || owner == Kind.LOCAL || owner == Kind.CONSTANT) {
                initializers.computeIfAbsent(ref.from(), ignored -> new ArrayList<>()).add(ref);
            }
        }
        uses.replaceAll((key, value) -> List.copyOf(value));
        warnings = unused();
    }

    /**
     * Returns the underlying semantic model.
     *
     * @return analyzed semantic model
     */
    public SemanticModel model() { return model; }

    /**
     * Looks up the symbol declared at {@code at}.
     *
     * @param at declaration span
     * @return declared symbol, or {@code null} if none exists at {@code at}
     */
    public Symbol declaration(Span at) { return declarations.get(at); }

    /**
     * Returns all recorded references targeting {@code target}.
     *
     * @param target target declaration
     * @return immutable list of references to {@code target}
     */
    public List<Reference> references(Symbol target) { return uses.getOrDefault(target.at(), List.of()); }

    /**
     * Returns all unused-declaration warnings computed for the program.
     *
     * @return immutable list of warnings
     */
    public List<Warning> warnings() { return warnings; }

    /** Resolve expression inputs through local aliases. Stop at each call site, without entering its callee. */
    public record Prerequisites(List<Symbol> reads, List<Reference> requiredCalls) {}

    /**
     * Collects bindings read and calls required to evaluate {@code expression}, following local aliases.
     *
     * @param expression source span of the expression to inspect
     * @return direct reads and required call references
     */
    public Prerequisites prerequisites(Span expression) {
        var calls = new LinkedHashSet<Reference>();
        var visited = new LinkedHashSet<Span>();
        var pending = new ArrayDeque<Reference>();
        var reads = new LinkedHashSet<Span>();
        for (var ref : within(expression)) {
            if (ref.relation() == Relation.READ) reads.add(ref.target());
            pending.add(ref);
        }
        while (!pending.isEmpty()) {
            var ref = pending.removeFirst();
            if (ref.relation() == Relation.CALL) calls.add(ref);
            else if (visited.add(ref.target())) pending.addAll(initializers.getOrDefault(ref.target(), List.of()));
        }
        return new Prerequisites(reads.stream().map(this::declaration).toList(), List.copyOf(calls));
    }

    private Collection<Reference> within(Span expression) {
        var file = byFile.get(expression.file());
        if (file == null) return List.of();
        return file.subMap(expression.start(), true, expression.end(), false).values();
    }

    /** Identify exactly which typed values use a binding, including the decisions that select each branch. */
    public List<ResponseValue> responsesFor(Symbol subject) {
        var affected = reachable(dependents, List.of(subject.at()));
        var values = new ArrayList<ResponseValue>();
        for (var response : model.responses()) {
            var field = response.field();
            if (subject.at().equals(field.target()) || subject.at().equals(field.from())
                    || subject.at().equals(declaration(field.target()).owner())
                    || subject.at().equals(declaration(field.from()).owner())
                    || dependsOnAny(response.expression(), affected)
                    || response.guards().stream().anyMatch(g -> dependsOnAny(g.condition(), affected))) {
                values.add(response);
            }
        }
        return List.copyOf(values);
    }

    private boolean dependsOnAny(Span expression, Set<Span> affected) {
        return within(expression).stream().anyMatch(ref -> affected.contains(ref.target()));
    }

    /** Calls made in a local initializer belong to the containing endpoint in the call hierarchy. */
    public Span caller(Reference call) {
        Symbol owner = declaration(call.from());
        while (owner.kind() == Kind.LOCAL || owner.kind() == Kind.ITERATOR || owner.kind() == Kind.PAYLOAD) {
            owner = declaration(owner.owner());
        }
        return owner.at();
    }

    /**
     * Returns all call sites that invoke {@code subject}.
     *
     * @param subject callee symbol
     * @return incoming call sites targeting {@code subject}
     */
    public List<CallSite> incomingCalls(Symbol subject) {
        return model.calls().stream().filter(site -> site.call().target().equals(subject.at())).toList();
    }

    /**
     * Returns all call sites whose enclosing caller is {@code subject}.
     *
     * @param subject caller symbol
     * @return outgoing call sites originating from {@code subject}
     */
    public List<CallSite> outgoingCalls(Symbol subject) {
        return model.calls().stream().filter(site -> caller(site.call()).equals(subject.at())).toList();
    }

    private void dependsOn(Span owner, Span dependency) {
        dependencies.computeIfAbsent(owner, ignored -> new LinkedHashSet<>()).add(dependency);
        dependents.computeIfAbsent(dependency, ignored -> new LinkedHashSet<>()).add(owner);
    }

    private static Set<Span> reachable(Map<Span, Set<Span>> edges, List<Span> starts) {
        var seen = new LinkedHashSet<>(starts);
        var pending = new ArrayDeque<>(starts);
        while (!pending.isEmpty()) {
            for (Span next : edges.getOrDefault(pending.removeFirst(), Set.of())) {
                if (seen.add(next)) pending.addLast(next);
            }
        }
        return seen;
    }

    /** All transitively affected declarations in stable source order, including indirect callers. */
    public List<Symbol> affectedBy(Symbol changed) {
        var affected = reachable(dependents, List.of(changed.at()));
        affected.remove(changed.at());
        return model.symbols().stream().filter(s -> affected.contains(s.at())).toList();
    }

    /**
     * Summarizes transitive effects, captured constants, and execution purity for {@code symbol}.
     *
     * @param symbol symbol to summarize
     * @return execution and effect summary
     */
    public Summary summary(Symbol symbol) {
        var effects = EnumSet.noneOf(Effect.class);
        var captures = new ArrayList<Symbol>();
        for (Span at : reachable(dependencies, List.of(symbol.at()))) {
            Symbol dependency = declaration(at);
            effects.addAll(dependency.effects());
            if (dependency.kind() == Kind.CONSTANT && !at.equals(symbol.at())) captures.add(dependency);
        }
        var execution = symbol.kind() != Kind.FUNCTION || !effects.isEmpty() ? Execution.LOCAL_ONLY
                : captures.isEmpty() ? Execution.ARGUMENTS_ONLY : Execution.REQUIRES_CONSTANTS;
        return new Summary(List.copyOf(effects), List.copyOf(captures), execution);
    }

    private List<Warning> unused() {
        var roots = model.symbols().stream()
                .filter(s -> s.kind() == Kind.ENDPOINT || s.kind() == Kind.RESOURCE)
                .map(Symbol::at).toList();
        var live = reachable(dependencies, roots);
        var result = new ArrayList<Warning>();
        for (var symbol : model.symbols()) {
            boolean unused = switch (symbol.kind()) {
                case FUNCTION, CONSTANT -> !live.contains(symbol.at());
                case PARAMETER -> !declaration(symbol.owner()).effects().contains(Effect.JAVA)
                        && references(symbol).isEmpty();
                case PAYLOAD, ITERATOR, LOCAL -> references(symbol).isEmpty();
                default -> false;
            };
            if (unused) result.add(new Warning(symbol.at(), "JGL301", "Unused declaration '" + symbol.name() + "'."));
        }
        return List.copyOf(result);
    }

    /**
     * Formats a {@link SourceError} message with either the mismatched field declaration location
     * or a one-edit spelling suggestion when available.
     *
     * @param error source error to format
     * @return enriched diagnostic message
     */
    public static String message(SourceError error) {
        if (error.field() != null) {
            var at = error.field().declaration();
            return error.getMessage() + " See " + at.file() + ":" + (at.start().line() + 1)
                    + ":" + (at.start().character() + 1) + ".";
        }
        String suggestion = suggestion(error);
        return error.getMessage() + (suggestion == null ? "" : " Did you mean '" + suggestion + "'?");
    }

    /** Only propose a unique one-edit repair. Include adjacent transpositions. An import line is the better repair. */
    public static String suggestion(SourceError error) {
        String code = error.diagnostic().code();
        if (error.importLine() != null || !code.equals("JGL108") && !code.equals("JGL205")) return null;
        String match = null;
        for (var name : error.candidates()) {
            if (!oneEdit(error.token(), name)) continue;
            if (match != null) return null;
            match = name;
        }
        return match;
    }

    private static boolean oneEdit(String a, String b) {
        if (a.length() > b.length()) return oneEdit(b, a);
        if (b.length() - a.length() > 1) return false;
        int i = 0;
        while (i < a.length() && a.charAt(i) == b.charAt(i)) i++;
        if (a.length() != b.length()) return a.regionMatches(i, b, i + 1, a.length() - i);
        if (i == a.length()) return false;
        if (a.regionMatches(i + 1, b, i + 1, a.length() - i - 1)) return true;
        return i + 1 < a.length() && a.charAt(i) == b.charAt(i + 1) && a.charAt(i + 1) == b.charAt(i)
                && a.regionMatches(i + 2, b, i + 2, a.length() - i - 2);
    }
}
