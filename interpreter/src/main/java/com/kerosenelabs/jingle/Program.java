package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A checked Jingle program. All evaluation state belongs to a single request. */
public final class Program {
    private static final int MAX_TEXT = 1_048_576;
    private static final class TextLimit extends RuntimeException {}
    private static final class CallLimit extends RuntimeException {}

    public record Response(int status, Map<String, Object> body) {
        public Response {
            body = Collections.unmodifiableMap(new LinkedHashMap<>(body));
        }
    }

    /**
     * One evaluated request. The endpoint is its declared template, such as GET /hello/{name}, or null when none matched.
     * A failure is a response produced by the runtime. Responses returned by Jingle source carry no failure.
     */
    public record Outcome(String endpoint, Failure failure, Response response) {}

    /** A runtime failure code and, for input failures, the declared input name. Neither contains request values. */
    public record Failure(String code, String field) {}

    final Ast tree;
    private final List<Endpoint> endpoints;
    private volatile Map<Token, Object> constants;

    Program(List<Scope> scopes, Map<String, Shape> shapes) {
        tree = new Ast(List.copyOf(scopes), Collections.unmodifiableMap(new LinkedHashMap<>(shapes)));
        endpoints = scopes.stream().flatMap(s -> s.endpoints().stream()).toList();
        // Checking never materializes user values. Text lengths and call counts suffice for initializers.
        constants(true);
    }

    public static Program parse(String source) {
        var symbols = new Symbols();
        return link(List.of(new Parser(null, source, symbols)), symbols);
    }

    /** Check a set of named sources as one program, in stable file name order. */
    public static Program parseFiles(Map<String, String> sources) {
        if (sources.isEmpty()) throw new IllegalArgumentException("No Jingle sources supplied.");
        var symbols = new Symbols();
        var files = new ArrayList<Parser>();
        new TreeMap<>(sources).forEach((name, source) -> files.add(new Parser(name, source, symbols)));
        return link(files, symbols);
    }

    private static Program link(List<Parser> files, Symbols symbols) {
        var pending = new ArrayList<Parser>();
        for (Parser file : files) file.declarations(pending);
        symbols.checkAll();
        if (pending.isEmpty()) {
            throw new SourceError(files.getFirst().current(), "JGL001", "Declare at least one GET endpoint.");
        }
        var failures = new ArrayList<SourceError>();
        var scope = symbols.link(null, null, pending, new LinkedHashMap<>(), Map.of(), failures);
        SourceError.reject(failures);
        return new Program(List.of(scope), Map.of());
    }

    /** Evaluate a GET request target such as /hello/Ada?visits=2 without opening a socket. */
    public Response get(String target) {
        return evaluate(target).response();
    }

    /** Evaluate a GET and identify what handled it, without exposing the raw target. */
    public Outcome evaluate(String target) {
        String matched = null;
        try {
            var request = Request.parse(target);
            for (Endpoint endpoint : endpoints) {
                var captures = endpoint.path().match(request.segments());
                if (captures == null) continue;
                matched = "GET " + endpoint.path().template();
                return new Outcome(matched, null, execute(endpoint, captures, request.query()));
            }
            return failed(null, 404, new Failure("not_found", null));
        } catch (Request.BadInput e) {
            return failed(matched, 400, e.failure());
        } catch (CallLimit e) {
            return failed(matched, 500, new Failure("call_limit", null));
        } catch (TextLimit e) {
            return failed(matched, 500, new Failure("text_limit", null));
        }
    }

    private static Outcome failed(String endpoint, int status, Failure failure) {
        var body = new LinkedHashMap<String, Object>();
        body.put("code", failure.code());
        if (failure.field() != null) body.put("field", failure.field());
        return new Outcome(endpoint, failure, new Response(status, body));
    }

