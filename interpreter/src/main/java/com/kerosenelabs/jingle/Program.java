package com.kerosenelabs.jingle;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    private final List<Endpoint> endpoints;

    Program(List<Endpoint> endpoints) {
        this.endpoints = List.copyOf(endpoints);
    }

    public static Program parse(String source) {
        return new Parser(source).parse();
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
        } catch (TextLimit e) {
            return new Response(500, Map.of("code", "text_limit"));
        }
    }

    enum Type { TEXT, INTEGER, BOOLEAN }
    enum Source { PATH, QUERY }

    record Binding(String name, Type type, Source source) {}

    record Endpoint(Route path, List<Binding> inputs, Block block) {
        Response execute(Map<String, String> captures, Map<String, String> query) {
            var variables = new HashMap<String, Object>();
            int queryCount = 0;
            for (Binding binding : inputs) {
                String name = binding.name();
                boolean fromQuery = binding.source() == Source.QUERY;
                if (fromQuery) {
                    queryCount++;
                }
                String raw = (fromQuery ? query : captures).get(name);
                variables.put(name, Request.convert(binding.type(), name, raw));
            }
            if (queryCount != query.size()) {
                throw new Request.BadInput("unknown_query");
            }
            return block.execute(variables);
        }
    }

    sealed interface Expression permits Literal, Variable, Join, Comparison {
        Type type();
        Object evaluate(Map<String, Object> variables);
    }

    record Literal(Type type, Object value) implements Expression {
        public Object evaluate(Map<String, Object> variables) {
            return value;
        }
    }

    record Variable(Type type, String name) implements Expression {
        public Object evaluate(Map<String, Object> variables) {
            return variables.get(name);
        }
    }

    record Join(List<Expression> parts) implements Expression {
        public Type type() {
            return Type.TEXT;
        }

        public Object evaluate(Map<String, Object> variables) {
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

        public Object evaluate(Map<String, Object> variables) {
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
        Response execute(Map<String, Object> variables) {
            for (Local local : locals) {
                variables.put(local.name(), local.expression().evaluate(variables));
            }
            return result.execute(variables);
        }
    }

    sealed interface Result permits Branch, Return {
        Response execute(Map<String, Object> variables);
    }

    record Branch(Expression condition, Block yes, Block no) implements Result {
        public Response execute(Map<String, Object> variables) {
            return ((boolean) condition.evaluate(variables) ? yes : no).execute(variables);
        }
    }

    record Field(String name, Expression expression) {}

    record Return(List<Field> fields, int status) implements Result {
        public Response execute(Map<String, Object> variables) {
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
