package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonFactory;
import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;
import com.kerosenelabs.jingle.Program.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Check scopes and types while building the immutable instructions for each endpoint. */
final class Parser {
    private static final JsonFactory JSON = new JsonFactory();
    private final List<Token> tokens;
    private int position;

    Parser(String source) {
        tokens = Lexer.scan(source).stream().filter(token -> token.kind() != Kind.COMMENT).toList();
    }

    Program parse() {
        List<Endpoint> endpoints = new ArrayList<>();
        blankLines();
        if (at(Kind.EOF)) {
            throw syntax("Declare an endpoint GET \"/path\".");
        }
        while (!at(Kind.EOF)) {
            expect("endpoint");
            expect("GET");
            Token path = current();
            Route route = Route.parse(path, string());
            for (Endpoint earlier : endpoints) {
                if (route.overlaps(earlier.path())) {
                    throw new SourceError(path, "JGL103", "This route overlaps an earlier GET endpoint.");
                }
            }
            endLine();
            endpoints.add(endpoint(route));
        }
        return new Program(endpoints);
    }

    private Endpoint endpoint(Route route) {
        if (!take("allow") || !take("public")) {
            throw new SourceError(current(), "JGL104", "Declare 'allow public' before the endpoint body.");
        }
        endLine();
        var inputs = new ArrayList<Binding>();
        var scope = new HashMap<String, Type>();
        var missing = new LinkedHashSet<>(route.parameters());
        while (take("accepts")) {
            Token name = newName(scope);
            expect("as");
            Type type = switch (current().text()) {
                case "Text" -> Type.TEXT;
                case "Integer" -> Type.INTEGER;
                case "Boolean" -> Type.BOOLEAN;
                default -> throw syntax("Expected Text, Integer or Boolean.");
            };
            position++;
            expect("from");
            Source source;
            if (take("path")) {
                source = Source.PATH;
                if (!missing.remove(name.text())) {
                    throw new SourceError(name, "JGL105", "There is no {" + name.text() + "} in this route.");
                }
            } else {
                expect("query");
                source = Source.QUERY;
            }
            inputs.add(new Binding(name.text(), type, source));
            scope.put(name.text(), type);
            endLine();
        }
        if (!missing.isEmpty()) {
            throw new SourceError(current(), "JGL105", "Declare the path input {" + missing.getFirst() + "}.");
        }
        Block block = block(scope, 0);
        expect("end");
        endLine();
        return new Endpoint(route, List.copyOf(inputs), block);
    }

    private Block block(Map<String, Type> scope, int depth) {
        if (depth > 32) {
            throw syntax("Use at most 32 nested conditions.");
        }
        var locals = new ArrayList<Local>();
        while (take("let")) {
            Token name = newName(scope);
            expect("be");
            Expression value = expression(scope);
            locals.add(new Local(name.text(), value));
            scope.put(name.text(), value.type());
            endLine();
        }
        Result result;
        if (take("if")) {
            Token start = current();
            Expression condition = expression(scope);
            requireType(start, condition, Type.BOOLEAN, "An if condition must be Boolean.");
            endLine();
            Block yes = block(new HashMap<>(scope), depth + 1);
            expect("else");
            endLine();
            Block no = block(new HashMap<>(scope), depth + 1);
            expect("end");
            endLine();
            result = new Branch(condition, yes, no);
        } else if (take("return")) {
            result = response(scope);
        } else {
            throw syntax("Expected a let binding, an if condition or a return statement.");
        }
        return new Block(List.copyOf(locals), result);
    }

    private Return response(Map<String, Type> scope) {
        expect("{");
        var fields = new ArrayList<Field>();
        var names = new HashSet<String>();
        if (!take("}")) {
            do {
                Token key = current();
                String name = string();
                if (!names.add(name)) {
                    throw new SourceError(key, "JGL106", "Duplicate response field.");
                }
                expect(":");
                fields.add(new Field(name, expression(scope)));
            } while (take(","));
            expect("}");
        }
        expect("with");
        int status = switch (current().text()) {
            case "200" -> 200;
            case "400" -> 400;
            case "404" -> 404;
            default -> throw syntax("Expected status 200, 400 or 404.");
        };
        position++;
        endLine();
        return new Return(List.copyOf(fields), status);
    }

