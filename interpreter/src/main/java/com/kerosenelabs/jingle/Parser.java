package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonFactory;
import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Check scopes and types while building a source-bearing tree for declarations and endpoints. */
final class Parser {
    private static final JsonFactory JSON = new JsonFactory();
    private final List<Token> tokens;
    private final Symbols symbols;
    private int position;
    private String resource;

    Parser(String file, String source, Symbols symbols) {
        tokens = Lexer.scan(source, file).stream().filter(token -> token.kind() != Kind.COMMENT).toList();
        this.symbols = symbols;
    }

    private Parser(Parser source) {
        tokens = source.tokens;
        position = source.position;
        symbols = source.symbols;
        resource = source.resource;
    }

    Shape shape() {
        blankLines();
        expect("type");
        Token name = newName(Map.of());
        if (!name.text().matches("[A-Z][A-Za-z0-9]*")) throw new SourceError(name, "JGL203", "Use a PascalCase type name.");
        endLine();
        var fields = new LinkedHashMap<String, Property>();
        while (take("has")) {
            Token field = newName(fields);
            expect("as");
            fields.put(field.text(), new Property(field, type()));
            endLine();
        }
        if (fields.isEmpty()) throw syntax("Declare at least one field with 'has'.");
        expect("end");
        endLine();
        if (!at(Kind.EOF)) throw new SourceError(current(), "JGL203", "Declare exactly one type per file.");
        return new Shape(name, java.util.Collections.unmodifiableMap(fields), previousLineEnd());
    }

    Token resource(List<Parser> endpoints) {
        blankLines();
        expect("resource");
        Token name = current();
        ResourceNames.validate(name);
        position++;
        resource = name.text();
        endLine();
        int start = endpoints.size();
        declarations(endpoints);
        if (start == endpoints.size()) throw syntax("Declare a GET endpoint in the resource definition.");
        expect("end");
        endLine();
        if (!at(Kind.EOF)) throw syntax("Expected one resource per definition.");
        return name;
    }

    void requireEmpty() {
        blankLines();
        if (!at(Kind.EOF)) throw new SourceError(current(), "JGL202",
                "This supporting file is reserved. Put helper declarations in service.jgl or lib/.");
    }

    void helpers() {
        var endpoints = new ArrayList<Parser>();
        declarations(endpoints);
        if (!endpoints.isEmpty()) throw new SourceError(endpoints.getFirst().current(), "JGL202",
                "Declare endpoints in the resource definition.");
    }

    // Save a cursor at each initializer or function body. Resolve it after all files are indexed.
    void declarations(List<Parser> endpoints) {
        blankLines();
        while (!at(Kind.EOF)) {
            if (resource != null && current().text().equals("end")) return;
            if (take("endpoint")) {
                endpoints.add(new Parser(this));
                skipEndpoint();
                continue;
            }
            boolean function = take("function");
            if (!function && !take("let")) {
                throw syntax("Expected endpoint, function or let.");
            }
            Token name = newName(Map.of());
            var parameters = new LinkedHashMap<String, Property>();
            Type result = null;
            if (function) {
                expect("returns");
                result = type();
                endLine();
                while (take("accepts")) {
                    Token parameter = newName(parameters);
                    expect("as");
                    parameters.put(parameter.text(), new Property(parameter, type()));
                    endLine();
                }
                expect("return");
            } else {
                expect("be");
            }
            symbols.declare(name, parameters, result, new Parser(this));
            skipLine();
            if (function) {
                expect("end");
                endLine();
            }
        }
    }

    // Only an if opens another block inside an endpoint. The saved parser checks its full syntax.
    private void skipEndpoint() {
        skipLine();
        int depth = 1;
        while (!at(Kind.EOF) && depth > 0) {
            if (take("if")) depth++;
            else if (take("end")) depth--;
            skipLine();
        }
        if (depth > 0) throw syntax("Expected 'end' before the end of this file.");
    }

    private void skipLine() {
        while (!at(Kind.NEWLINE) && !at(Kind.EOF)) position++;
        endLine();
    }

    Definition definition(Token name, Map<String, Property> parameters, Type result) {
        Token start = current();
        Expression value = expression(parameters);
        endLine();
        if (result != null) {
            requireType(start, value, result, "Function result does not match its declared type.");
        }
        return new Definition(name, List.copyOf(parameters.values()), result != null, value.type(), value,
                result == null ? value.last() : current());
    }

    Token previousLineEnd() {
        int index = position - 1;
        while (tokens.get(index).kind() == Kind.NEWLINE) index--;
        return tokens.get(index);
    }

    Token current() {
        return tokens.get(position);
    }

    Endpoint endpoint(Map<Route, Token> routes, Map<String, Shape> shapes) {
        // Linking can be repeated after collecting additional declarations.
        return new Parser(this).readEndpoint(routes, shapes);
    }

