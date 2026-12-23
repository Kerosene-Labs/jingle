package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.project.Sources;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Shared projection layer for CLI and MCP JSON output, built on top of {@link StaticAnalysis}.
 *
 * <p>All reported {@link Location} coordinates are one-based (line and column starting at 1) to match
 * {@code jingle check --json} and human-readable compiler diagnostics.
 */
public final class AnalysisReport {
    /**
     * One-based source span coordinates matching {@code check --json} output.
     *
     * @param file   project-relative or source file path
     * @param line   one-based start line
     * @param column one-based start column
     * @param length character length on the starting line
     */
    public record Location(String file, int line, int column, int length) {
        /**
         * Converts a zero-based compiler {@link Span} into one-based {@link Location} coordinates.
         *
         * @param span source span to convert
         */
        Location(Span span) {
            this(span.file(), span.start().line() + 1, span.start().character() + 1,
                    span.end().character() - span.start().character());
        }
    }

    /**
     * Summary of a declared symbol in the analyzed program.
     *
     * @param id     stable declaration identifier ({@code file:line:column})
     * @param name   declared identifier name
     * @param kind   semantic symbol kind
     * @param type   resolved Jingle type name, if applicable
     * @param source declaration source location
     */
    public record Declaration(String id, String name, Kind kind, String type, Location source) {
        /**
         * Creates a declaration summary from a {@link Symbol}.
         *
         * @param symbol semantic symbol to project
         */
        Declaration(Symbol symbol) {
            this(identifier(symbol), symbol.name(), symbol.kind(), symbol.type(), new Location(symbol.at()));
        }
    }

    /**
     * Directed reference edge connecting a source location to its target declaration.
     *
     * @param relation kind of semantic relationship (read, call, import, etc.)
     * @param source   location of the referencing token
     * @param from     enclosing declaration containing the reference, or {@code null} for an import
     *                 in a source file without an enclosing resource
     * @param target   resolved declaration referenced by the edge
     */
    public record Use(Relation relation, Location source, Declaration from, Declaration target) {}

    /**
     * Details of a response or contract field mismatch reported by static checking.
     *
     * @param endpoint    endpoint signature or route label
     * @param type        declared response or record type
     * @param name        field name involved in the mismatch
     * @param reason      mismatch classification
     * @param expected    expected type or shape description
     * @param actual      actual type or shape description
     * @param declaration location of the type field declaration
     */
    public record FieldMismatch(String endpoint, String type, String name, SourceError.Mismatch reason,
                                String expected, String actual, Location declaration) {}

    /**
     * Non-fatal static analysis warning.
     *
     * @param code    diagnostic warning code
     * @param message human-readable explanation
     * @param source  location where the warning was raised
     */
    public record Warning(String code, String message, Location source) {}

    /**
     * Detailed symbol metadata including signature, effects, execution mode, and captured constants.
     *
     * @param definition declaration metadata
     * @param signature  human-readable signature string
     * @param effects    transitive side effects
     * @param execution  execution purity classification
     * @param captures   shared constants transitively read by this symbol
     */
    public record Detail(Declaration definition, String signature, List<Effect> effects,
                  StaticAnalysis.Execution execution, List<Declaration> captures) {}

    /**
     * Call argument expression together with its parameter and prerequisites.
     *
     * @param parameter     target parameter declaration
     * @param expression    source span of the argument expression
     * @param reads         bindings read while evaluating the argument
     * @param requiredCalls call sites required to evaluate the argument
     */
    public record ArgumentInfo(Declaration parameter, Location expression, List<Declaration> reads,
                               List<Location> requiredCalls) {}

    /**
     * Branch guard condition controlling whether a call or response executes.
     *
     * @param condition     source location of the guard expression
     * @param expected      expected branch truth value or outcome
     * @param variant       optional match variant name
     * @param reads         bindings read by the guard condition
     * @param requiredCalls call sites required to evaluate the guard condition
     */
    public record GuardInfo(Location condition, boolean expected, String variant, List<Declaration> reads, List<Location> requiredCalls) {}

    /**
     * Call site projection linking caller, callee, argument dependencies, and enclosing guards.
     *
     * @param source    call site location
     * @param from      enclosing caller declaration
     * @param target    called function declaration
     * @param arguments argument details in parameter order
     * @param guards    enclosing branch guards
     */
    public record Invocation(Location source, Declaration from, Declaration target,
                             List<ArgumentInfo> arguments, List<GuardInfo> guards) {}

    /**
     * Typed endpoint response field construction together with its data dependencies and guards.
     *
     * @param endpoint   enclosing endpoint declaration
     * @param field      target response field declaration
     * @param source     location of the field assignment
     * @param expression location of the assigned value expression
     * @param reads      bindings read to compute the value
     * @param calls      calls made to compute the value
     * @param guards     enclosing branch guards
     */
    public record Response(Declaration endpoint, Declaration field, Location source, Location expression,
                           List<Declaration> reads, List<Use> calls, List<GuardInfo> guards) {}

