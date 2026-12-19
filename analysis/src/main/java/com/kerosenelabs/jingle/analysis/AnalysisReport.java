package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.project.Sources;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Shared CLI and MCP projection. Match the one-based source coordinates used by check --json. */
public final class AnalysisReport {
    public record Location(String file, int line, int column, int length) {
        Location(Span span) {
            this(span.file(), span.start().line() + 1, span.start().character() + 1,
                    span.end().character() - span.start().character());
        }
    }
    public record Declaration(String id, String name, Kind kind, String type, Location source) {
        Declaration(Symbol symbol) {
            this(identifier(symbol), symbol.name(), symbol.kind(), symbol.type(), new Location(symbol.at()));
        }
    }
    /** From is null for an import in sources without a resource. */
    public record Use(Relation relation, Location source, Declaration from, Declaration target) {}
    public record FieldMismatch(String endpoint, String type, String name, SourceError.Mismatch reason,
                                String expected, String actual, Location declaration) {}
    public record Warning(String code, String message, Location source) {}
    public record Detail(Declaration definition, String signature, List<Effect> effects,
                  StaticAnalysis.Execution execution, List<Declaration> captures) {}
    public record ArgumentInfo(Declaration parameter, Location expression, List<Declaration> reads,
                               List<Location> requiredCalls) {}
    public record GuardInfo(Location condition, boolean expected, String variant, List<Declaration> reads, List<Location> requiredCalls) {}
    public record Invocation(Location source, Declaration from, Declaration target,
                             List<ArgumentInfo> arguments, List<GuardInfo> guards) {}
    public record Response(Declaration endpoint, Declaration field, Location source, Location expression,
                           List<Declaration> reads, List<Use> calls, List<GuardInfo> guards) {}
    public record Inventory(List<Detail> symbols, List<Use> references, List<Invocation> calls,
                            List<Response> responses, List<Warning> warnings) {}
    public record Impact(Detail symbol, List<Use> references, List<Declaration> affected,
                         List<Invocation> calls, List<Response> responses) {}
    public record Hierarchy(Declaration symbol, List<Invocation> incoming, List<Invocation> outgoing) {}
    public record Change(Location source, String newText) {}
    public record Preview(Declaration symbol, List<Change> edits) {}

    private final StaticAnalysis analysis;
    private final SemanticTools tools;

    public AnalysisReport(StaticAnalysis analysis) {
        this.analysis = analysis;
        tools = new SemanticTools(analysis);
    }

    /** Keep the existing file/error pair even when several endpoints fail independently. */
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

    public Inventory inventory() {
        return new Inventory(analysis.model().symbols().stream().map(this::detail).toList(),
                analysis.model().references().stream().map(this::use).toList(),
                analysis.model().calls().stream().map(this::invocation).toList(),
                analysis.model().responses().stream().map(this::response).toList(), warnings());
    }

    public List<Warning> warnings() {
        return analysis.warnings().stream().map(w -> new Warning(w.code(), w.message(), new Location(w.at()))).toList();
    }

    public static String identifier(Symbol symbol) {
        var at = symbol.at();
        return at.file() + ":" + (at.start().line() + 1) + ":" + (at.start().character() + 1);
    }

    public List<Declaration> symbols(String query) {
        return analysis.model().symbols().stream().filter(s -> s.name().contains(query)).map(Declaration::new).toList();
    }

    public Optional<Impact> impactAt(String file, Position point) {
        return tools.at(file, point).map(selected -> impact(selected.declaration()));
    }

    public Impact impact(Symbol symbol) {
        return new Impact(detail(symbol), analysis.references(symbol).stream().map(this::use).toList(),
                analysis.affectedBy(symbol).stream().map(Declaration::new).toList(),
                analysis.outgoingCalls(symbol).stream().map(this::invocation).toList(),
                analysis.responsesFor(symbol).stream().map(this::response).toList());
    }

    public Hierarchy hierarchy(Symbol symbol) {
        return new Hierarchy(new Declaration(symbol),
                analysis.incomingCalls(symbol).stream().map(this::invocation).toList(),
                analysis.outgoingCalls(symbol).stream().map(this::invocation).toList());
    }

    public Preview preview(Sources.Snapshot snapshot, Symbol symbol, String name) {
        var edits = Rename.preview(snapshot, tools, symbol, name);
        return new Preview(new Declaration(symbol), edits.stream()
                .map(edit -> new Change(new Location(edit.at()), edit.newText())).toList());
    }

    private Detail detail(Symbol symbol) {
        var summary = analysis.summary(symbol);
        return new Detail(new Declaration(symbol), tools.signature(symbol), summary.effects(), summary.execution(),
                summary.captures().stream().map(Declaration::new).toList());
    }

    private Response response(ResponseValue value) {
        var ref = value.field();
        var inputs = analysis.prerequisites(value.expression());
        return new Response(new Declaration(analysis.declaration(ref.from())),
                new Declaration(analysis.declaration(ref.target())), new Location(ref.at()), new Location(value.expression()),
                inputs.reads().stream().map(Declaration::new).toList(), inputs.requiredCalls().stream().map(this::use).toList(),
                value.guards().stream().map(this::guard).toList());
    }

    private Invocation invocation(CallSite site) {
        var ref = site.call();
        return new Invocation(new Location(ref.at()), new Declaration(analysis.declaration(analysis.caller(ref))),
                new Declaration(analysis.declaration(ref.target())), site.arguments().stream().map(this::argument).toList(),
                site.guards().stream().map(this::guard).toList());
    }

    private ArgumentInfo argument(Argument argument) {
        var inputs = analysis.prerequisites(argument.expression());
        return new ArgumentInfo(new Declaration(analysis.declaration(argument.parameter())), new Location(argument.expression()),
                inputs.reads().stream().map(Declaration::new).toList(),
                inputs.requiredCalls().stream().map(Reference::at).map(Location::new).toList());
    }

    private GuardInfo guard(Guard guard) {
        var inputs = analysis.prerequisites(guard.condition());
        return new GuardInfo(new Location(guard.condition()), guard.expected(), guard.variant(),
                inputs.reads().stream().map(Declaration::new).toList(),
                inputs.requiredCalls().stream().map(Reference::at).map(Location::new).toList());
    }

    private Use use(Reference ref) {
        var from = ref.from() == null ? null : new Declaration(analysis.declaration(ref.from()));
        return new Use(ref.relation(), new Location(ref.at()), from, new Declaration(analysis.declaration(ref.target())));
    }
}