    private Response execute(Endpoint endpoint, Map<String, String> captures, Map<String, String> query) {
        var locals = new HashMap<String, Object>();
        int queryCount = 0;
        for (Binding binding : endpoint.inputs()) {
            String name = binding.name().text();
            boolean fromQuery = binding.source() == Source.QUERY;
            if (fromQuery) queryCount++;
            locals.put(name, Request.convert(binding.type(), name, (fromQuery ? query : captures).get(name)));
        }
        if (queryCount != query.size()) throw new Request.BadInput("unknown_query");
        if (constants == null) initializeConstants();
        return new Evaluation(constants, false).execute(endpoint.block(), locals);
    }

    private synchronized void initializeConstants() {
        if (constants == null) constants = constants(false);
    }

    // The resolver orders definitions after their dependencies, including forward references.
    private Map<Token, Object> constants(boolean lengthsOnly) {
        var values = new HashMap<Token, Object>();
        for (var scope : tree.scopes()) {
            for (var definition : scope.definitions()) {
                if (definition.function()) continue;
                try {
                    var evaluation = new Evaluation(values, lengthsOnly);
                    values.put(definition.name(), evaluation.value(definition.value(), Map.of(), 0));
                } catch (TextLimit | CallLimit e) {
                    throw new SourceError(definition.name(), "JGL112", "Shared value exceeds the evaluation limit.");
                }
            }
        }
        return Map.copyOf(values);
    }

    private static final class Evaluation {
        private final Map<Token, Object> constants;
        private final boolean lengthsOnly;
        private int remaining = 10_000;

        Evaluation(Map<Token, Object> constants, boolean lengthsOnly) {
            this.constants = constants;
            this.lengthsOnly = lengthsOnly;
        }

        Response execute(Block block, Map<String, Object> locals) {
            for (Local local : block.locals()) {
                locals.put(local.name().text(), value(local.expression(), locals, 0));
            }
            if (block.result() instanceof Branch(var condition, var yes, var no)) {
                return execute((boolean) value(condition, locals, 0) ? yes : no, locals);
            }
            var response = (Return) block.result();
            var body = new LinkedHashMap<String, Object>();
            int available = MAX_TEXT;
            for (Field field : response.fields()) {
                Object value = value(field.expression(), locals, 0);
                available -= field.name().length();
                if (value instanceof String text) available -= text.length();
                if (available < 0) throw new TextLimit();
                body.put(field.name(), value);
            }
            return new Response(Integer.parseInt(response.status().text()), body);
        }

        Object value(Expression expression, Map<String, Object> locals, int depth) {
            return switch (expression) {
                case Literal literal -> lengthsOnly && literal.value() instanceof String text
                        ? text.length() : literal.value();
                case Variable variable -> locals.get(variable.declaration().name().text());
                case Shared shared -> constants.get(shared.declaration().name());
                case Call call -> {
                    if (depth >= 64 || --remaining < 0) throw new CallLimit();
                    var parameters = new HashMap<String, Object>();
                    for (int i = 0; i < call.arguments().size(); i++) {
                        String name = call.declaration().parameters().get(i).name().text();
                        parameters.put(name, value(call.arguments().get(i), locals, depth + 1));
                    }
                    yield value(call.declaration().value(), parameters, depth + 1);
                }
                case Join join -> {
                    var result = new StringBuilder();
                    int size = 0;
                    for (Expression part : join.parts()) {
                        Object text = value(part, locals, depth);
                        int length = lengthsOnly ? (int) text : ((String) text).length();
                        if (length > MAX_TEXT - size) throw new TextLimit();
                        size += length;
                        if (!lengthsOnly) result.append(text);
                    }
                    yield lengthsOnly ? size : result.toString();
                }
                case Comparison comparison -> {
                    Object a = value(comparison.left(), locals, depth);
                    Object b = value(comparison.right(), locals, depth);
                    // No control flow in a shared expression depends on a comparison result.
                    if (lengthsOnly) yield false;
                    yield switch (comparison.operator()) {
                        case EQUAL -> a.equals(b);
                        case NOT_EQUAL -> !a.equals(b);
                        case LESS -> (long) a < (long) b;
                        case GREATER -> (long) a > (long) b;
                    };
                }
            };
        }
    }
}