    /**
     * Complete project-wide static analysis inventory.
     *
     * @param symbols    all declared symbols with details
     * @param references all symbol references
     * @param calls      all call sites
     * @param responses  all typed endpoint response assignments
     * @param warnings   all static analysis warnings
     */
    public record Inventory(List<Detail> symbols, List<Use> references, List<Invocation> calls,
                            List<Response> responses, List<Warning> warnings) {}

    /**
     * Change-impact view for a single declaration.
     *
     * @param symbol     inspected symbol details
     * @param references direct references to the symbol
     * @param affected   transitively affected declarations
     * @param calls      outgoing calls from the symbol
     * @param responses  endpoint response values affected by the symbol
     */
    public record Impact(Detail symbol, List<Use> references, List<Declaration> affected,
                         List<Invocation> calls, List<Response> responses) {}

    /**
     * Direct incoming and outgoing call hierarchy for a symbol.
     *
     * @param symbol   root symbol of the hierarchy
     * @param incoming call sites targeting this symbol
     * @param outgoing call sites originating from this symbol
     */
    public record Hierarchy(Declaration symbol, List<Invocation> incoming, List<Invocation> outgoing) {}

    /**
     * Single source text replacement for a rename preview.
     *
     * @param source  location to replace
     * @param newText replacement identifier text
     */
    public record Change(Location source, String newText) {}

    /**
     * Preview of all edits needed to rename a symbol.
     *
     * @param symbol target declaration being renamed
     * @param edits  source changes across the project
     */
    public record Preview(Declaration symbol, List<Change> edits) {}

    private final StaticAnalysis analysis;
    private final SemanticTools tools;

    /**
     * Creates a report projection backed by a checked {@link StaticAnalysis}.
     *
     * @param analysis static analysis snapshot to project
     */
    public AnalysisReport(StaticAnalysis analysis) {
        this.analysis = analysis;
        tools = new SemanticTools(analysis);
    }

    /**
     * Formats a {@link SourceError} into the JSON-serializable failure map emitted by {@code check --json}
     * and MCP tool error responses.
     *
     * <p>The returned map always contains {@code file} and {@code error} (with {@code code}, {@code line},
     * {@code column}, {@code length}, and {@code message}). When present, it also attaches {@code call},
     * {@code field}, {@code suggestion}, and {@code import} details. When multiple independent endpoints
     * fail, subsequent errors are recursively serialized under {@code additional}.
     *
     * @param error primary source error (possibly carrying multiple failures)
     * @return ordered map describing the failure and any additional failures
     */
    public static Map<String, Object> failure(SourceError error) {
        var failure = new LinkedHashMap<String, Object>();
        var problem = error.diagnostic();
        failure.put("file", error.file());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("code", problem.code());
        detail.put("line", problem.line());
        detail.put("column", problem.column());
        detail.put("length", problem.length());
        detail.put("message", problem.message());
        if (error.call() != null) detail.put("call", error.call().signature());
        var field = error.field();
        if (field != null) {
            detail.put("field", new FieldMismatch(field.endpoint(), field.type(), field.name(), field.reason(),
                    field.expected(), field.actual(), new Location(field.declaration())));
        }
        var suggestion = StaticAnalysis.suggestion(error);
        if (suggestion != null) detail.put("suggestion", suggestion);
        if (error.importLine() != null) detail.put("import", error.importLine());
        failure.put("error", detail);
        if (error.failures().size() > 1) {
            failure.put("additional", error.failures().stream().skip(1).map(AnalysisReport::failure).toList());
        }
        return failure;
    }

    /**
     * Returns the full project inventory of symbols, references, calls, responses, and warnings.
     *
     * @return project-wide analysis inventory
     */
    public Inventory inventory() {
        return new Inventory(analysis.model().symbols().stream().map(this::detail).toList(),
                analysis.model().references().stream().map(this::use).toList(),
                analysis.model().calls().stream().map(this::invocation).toList(),
                analysis.model().responses().stream().map(this::response).toList(), warnings());
    }

    /**
     * Returns all static analysis warnings converted to one-based report locations.
     *
     * @return immutable list of warnings
     */
    public List<Warning> warnings() {
        return analysis.warnings().stream().map(w -> new Warning(w.code(), w.message(), new Location(w.at()))).toList();
    }

    /**
     * Formats the canonical {@code file:line:column} identifier for a symbol declaration.
     *
     * @param symbol declared symbol
     * @return one-based source identifier
     */
    public static String identifier(Symbol symbol) {
        var at = symbol.at();
        return at.file() + ":" + (at.start().line() + 1) + ":" + (at.start().character() + 1);
    }

    /**
     * Finds declared symbols whose names contain the given substring.
     *
     * @param query case-sensitive substring to match
     * @return matching symbol declarations
     */
    public List<Declaration> symbols(String query) {
        return analysis.model().symbols().stream().filter(s -> s.name().contains(query)).map(Declaration::new).toList();
    }

    /**
     * Computes the impact report for the symbol at the given zero-based source position.
     *
     * @param file  project-relative file path
     * @param point zero-based cursor position
     * @return impact report if a symbol exists at {@code point}
     */
    public Optional<Impact> impactAt(String file, Position point) {
        return tools.at(file, point).map(selected -> impact(selected.declaration()));
    }