    private Endpoint readEndpoint(Map<Route, Token> routes, Map<String, Shape> shapes) {
        expect("GET");
        Token path = current();
        String relative = string();
        String prefix = resource == null ? "" : "/" + ResourceNames.directory(ResourceNames.stem(resource));
        Route route = Route.parse(path, relative, prefix);
        Token returns = null;
        Shape responseType = null;
        if (take("returns")) {
            if (!at(Kind.NAME)) throw new SourceError(current(), "JGL001", "Expected a response type.",
                    List.copyOf(shapes.keySet()));
            returns = newName(Map.of());
            responseType = shapes.get(returns.text());
            if (responseType == null) throw new SourceError(returns, "JGL203",
                    "Unknown response type '" + returns.text() + "'.", List.copyOf(shapes.keySet()));
        }
        for (var earlier : routes.entrySet()) {
            if (route.overlaps(earlier.getKey())) {
                throw new SourceError(path, "JGL103", "This route overlaps the GET endpoint at "
                        + earlier.getValue().location() + ".");
            }
        }
        routes.put(route, path);
        endLine();
        return endpointBody(route, path, returns, responseType);
    }

    private Type type() {
        Type type = switch (current().text()) {
            case "Text" -> Type.TEXT;
            case "Integer" -> Type.INTEGER;
            case "Boolean" -> Type.BOOLEAN;
            default -> throw syntax("Expected Text, Integer or Boolean.");
        };
        position++;
        return type;
    }

    private Endpoint endpointBody(Route route, Token path, Token returns, Shape responseType) {
        if (!take("allow") || !take("public")) {
            throw new SourceError(current(), "JGL104", "Declare 'allow public' before the endpoint body.");
        }
        endLine();
        var inputs = new ArrayList<Binding>();
        var scope = new HashMap<String, Property>();
        var missing = new LinkedHashSet<>(route.parameters().keySet());
        while (take("accepts")) {
            Token name = newName(scope);
            expect("as");
            Type type = type();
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
            inputs.add(new Binding(name, type, source));
            scope.put(name.text(), new Property(name, type));
            endLine();
        }
        if (!missing.isEmpty()) {
            throw new SourceError(current(), "JGL105", "Declare the path input {" + missing.getFirst() + "}.");
        }
        Block block = block(scope, 0);
        expect("end");
        endLine();
        return new Endpoint(route, List.copyOf(inputs), block, path, returns, responseType, previousLineEnd());
    }

    private Block block(Map<String, Property> scope, int depth) {
        if (depth > 32) {
            throw syntax("Use at most 32 nested conditions.");
        }
        var locals = new ArrayList<Local>();
        while (take("let")) {
            Token name = newName(scope);
            expect("be");
            Expression value = expression(scope);
            locals.add(new Local(name, value));
            scope.put(name.text(), new Property(name, value.type()));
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
        return new Block(List.copyOf(locals), result, current());
    }

    private Return response(Map<String, Property> scope) {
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
                fields.add(new Field(key, name, expression(scope)));
            } while (take(","));
            expect("}");
        }
        Token closingBrace = tokens.get(position - 1);
        expect("with");
        Token code = current();
        if (!take("200") && !take("400") && !take("404")) throw syntax("Expected status 200, 400 or 404.");
        endLine();
        return new Return(List.copyOf(fields), closingBrace, code);
    }

    private Expression expression(Map<String, Property> scope) {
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

    private Expression joined(Map<String, Property> scope) {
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

    private Expression atom(Map<String, Property> scope) {
        Token token = current();
        return switch (token.kind()) {
            case STRING -> new Literal(token, Type.TEXT, string());
            case BOOLEAN -> {
                position++;
                yield new Literal(token, Type.BOOLEAN, Boolean.parseBoolean(token.text()));
            }
            case INTEGER -> {
                position++;
                try {
                    yield new Literal(token, Type.INTEGER, Long.parseLong(token.text()));
                } catch (NumberFormatException e) {
                    throw new SourceError(token, "JGL107", "Integer is outside the signed 64-bit range.");
                }
            }
            case NAME -> {
                position++;
                Property local = scope.get(token.text());
                if (local != null) {
                    yield new Variable(token, local);
                }
                var definition = symbols.resolve(token, scope.keySet());
                if (!definition.function()) {
                    yield new Shared(token, definition);
                }
                yield call(token, definition, scope);
            }
            default -> throw new SourceError(current(), "JGL001", "Expected a value or a declared name.",
                    List.copyOf(symbols.visible(scope.keySet())));
        };
    }

    private Call call(Token name, Definition function, Map<String, Property> scope) {
        expect("(");
        var separators = new ArrayList<Token>();
        separators.add(tokens.get(position - 1));
        var parameters = function.parameters();
        var args = new ArrayList<Expression>();
        try {
            if (!take(")")) {
                while (true) {
                    Token start = current();
                    Expression value;
                    try {
                        symbols.enter(start);
                        value = expression(scope);
                    } finally {
                        symbols.leave();
                    }
                    if (args.size() < parameters.size()) {
                        Property parameter = parameters.get(args.size());
                        requireType(start, value, parameter.type(),
                                "Wrong type for '" + parameter.name().text() + "' in '" + name.text() + "'.");
                    }
                    args.add(value);
                    if (!take(",")) break;
                    separators.add(tokens.get(position - 1));
                }
                expect(")");
            }
        } catch (SourceError error) {
            throw error.inCall(function, separators, current());
        }
        Token close = tokens.get(position - 1);
        if (args.size() != parameters.size()) {
            throw new SourceError(name, "JGL113", "Expected " + parameters.size()
                    + (parameters.size() == 1 ? " argument" : " arguments")
                    + " for '" + name.text() + "', received " + args.size() + ".").inCall(function, separators, close);
        }
        return new Call(name, function, List.copyOf(args), List.copyOf(separators), close);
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

    private Token newName(Map<String, ?> scope) {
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
