package com.kerosenelabs.jingle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A checked Jingle program. All evaluation state belongs to a single request. */
public final class Program {
    // A short series of "let next be previous + previous" can otherwise exhaust the heap.
    private static final int MAX_TEXT = 1_048_576;

    private static final class TextLimit extends RuntimeException {}

    public record Response(int status, Map<String, Object> body) {
        public Response {
            body = Collections.unmodifiableMap(new LinkedHashMap<>(body));
        }
    }

    record Shape(Lexer.Token name, Map<String, Type> fields) {}

    private final List<Endpoint> endpoints;
    final Map<String, Shape> shapes;

    List<Endpoint> endpoints() {
        return endpoints;
    }

    Program(List<Endpoint> endpoints, Map<String, Shape> shapes) {
        this.shapes = Collections.unmodifiableMap(new LinkedHashMap<>(shapes));
        this.endpoints = List.copyOf(endpoints);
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
        return linkEndpoints(pending, Map.of());
    }

    static Program linkEndpoints(List<Parser> pending, Map<String, Shape> shapes) {
        var endpoints = new ArrayList<Endpoint>();
        var routes = new LinkedHashMap<Route, Lexer.Token>();
        for (Parser parser : pending) endpoints.add(parser.endpoint(routes, shapes));
        return new Program(endpoints, shapes);
    }

    static Literal constant(Lexer.Token name, Expression value) {
        try {
            return new Literal(value.type(), value.evaluate(new Frame()));
        } catch (TextLimit | CallLimit e) {
            throw new SourceError(name, "JGL112", "Shared value exceeds the evaluation limit.");
        }
    }

    /** Evaluate a GET request target such as /hello/Ada?visits=1 without opening a socket. */
    public Response get(String target) {
        try {
            var request = Request.parse(target);
            for (Endpoint endpoint : endpoints) {
                var captures = endpoint.path().match(request.segments());
                if (captures != null) {
                    return endpoint.execute(captures, request.query());
                }
            }
            return new Response(404, Map.of("code", "not_found"));
        } catch (Request.BadInput e) {
            return new Response(400, e.body());
        } catch (CallLimit e) {
            return new Response(500, Map.of("code", "call_limit"));
        } catch (TextLimit e) {
            return new Response(500, Map.of("code", "text_limit"));
        }
    }

    enum Type { TEXT, INTEGER, BOOLEAN }
    enum Source { PATH, QUERY }

    record Binding(String name, Type type, Source source) {}

    record Endpoint(Route path, List<Binding> inputs, Block block, Lexer.Token origin, String resource, String returns) {
        Response execute(Map<String, String> captures, Map<String, String> query) {
            var variables = new Frame();
            int queryCount = 0;
            for (Binding binding : inputs) {
                String name = binding.name();
                boolean fromQuery = binding.source() == Source.QUERY;
                if (fromQuery) {
                    queryCount++;
                }
                String raw = (fromQuery ? query : captures).get(name);
                variables.values.put(name, Request.convert(binding.type(), name, raw));
            }
            if (queryCount != query.size()) {
                throw new Request.BadInput("unknown_query");
            }
            return block.execute(variables);
        }
    }

    private static final class CallLimit extends RuntimeException {}

    private static final class Budget {
        int remaining = 10_000;
    }

    record Frame(Map<String, Object> values, Budget budget, int depth) {
        Frame() {
            this(new HashMap<>(), new Budget(), 0);
        }
    }

    record Call(Type type, Expression body, List<String> parameters, List<Expression> arguments) implements Expression {
        public Object evaluate(Frame caller) {
            if (caller.depth() >= 64 || --caller.budget().remaining < 0) throw new CallLimit();
            var input = new Frame(caller.values(), caller.budget(), caller.depth() + 1);
            var locals = new HashMap<String, Object>();
            for (int i = 0; i < arguments.size(); i++) {
                locals.put(parameters.get(i), arguments.get(i).evaluate(input));
            }
            return body.evaluate(new Frame(locals, caller.budget(), caller.depth() + 1));
        }
    }

    sealed interface Expression permits Literal, Variable, Join, Comparison, Call {
        Type type();
        Object evaluate(Frame variables);
    }

    record Literal(Type type, Object value) implements Expression {
        public Object evaluate(Frame variables) {
            return value;
        }
    }

    record Variable(Type type, String name) implements Expression {
        public Object evaluate(Frame variables) {
            return variables.values.get(name);
        }
    }

    record Join(List<Expression> parts) implements Expression {
        public Type type() {
            return Type.TEXT;
        }

        public Object evaluate(Frame variables) {
            var result = new StringBuilder();
            for (Expression part : parts) {
                String text = (String) part.evaluate(variables);
                if (text.length() > MAX_TEXT - result.length()) {
                    throw new TextLimit();
                }
                result.append(text);
            }
            return result.toString();
        }
    }

    enum Operator { EQUAL, NOT_EQUAL, LESS, GREATER }

    record Comparison(Expression left, Operator operator, Expression right) implements Expression {
        public Type type() {
            return Type.BOOLEAN;
        }

        public Object evaluate(Frame variables) {
            Object a = left.evaluate(variables);
            Object b = right.evaluate(variables);
            return switch (operator) {
                case EQUAL -> a.equals(b);
                case NOT_EQUAL -> !a.equals(b);
                case LESS -> (long) a < (long) b;
                case GREATER -> (long) a > (long) b;
            };
        }
    }

    record Local(String name, Expression expression) {}

    record Block(List<Local> locals, Result result) {
        Response execute(Frame variables) {
            for (Local local : locals) {
                variables.values.put(local.name(), local.expression().evaluate(variables));
            }
            return result.execute(variables);
        }
    }

    sealed interface Result permits Branch, Return {
        Response execute(Frame variables);
    }

    record Branch(Expression condition, Block yes, Block no) implements Result {
        public Response execute(Frame variables) {
            return ((boolean) condition.evaluate(variables) ? yes : no).execute(variables);
        }
    }

    record Field(String name, Expression expression) {}

    record Return(List<Field> fields, int status) implements Result {
        public Response execute(Frame variables) {
            var body = new LinkedHashMap<String, Object>();
            int remaining = MAX_TEXT;
            for (Field field : fields) {
                Object value = field.expression().evaluate(variables);
                remaining -= field.name().length();
                if (value instanceof String text) {
                    remaining -= text.length();
                }
                if (remaining < 0) {
                    throw new TextLimit();
                }
                body.put(field.name(), value);
            }
            return new Response(status, body);
        }
    }
}