    /**
     * Computes direct references, transitive dependents, outgoing calls, and affected responses for {@code symbol}.
     *
     * @param symbol target declaration
     * @return impact report for {@code symbol}
     */
    public Impact impact(Symbol symbol) {
        return new Impact(detail(symbol), analysis.references(symbol).stream().map(this::use).toList(),
                analysis.affectedBy(symbol).stream().map(Declaration::new).toList(),
                analysis.outgoingCalls(symbol).stream().map(this::invocation).toList(),
                analysis.responsesFor(symbol).stream().map(this::response).toList());
    }

    /**
     * Returns the direct incoming and outgoing call hierarchy for {@code symbol}.
     *
     * @param symbol target declaration
     * @return call hierarchy for {@code symbol}
     */
    public Hierarchy hierarchy(Symbol symbol) {
        return new Hierarchy(new Declaration(symbol),
                analysis.incomingCalls(symbol).stream().map(this::invocation).toList(),
                analysis.outgoingCalls(symbol).stream().map(this::invocation).toList());
    }

    /**
     * Previews a validated in-memory rename of {@code symbol} to {@code name}.
     *
     * @param snapshot checked source snapshot
     * @param symbol   target symbol to rename
     * @param name     proposed new identifier
     * @return preview containing the symbol and proposed source edits
     * @throws IllegalArgumentException if {@code symbol} cannot be renamed, {@code name} is invalid,
     *                                  or applying the rename changes bindings or breaks compilation
     */
    public Preview preview(Sources.Snapshot snapshot, Symbol symbol, String name) {
        var edits = Rename.preview(snapshot, tools, symbol, name);
        return new Preview(new Declaration(symbol), edits.stream()
                .map(edit -> new Change(new Location(edit.at()), edit.newText())).toList());
    }

    /**
     * Builds the detailed projection for a declared symbol, combining its signature with transitive
     * effects, execution purity, and captured shared constants.
     *
     * @param symbol declared symbol to describe
     * @return detailed symbol projection
     */
    private Detail detail(Symbol symbol) {
        var summary = analysis.summary(symbol);
        return new Detail(new Declaration(symbol), tools.signature(symbol), summary.effects(), summary.execution(),
                summary.captures().stream().map(Declaration::new).toList());
    }

    /**
     * Projects a typed endpoint response field assignment together with its prerequisite reads,
     * required calls, and enclosing branch guards.
     *
     * @param value semantic response value assignment
     * @return report projection for the response value
     */
    private Response response(ResponseValue value) {
        var ref = value.field();
        var inputs = analysis.prerequisites(value.expression());
        return new Response(new Declaration(analysis.declaration(ref.from())),
                new Declaration(analysis.declaration(ref.target())), new Location(ref.at()), new Location(value.expression()),
                inputs.reads().stream().map(Declaration::new).toList(), inputs.requiredCalls().stream().map(this::use).toList(),
                value.guards().stream().map(this::guard).toList());
    }

    /**
     * Projects a call site with its resolved enclosing caller, target declaration, argument
     * dependencies, and enclosing branch guards.
     *
     * @param site semantic call site
     * @return report projection for the call site
     */
    private Invocation invocation(CallSite site) {
        var ref = site.call();
        return new Invocation(new Location(ref.at()), new Declaration(analysis.declaration(analysis.caller(ref))),
                new Declaration(analysis.declaration(ref.target())), site.arguments().stream().map(this::argument).toList(),
                site.guards().stream().map(this::guard).toList());
    }

    /**
     * Projects a single call argument along with its bound parameter and prerequisite reads/calls.
     *
     * @param argument semantic call argument
     * @return report projection for the argument
     */
    private ArgumentInfo argument(Argument argument) {
        var inputs = analysis.prerequisites(argument.expression());
        return new ArgumentInfo(new Declaration(analysis.declaration(argument.parameter())), new Location(argument.expression()),
                inputs.reads().stream().map(Declaration::new).toList(),
                inputs.requiredCalls().stream().map(Reference::at).map(Location::new).toList());
    }

    /**
     * Projects a branch guard condition along with its prerequisite reads and required calls.
     *
     * @param guard semantic guard condition
     * @return report projection for the guard
     */
    private GuardInfo guard(Guard guard) {
        var inputs = analysis.prerequisites(guard.condition());
        return new GuardInfo(new Location(guard.condition()), guard.expected(), guard.variant(),
                inputs.reads().stream().map(Declaration::new).toList(),
                inputs.requiredCalls().stream().map(Reference::at).map(Location::new).toList());
    }

    /**
     * Projects a semantic reference edge into a {@link Use} record with one-based coordinates.
     *
     * @param ref semantic reference edge
     * @return report projection for the reference
     */
    private Use use(Reference ref) {
        var from = ref.from() == null ? null : new Declaration(analysis.declaration(ref.from()));
        return new Use(ref.relation(), new Location(ref.at()), from, new Declaration(analysis.declaration(ref.target())));
    }
}