    private Expression expression(Map<String, Type> scope) {
        Expression left = joined(scope);
        Token operator = current();
        if (!take("is")) {
            return left;
        }
        Operator op = Operator.EQUAL;
        if (take("not")) {
            op = Operator.NOT_EQUAL;
        } else if (take("less") || take("greater")) {
            op = tokens.get(position - 1).text().equals("less") ? Operator.LESS : Operator.GREATER;
            expect("than");
            requireType(operator, left, Type.INTEGER, "Ordered comparisons require Integer operands.");
        }
        Expression right = joined(scope);
        requireType(operator, right, left.type(), "Compare values of the same type.");
        return new Comparison(left, op, right);
    }

    private Expression joined(Map<String, Type> scope) {
        Token start = current();
        Expression first = atom(scope);
        if (!take("+")) {
            return first;
        }
        var parts = new ArrayList<Expression>();
        String message = "Use + only between Text values.";
        requireType(start, first, Type.TEXT, message);
        parts.add(first);
        do {
            Token part = current();
            Expression next = atom(scope);
            requireType(part, next, Type.TEXT, message);
            parts.add(next);
        } while (take("+"));
        return new Join(List.copyOf(parts));
    }

    private Expression atom(Map<String, Type> scope) {
        Token token = current();
        return switch (token.kind()) {
            case STRING -> new Literal(Type.TEXT, string());
            case BOOLEAN -> {
                position++;
                yield new Literal(Type.BOOLEAN, Boolean.parseBoolean(token.text()));
            }
            case INTEGER -> {
                position++;
                try {
                    yield new Literal(Type.INTEGER, Long.parseLong(token.text()));
                } catch (NumberFormatException e) {
                    throw new SourceError(token, "JGL107", "Integer is outside the signed 64-bit range.");
                }
            }
            case NAME -> {
                Type type = scope.get(token.text());
                if (type == null) {
                    throw new SourceError(token, "JGL108", "Unknown name '" + token.text() + "'.");
                }
                position++;
                yield new Variable(type, token.text());
            }
            default -> throw syntax("Expected a value or a declared name.");
        };
    }

    private void requireType(Token token, Expression value, Type expected, String message) {
        if (value.type() != expected) {
            throw new SourceError(token, "JGL109", message);
        }
    }

    private String string() {
        Token token = current();
        if (!at(Kind.STRING)) {
            throw syntax("Expected a double-quoted string.");
        }
        position++;
        try (var parser = JSON.createParser(token.text())) {
            parser.nextToken();
            String value = parser.getText();
            if (value.codePoints().anyMatch(c -> c >= 0xd800 && c <= 0xdfff)) {
                throw new SourceError(token, "JGL002", "Unpaired surrogate in string.");
            }
            return value;
        } catch (IOException e) {
            throw new SourceError(token, "JGL002", "Close the string and use valid JSON escapes.");
        }
    }

    private Token newName(Map<String, Type> scope) {
        Token name = current();
        if (!at(Kind.NAME)) {
            throw syntax("Expected a name that is not a reserved word.");
        }
        if (scope.containsKey(name.text())) {
            throw new SourceError(name, "JGL110", "Name '" + name.text() + "' is already declared.");
        }
        position++;
        return name;
    }

    private Token current() {
        return tokens.get(position);
    }

    private boolean at(Kind kind) {
        return current().kind() == kind;
    }

    private boolean take(String text) {
        if (!current().text().equals(text)) {
            return false;
        }
        position++;
        return true;
    }

    private void expect(String text) {
        if (!take(text)) {
            throw syntax("Expected '" + text + "'.");
        }
    }

    private void endLine() {
        if (!at(Kind.NEWLINE) && !at(Kind.EOF)) {
            throw syntax("Expected the end of the line.");
        }
        blankLines();
    }

    private void blankLines() {
        while (at(Kind.NEWLINE)) {
            position++;
        }
    }

    private SourceError syntax(String message) {
        return new SourceError(current(), "JGL001", message);
    }
}
