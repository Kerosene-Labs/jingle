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
import java.util.Set;

/** Check scopes and types while building a source-bearing tree for declarations and endpoints. */
final class Parser {
    private static final JsonFactory JSON = new JsonFactory();
    private static final String LATE_IMPORT = "Put imports before the first declaration.";
    private final List<Token> tokens;
    private final Symbols symbols;
    private final ClassLoader libraries;
    private final Map<String, Shape> shapes;
    private int position;
    private String resource;
    private String section;
    private boolean web;
    private Persistence.Declaration persistence;
    private boolean usesJava;
    private Program.Method method;

    Parser(String file, String source, Symbols symbols) {
        this(file, source, symbols, Parser.class.getClassLoader());
    }

    Parser(String file, String source, Symbols symbols, ClassLoader libraries) {
        this(file, source, symbols, libraries, Map.of());
    }

    Parser(String file, String source, Symbols symbols, ClassLoader libraries, Map<String, Shape> shapes) {
        this.libraries = libraries;
        this.shapes = shapes == null ? Map.of() : shapes;
        tokens = Layout.of(source, file);
        this.symbols = symbols;
    }

    private Parser(Parser source) {
        tokens = source.tokens;
        position = source.position;
        symbols = source.symbols;
        libraries = source.libraries;
        shapes = source.shapes;
        resource = source.resource;
        section = source.section;
    }

    void section(String section) {
        this.section = (section == null || section.isBlank()) ? null : section;
    }

    Shape shape() {
        blankLines();
        rejectImport("Type files cannot import names.");
        if (take("choice")) {
            Token name = newName(Map.of());
            if (!name.text().matches("[A-Z][A-Za-z0-9]*")) throw new SourceError(name, "JGL203", "Use a PascalCase choice name.");
            endLine();
            open();
            var values = new ArrayList<String>();
            var seen = new LinkedHashSet<String>();
            while (at(Kind.STRING)) {
                Token optionToken = current();
                String option = string();
                if (option.isBlank()) throw new SourceError(optionToken, "JGL203", "Choice values cannot be blank.");
                if (option.length() > Persistence.MAX_TEXT_FIELD) throw new SourceError(optionToken, "JGL203", "Choice values are too long.");
                if (!seen.add(option)) throw new SourceError(optionToken, "JGL203", "Duplicate choice value '" + option + "'.");
                values.add(option);
                endLine();
            }
            if (values.isEmpty()) throw syntax("Declare at least one choice value as a quoted string.");
            close();
            rejectImport("Type files cannot import names.");
            if (!at(Kind.EOF)) throw new SourceError(current(), "JGL203", "Declare exactly one choice per file.");
            return new Shape(name, Map.of(), List.copyOf(values), previousLineEnd());
        }
        expect("type");
        Token name = newName(Map.of());
        if (!name.text().matches("[A-Z][A-Za-z0-9]*")) throw new SourceError(name, "JGL203", "Use a PascalCase type name.");
        endLine();
        open();
        var fields = new LinkedHashMap<String, Property>();
        while (take("has")) {
            Token field = newName(fields);
            expect("as");
            fields.put(field.text(), new Property(field, type()));
            endLine();
        }
        if (fields.isEmpty()) throw syntax("Declare at least one field with 'has'.");
        close();
        rejectImport("Type files cannot import names.");
        if (!at(Kind.EOF)) throw new SourceError(current(), "JGL203", "Declare exactly one type per file.");
        return new Shape(name, java.util.Collections.unmodifiableMap(fields), previousLineEnd());
    }

    /** Look past the imports without reading them. */
    boolean startsResource() {
        var ahead = new Parser(this);
        ahead.blankLines();
        while (ahead.atImport()) ahead.skipLine();
        String first = ahead.current().text();
        return first.equals("resource") || first.equals("web") || first.equals("persistent");
    }

    /** An import from another Jingle file. A Java import is a declaration. */
    private boolean atImport() {
        return current().text().equals("import") && !tokens.get(position + 1).text().equals("java");
    }

    private void rejectImport(String message) {
        if (atImport()) throw syntax(message);
    }

    private void imports() {
        blankLines();
        while (atImport()) {
            expect("import");
            Token name = newName(Map.of());
            if (current().text().equals(",") || current().text().equals("as")) {
                throw syntax("Import one name per line, without an alias.");
            }
            expect("from");
            Token path = current();
            symbols.requestImport(new Import(name, path), string());
            endLine();
        }
    }

    Token resource(List<Parser> endpoints) {
        imports();
        boolean stored = take("persistent");
        web = take("web");
        expect("resource");
        Token name = current();
        ResourceNames.validate(name);
        position++;
        resource = name.text();
        endLine();
        open();
        if (stored) persistence = persistentModel(name);
        int start = endpoints.size();
        declarations(endpoints);
        if (!stored && start == endpoints.size()) throw syntax("Declare an endpoint in the resource definition.");
        close();
        rejectImport(LATE_IMPORT);
        if (!at(Kind.EOF)) throw syntax("Expected one resource per definition.");
        return name;
    }

    Persistence.Declaration persistence() { return persistence; }

    private Persistence.Declaration persistentModel(Token resourceName) {
        var columns = new LinkedHashMap<String, Persistence.Field>();
        var sqlNames = new HashSet<String>();
        while (take("has")) {
            Token name = newName(Map.of());
            if (!sqlNames.add(name.text().toLowerCase(java.util.Locale.ROOT))) {
                throw new SourceError(name, "JGL210", "SQLite column names must be unique ignoring case.");
            }
            expect("as");
            Token typeAt = current();
            Storage.Type type;
            List<String> choices = List.of();
            if (take("one")) {
                expect("of");
                var values = new ArrayList<String>();
                var seen = new LinkedHashSet<String>();
                while (true) {
                    Token optionToken = current();
                    String option = string();
                    if (option.isBlank()) {
                        throw new SourceError(optionToken, "JGL210", "Choice values cannot be blank.");
                    }
                    if (option.length() > Persistence.MAX_TEXT_FIELD) {
                        throw new SourceError(optionToken, "JGL210", "Choice values are too long.");
                    }
                    if (!seen.add(option)) {
                        throw new SourceError(optionToken, "JGL210", "Duplicate choice value '" + option + "'.");
                    }
                    values.add(option);
                    if (!take(",")) break;
                }
                if (values.isEmpty()) {
                    throw new SourceError(typeAt, "JGL210", "Declare at least one choice value.");
                }
                type = Storage.Type.TEXT;
                choices = List.copyOf(values);
            } else {
                Shape namedChoice = shapes.get(typeAt.text());
                if (namedChoice != null && namedChoice.isChoice()) {
                    type = Storage.Type.TEXT;
                    choices = namedChoice.choices();
                } else {
                    type = switch (typeAt.text()) {
                        case "Text" -> Storage.Type.TEXT;
                        case "Number" -> Storage.Type.INTEGER;
                        case "Boolean" -> Storage.Type.BOOLEAN;
                        case "UUID" -> Storage.Type.UUID;
                        case "Email" -> Storage.Type.EMAIL;
                        case "URL" -> Storage.Type.URL;
                        case "Timestamp" -> Storage.Type.TIMESTAMP;
                        case "Decimal" -> Storage.Type.DECIMAL;
                        default -> throw new SourceError(typeAt, "JGL210",
                                "Use Text, Number, Boolean, UUID, Email, URL, Timestamp, Decimal, a choice type, or one of \"...\" for a stored field.");
                    };
                }
                position++;
            }
            if (name.text().equals("id")) {
                if (type != Storage.Type.UUID) throw new SourceError(typeAt, "JGL210", "The generated id is a UUID.");
                expect("automatically");
                expect("generated");
                endLine();
                continue;
            }
            if (name.text().equalsIgnoreCase("id")) {
                throw new SourceError(name, "JGL210", "Use lowercase id for the generated primary key.");
            }
            boolean optional = take("optional");
            if (!optional) take("required");
            boolean unique = take("unique");
            Token reference = null;
            if (take("references")) {
                if (type != Storage.Type.UUID) throw new SourceError(typeAt, "JGL210", "A reference field must be a UUID.");
                reference = newName(Map.of());
            }
            Object defaultValue = null;
            if (take("default")) {
                Token value = current();
                defaultValue = switch (type) {
                    case TEXT -> string();
                    case EMAIL, URL, TIMESTAMP, DECIMAL -> {
                        String raw = string();
                        String valid = Validation.validate(type, raw);
                        if (valid == null) throw new SourceError(value, "JGL210",
                                "Default value is not a valid " + typeAt.text() + ".");
                        yield valid;
                    }
                    case INTEGER -> {
                        try {
                            if (!at(Kind.INTEGER)) throw new NumberFormatException();
                            position++;
                            yield Long.parseLong(value.text());
                        } catch (NumberFormatException invalid) {
                            throw new SourceError(value, "JGL210", "Use a signed 64-bit integer default.");
                        }
                    }
                    case BOOLEAN -> {
                        if (!take("true") && !take("false")) throw syntax("Use true or false for a Boolean default.");
                        yield Boolean.valueOf(value.text());
                    }
                    case UUID -> throw new SourceError(value, "JGL210", "UUID fields cannot have defaults.");
                };
            }
            if (columns.size() == 32) {
                throw new SourceError(name, "JGL210", "A persistent resource can have up to 32 stored fields plus id.");
            }
            if (defaultValue instanceof String text && !choices.isEmpty() && !choices.contains(text)) {
                throw new SourceError(name, "JGL210", "Default value '" + text + "' must be one of the declared choices.");
            }
            if (defaultValue instanceof String text && (text.length() > Persistence.MAX_TEXT_FIELD
                    || (!optional && text.isBlank()))) {
                throw new SourceError(name, "JGL210", "Use a valid Text value as the default.");
            }
            columns.put(name.text(), new Persistence.Field(name, typeAt, reference,
                    new Storage.Column(name.text(), type, optional, unique, defaultValue,
                            reference == null ? null : reference.text(), choices)));
            endLine();
        }

        var operations = new LinkedHashMap<Storage.Operation, Token>();
        var accessRules = new LinkedHashMap<Storage.Operation, String>();
        if (take("access")) {
            endLine();
            open();
            if (at(Kind.DEDENT) || at(Kind.EOF)) {
                throw new SourceError(current(), "JGL210", "Add at least one rule inside the 'access' block.");
            }
            while (!at(Kind.DEDENT) && !at(Kind.EOF)) {
                Token ruleStart = current();
                String access;
                if (take("public")) {
                    access = "public";
                } else if (current().kind() == Kind.NAME && current().text().equals("role")) {
                    access = roleRule();
                } else if (current().kind() == Kind.NAME && current().text().equals("authenticated")) {
                    throw new SourceError(ruleStart, "JGL104",
                            "Authentication is now the default; write 'has ...' instead of 'authenticated'.");
                } else {
                    access = "authenticated";
                }
                expect("has");
                if (current().kind() == Kind.NAME && current().text().equals("all")) {
                    Token allToken = current();
                    position++;
                    for (Storage.Operation operation : Storage.Operation.values()) {
                        if (operations.putIfAbsent(operation, allToken) != null) {
                            throw new SourceError(allToken, "JGL210",
                                    "Operation '" + operation.name().toLowerCase(java.util.Locale.ROOT) + "' already has an access rule.");
                        }
                        accessRules.put(operation, access);
                    }
                } else {
                    do {
                        Token action = current();
                        Storage.Operation operation;
                        try {
                            operation = Storage.Operation.valueOf(action.text().toUpperCase(java.util.Locale.ROOT));
                            if (!action.text().equals(operation.name().toLowerCase(java.util.Locale.ROOT))) {
                                throw new IllegalArgumentException();
                            }
                        } catch (IllegalArgumentException invalid) {
                            throw new SourceError(action, "JGL210",
                                    "Expected all, create, find, list, update, replace or delete.");
                        }
                        position++;
                        if (operations.putIfAbsent(operation, action) != null) {
                            throw new SourceError(action, "JGL210", "This operation already has an access rule.");
                        }
                        accessRules.put(operation, access);
                    } while (take(","));
                }
                endLine();
            }
            close();
        } else if (current().text().equals("allow")) {
            throw new SourceError(current(), "JGL210",
                    "Declare persistent operations inside an 'access' block using 'has ...', 'public has ...', or 'role \"NAME\" has ...'.");
        }
        return new Persistence.Declaration(resourceName, web, List.copyOf(columns.values()),
                java.util.Collections.unmodifiableMap(operations),
                java.util.Collections.unmodifiableMap(accessRules),
                section);
    }

    private String roleRule() {
        position++;
        Token roleToken = current();
        if (roleToken.kind() != Kind.STRING) {
            throw new SourceError(roleToken, "JGL104", "Expected a quoted role name after 'role'.");
        }
        String role = string().strip().toLowerCase(java.util.Locale.ROOT);
        if (role.isEmpty()) {
            throw new SourceError(roleToken, "JGL104", "Role name must not be empty.");
        }
        return "role:" + role;
    }

    private String accessRule() {
        if (take("public")) return "public";
        if (current().kind() == Kind.NAME && current().text().equals("authenticated")) {
            throw new SourceError(current(), "JGL104",
                    "Authentication is now the default; remove 'allow authenticated', or use 'allow public' or 'allow role \"NAME\"'.");
        }
        if (current().kind() == Kind.NAME && current().text().equals("role")) {
            return roleRule();
        }
        throw new SourceError(current(), "JGL104", "Expected 'public' or 'role \"NAME\"' after 'allow'.");
    }

    boolean web() {
        return web;
    }

    void requireEmpty() {
        blankLines();
        if (!at(Kind.EOF)) throw new SourceError(current(), "JGL202",
                "This supporting file is reserved. Put helper declarations in service.jgl or lib/.");
    }

    void helpers() {
        var endpoints = new ArrayList<Parser>();
        source(endpoints);
        if (!endpoints.isEmpty()) throw new SourceError(endpoints.getFirst().current(), "JGL202",
                "Declare endpoints in the resource definition.");
    }

    /** A complete file of imports and declarations, without a resource around them. */
    void source(List<Parser> endpoints) {
        imports();
        declarations(endpoints);
    }

    // Save a cursor at each initializer or function body. Resolve it after all files are indexed.
    private void declarations(List<Parser> endpoints) {
        while (!at(Kind.EOF) && !at(Kind.DEDENT)) {
            if (take("endpoint")) {
                endpoints.add(new Parser(this));
                skipLine();
                open();
                skipBody();
                continue;
            }
            rejectImport(LATE_IMPORT);
            if (take("import")) {
                javaImport();
                continue;
            }
            if (current().kind() == Kind.NAME && (current().text().equals("every") || current().text().equals("schedule"))) {
                jobDeclaration();
                continue;
            }
            boolean function = take("function");
            if (!function && !take("let")) {
                throw syntax("Expected endpoint, function, import, let, every or schedule.");
            }
            Token name = newName(Map.of());
            var parameters = new LinkedHashMap<String, Property>();
            expect(function ? "returns" : "as");
            Type result = type();
            if (function) {
                endLine();
                open();
                readParameters(parameters);
            } else {
                expect("be");
            }
            symbols.declare(name, parameters, function, result, new Parser(this));
            if (function) skipBody();
            else skipLine();
        }
    }

    private void jobDeclaration() {
        Token origin = current();
        String schedule;
        if (origin.text().equals("schedule")) {
            position++;
            Token exprToken = current();
            schedule = string().strip();
            try {
                CronSchedule.parseCron(schedule);
            } catch (IllegalArgumentException invalid) {
                throw new SourceError(exprToken, "JGL220", invalid.getMessage());
            }
        } else {
            position++; // consume "every"
            if (current().kind() == Kind.INTEGER) {
                Token countToken = current();
                int count;
                try {
                    count = Integer.parseInt(countToken.text());
                } catch (NumberFormatException invalid) {
                    throw new SourceError(countToken, "JGL220", "Schedule interval must be a positive whole number.");
                }
                if (count <= 0) {
                    throw new SourceError(countToken, "JGL220", "Schedule interval must be a positive whole number.");
                }
                position++;
                Token unit = current();
                String unitText = unit.text();
                if (!unitText.equals("second") && !unitText.equals("seconds")
                        && !unitText.equals("minute") && !unitText.equals("minutes")
                        && !unitText.equals("hour") && !unitText.equals("hours")) {
                    throw new SourceError(unit, "JGL220", "Expected second(s), minute(s), or hour(s).");
                }
                position++;
                schedule = "every " + count + " " + unitText;
            } else if (current().kind() == Kind.NAME && current().text().equals("day")) {
                position++;
                if (current().kind() != Kind.NAME || !current().text().equals("at")) {
                    throw new SourceError(current(), "JGL220", "Expected 'at \"HH:MM\"' after 'every day'.");
                }
                position++;
                String time = string().strip();
                if (!time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
                    throw new SourceError(origin, "JGL220", "Expected 24-hour time \"HH:MM\" (for example, \"09:00\").");
                }
                schedule = "every day at " + time;
            } else if (current().kind() == Kind.NAME && (current().text().equals("second")
                    || current().text().equals("minute") || current().text().equals("hour"))) {
                schedule = "every 1 " + current().text() + "s";
                position++;
            } else {
                throw new SourceError(current(), "JGL220", "Expected interval (e.g. '15 minutes', 'hour', or 'day at \"09:00\"').");
            }
        }
        endLine();
        open();
        if (current().kind() != Kind.NAME || !current().text().equals("run")) {
            throw new SourceError(current(), "JGL220", "Expected 'run <function>' inside a scheduled job block.");
        }
        position++;
        Token target = current();
        if (target.kind() != Kind.NAME) {
            throw new SourceError(target, "JGL220", "Expected a function name after 'run'.");
        }
        position++;
        endLine();
        close();
        symbols.addJob(new Job(schedule, target, origin));
    }

    private void readParameters(Map<String, Property> parameters) {
        while (take("accepts")) {
            Token parameter = newName(parameters);
            expect("as");
            parameters.put(parameter.text(), new Property(parameter, type()));
            endLine();
        }
    }

    private void javaImport() {
        expect("java");
        Token site = current();
        String target = string();
        expect("as");
        Token name = newName(Map.of());
        endLine();
        open();
        var parameters = new LinkedHashMap<String, Property>();
        readParameters(parameters);
        expect("returns");
        Type result = type();
        endLine();
        var failures = new LinkedHashMap<String, String>();
        while (take("fails")) {
            expect("with");
            Token variant = newName(failures);
            expect("on");
            failures.put(variant.text(), string());
            endLine();
        }
        Token end = previousLineEnd();
        Token boundary = close();
        var inputs = List.copyOf(parameters.values());
        var binding = JavaBinding.link(site, target, inputs, result, failures, libraries);
        symbols.declareImport(new Definition(name, inputs, true, result, List.of(), binding, end, true, boundary));
    }

    // Index declarations before resolving any names inside function or endpoint bodies.
    // The cursor starts inside the open block and stops after its matching DEDENT.
    private void skipBody() {
        int depth = 1;
        while (depth > 0) {
            if (at(Kind.INDENT)) {
                open();
                depth++;
            } else if (at(Kind.DEDENT)) {
                close();
                depth--;
            } else {
                skipLine();
            }
        }
    }

    private void skipLine() {
        while (!at(Kind.NEWLINE) && !at(Kind.EOF)) position++;
        endLine();
    }

    Definition definition(Token name, Map<String, Property> parameters, boolean function, Type result) {
        var scope = new HashMap<>(parameters);
        List<Statement> statements = List.of();
        Expression value = null;
        FunctionBody body = null;
        Token end;
        if (function) {
            body = functionBlock(scope, 0, new HashSet<>(), result);
            end = bodyEnd(body);
        } else {
            value = initializer(scope, result);
            if (usesJava) throw new SourceError(name, "JGL114", "Shared values cannot call Java, even through helpers.");
            endLine();
            end = value.last();
        }
        Token boundary = function ? close() : end;
        return new Definition(name, List.copyOf(parameters.values()), function, result, statements, value, body, end,
                usesJava, boundary);
    }

    private FunctionBody functionBlock(Map<String, Property> scope, int depth, Set<String> arrays, Type result) {
        var statements = statements(scope, depth, arrays);
        FunctionResult outcome;
        if (take("if")) {
            outcome = functionBranch(scope, depth, arrays, result);
        } else {
            expect("return");
            Expression value = resultValueOrExpression(scope, result);
            requireType(value.first(), value, result, "Function result does not match its declared type.");
            endLine();
            outcome = new FunctionReturn(value);
        }
        return new FunctionBody(statements, outcome);
    }

    private Expression resultValueOrExpression(Map<String, Property> scope, Type declared) {
        if (declared instanceof ResultType resultType) {
            Token head = current();
            if (take("success") || take("failure")) {
                boolean ok = head.text().equals("success");
                expect("(");
                Expression inner = expression(scope);
                Type expected = ok ? resultType.success() : resultType.failure();
                requireType(inner.first(), inner, expected, (ok ? "success" : "failure")
                        + " value does not match expected type " + expected.spelling() + ".");
                Token closing = current();
                expect(")");
                return new ResultLiteral(head, ok, inner, resultType, closing);
            }
        }
        if (declared instanceof OptionalType optionalType) {
            Token head = current();
            if (take("present")) {
                expect("(");
                Expression inner = expression(scope);
                requireType(inner.first(), inner, optionalType.element(),
                        "present value does not match expected type " + optionalType.element().spelling() + ".");
                Token closing = current();
                expect(")");
                return new OptionalLiteral(head, inner, optionalType, closing);
            }
            if (take("absent")) {
                return new OptionalLiteral(head, null, optionalType, head);
            }
        }
        return expression(scope);
    }

    private FunctionBranch functionBranch(Map<String, Property> scope, int depth, Set<String> arrays, Type result) {
        if (depth >= 32) throw new SourceError(current(), "JGL112", "Use at most 32 nested blocks.");
        Token start = current();
        Expression condition = expression(scope);
        requireType(start, condition, Scalar.BOOLEAN, "An if condition must be Boolean.");
        endLine();
        open();
        FunctionBody yes = functionBlock(new HashMap<>(scope), depth + 1, new HashSet<>(arrays), result);
        close();
        expect("else");
        FunctionBody no;
        if (take("if")) {
            no = new FunctionBody(List.of(), functionBranch(new HashMap<>(scope), depth + 1, new HashSet<>(arrays), result));
        } else {
            endLine();
            open();
            no = functionBlock(new HashMap<>(scope), depth + 1, new HashSet<>(arrays), result);
            close();
        }
        return new FunctionBranch(condition, yes, no);
    }

    private static Token bodyEnd(FunctionBody body) {
        return switch (body.result()) {
            case FunctionReturn ret -> ret.value().last();
            case FunctionBranch branch -> bodyEnd(branch.no());
        };
    }

    private Expression initializer(Map<String, Property> scope, Type declared) {
        if (declared instanceof ListType list && current().text().equals("[")) {
            return array(scope, list);
        }
        Expression value = resultValueOrExpression(scope, declared);
        requireType(value.first(), value, declared, "Value does not match its declared type " + declared.spelling() + ".");
        return value;
    }

    Token previousLineEnd() {
        int index = position - 1;
        while (isLayout(tokens.get(index))) index--;
        return tokens.get(index);
    }

    private static boolean isLayout(Token token) {
        return switch (token.kind()) {
            case NEWLINE, INDENT, DEDENT -> true;
            default -> false;
        };
    }

    Token current() {
        return tokens.get(position);
    }

    Endpoint endpoint(Map<Route, Token> routes, Map<String, Shape> shapes) {
        // Linking can be repeated after collecting additional declarations.
        return new Parser(this).readEndpoint(routes, shapes);
    }

    private Endpoint readEndpoint(Map<Route, Token> routes, Map<String, Shape> shapes) {
        try {
            method = Program.Method.valueOf(current().text());
        } catch (IllegalArgumentException invalid) {
            throw syntax("Expected GET, POST, PUT, PATCH or DELETE.");
        }
        position++;
        Token path = current();
        String relative = string();
        String prefix = resource == null ? ""
                : "/" + (section == null || section.isEmpty() ? "" : section + "/")
                + ResourceNames.directory(ResourceNames.stem(resource));
        Route route = Route.parse(method, path, relative, prefix);
        Token returns = null;
        Shape responseType = null;
        if (take("returns")) {
            if (!at(Kind.NAME)) throw new SourceError(current(), "JGL001", "Expected a response type.",
                    List.copyOf(symbols.visibleTypes(shapes, current().file())));
            returns = newName(Map.of());
            responseType = symbols.responseType(returns, shapes);
        }
        for (var earlier : routes.entrySet()) {
            if (route.overlaps(earlier.getKey())) {
                throw new SourceError(path, "JGL103", "This route overlaps the " + method + " endpoint at "
                        + earlier.getValue().location() + ".");
            }
        }
        routes.put(route, path);
        endLine();
        open();
        return endpointBody(route, path, returns, responseType);
    }

    private Type type() {
        return type(0);
    }

    private Type type(int depth) {
        Token start = current();
        checkDepth(start, depth);
        if (take("List")) {
            expect("of");
            return new ListType(type(depth + 1));
        }
        if (current().text().equals("Result") && position + 1 < tokens.size() && tokens.get(position + 1).text().equals("of")) {
            position += 2;
            Type ok = type(depth + 1);
            expect("or");
            Type err = type(depth + 1);
            return new ResultType(ok, err);
        }
        if (current().text().equals("Optional") && position + 1 < tokens.size() && tokens.get(position + 1).text().equals("of")) {
            position += 2;
            return new OptionalType(type(depth + 1));
        }
        if (!take("{")) return scalar();
        var fields = new LinkedHashMap<String, Type>();
        if (!take("}")) {
            do {
                Token key = current();
                String name = string();
                if (fields.containsKey(name)) throw new SourceError(key, "JGL106", "Duplicate object field.");
                expect(":");
                fields.put(name, type(depth + 1));
            } while (take(","));
            expect("}");
        }
        return objectType(start, fields);
    }

    private Scalar scalar() {
        Scalar type = switch (current().text()) {
            case "Text" -> Scalar.TEXT;
            case "Number" -> Scalar.INTEGER;
            case "Boolean" -> Scalar.BOOLEAN;
            case "Email" -> Scalar.EMAIL;
            case "URL" -> Scalar.URL;
            case "Timestamp" -> Scalar.TIMESTAMP;
            case "Decimal" -> Scalar.DECIMAL;
            default -> throw syntax("Expected Text, Number, Boolean, Email, URL, Timestamp or Decimal.");
        };
        position++;
        return type;
    }

    private Endpoint endpointBody(Route route, Token path, Token returns, Shape responseType) {
        String access = "authenticated";
        if (take("allow")) {
            access = accessRule();
            endLine();
        }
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
            } else if (take("body")) {
                if (method == Program.Method.GET) throw new SourceError(name, "JGL105", "GET cannot accept a body.");
                source = Source.BODY;
            } else {
                expect("query");
                source = Source.QUERY;
            }
            if (source != Source.BODY && !(type instanceof Scalar)) {
                throw new SourceError(name, "JGL105", "Path and query inputs require a scalar type.");
            }
            inputs.add(new Binding(name, type, source));
            scope.put(name.text(), new Property(name, type));
            endLine();
        }
        if (!missing.isEmpty()) {
            throw new SourceError(errorSite(), "JGL105", "Declare the path input {" + missing.getFirst() + "}.");
        }
        Block block = block(scope, 0, new HashSet<>());
        Token end = previousLineEnd();
        Token boundary = close();
        return new Endpoint(route, List.copyOf(inputs), block, path, returns, responseType, end, boundary, null, access);
    }

    private List<Statement> statements(Map<String, Property> scope, int depth, Set<String> arrays) {
        if (depth > 32) throw syntax("Use at most 32 nested conditions and loops.");
        var statements = new ArrayList<Statement>();
        while (true) {
            if (take("let")) {
                Token name = newName(scope);
                expect("as");
                var declaration = new Property(name, type());
                expect("be");
                Expression value = initializer(scope, declaration.type());
                statements.add(new Local(declaration, value));
                scope.put(name.text(), declaration);
                if (declaration.type() instanceof ListType) arrays.add(name.text());
                endLine();
            } else if (take("for")) {
                statements.add(loop(scope, depth, arrays));
            } else {
                return List.copyOf(statements);
            }
        }
    }

    private Loop loop(Map<String, Property> scope, int depth, Set<String> arrays) {
        expect("each");
        Token name = newName(scope);
        expect("in");
        Expression source = expression(scope);
        if (!(source.type() instanceof ListType list)) {
            throw new SourceError(source.first(), "JGL109", "The source of a for each loop must be a list.");
        }
        endLine();
        open();
        var item = new Property(name, list.element());
        var inner = new HashMap<>(scope);
        inner.put(name.text(), item);
        var statements = statements(inner, depth + 1, new HashSet<>());
        expect("add");
        Expression value = expression(inner);
        expect("to");
        Token target = newName(Map.of());
        Property destination = scope.get(target.text());
        if (destination == null) throw SourceError.unknown(target, arrays);
        if (!arrays.contains(target.text()) || !(destination.type() instanceof ListType output)) {
            throw new SourceError(target, "JGL109", "Declare a local list with let before this loop.");
        }
        requireType(value.first(), value, output.element(), "Expected " + output.element().spelling()
                + " for list '" + target.text() + "'.");
        endLine();
        return new Loop(item, source, statements, value, target, destination, target, close());
    }

    private Block block(Map<String, Property> scope, int depth, Set<String> arrays) {
        var statements = statements(scope, depth, arrays);
        Result result;
        if (take("if")) {
            result = branch(scope, depth, arrays);
        } else if (take("match")) {
            result = match(scope, depth, arrays);
        } else if (take("return")) {
            result = response(scope);
        } else {
            throw syntax("Expected let, for each, if, match or return.");
        }
        return new Block(statements, result, current());
    }

    private Branch branch(Map<String, Property> scope, int depth, Set<String> arrays) {
        if (depth >= 32) throw new SourceError(current(), "JGL112", "Use at most 32 nested blocks.");
        Token start = current();
        Expression condition = expression(scope);
        requireType(start, condition, Scalar.BOOLEAN, "An if condition must be Boolean.");
        endLine();
        open();
        Block yes = block(new HashMap<>(scope), depth + 1, new HashSet<>(arrays));
        close();
        expect("else");
        Block no;
        if (take("if")) {
            no = new Block(List.of(), branch(new HashMap<>(scope), depth + 1, new HashSet<>(arrays)), current());
        } else {
            endLine();
            open();
            no = block(new HashMap<>(scope), depth + 1, new HashSet<>(arrays));
            close();
        }
        return new Branch(condition, yes, no);
    }

    private Match match(Map<String, Property> scope, int depth, Set<String> arrays) {
        Token name = newName(Map.of());
        if (scope.containsKey(name.text())) throw new SourceError(name, "JGL115", "Expected a fallible call.");
        var function = symbols.resolve(name, scope.keySet());
        boolean isResult = function.type() instanceof ResultType;
        boolean isOptional = function.type() instanceof OptionalType;
        if (!function.fallible() && !isResult && !isOptional) {
            throw new SourceError(name, "JGL115", "Expected a call with declared failures, Result or Optional return type.");
        }
        var call = call(name, function, scope);
        endLine();
        open();
        var remaining = new LinkedHashSet<String>();
        if (isOptional) {
            remaining.add("present");
            remaining.add("absent");
        } else {
            remaining.add("success");
            if (isResult) {
                remaining.add("failure");
            } else {
                remaining.addAll(((JavaBinding) function.value()).failures().values());
            }
        }
        var arms = new LinkedHashMap<String, Block>();
        Property payload = null;
        Property failurePayload = null;
        while (take("on")) {
            Token variant = current();
            if (!remaining.remove(variant.text())) {
                throw new SourceError(variant, "JGL115", "Duplicate or unknown match case '" + variant.text() + "'.");
            }
            position++;
            var inner = new HashMap<>(scope);
            if (isOptional && variant.text().equals("present")) {
                Token binding = newName(scope);
                payload = new Property(binding, ((OptionalType) function.type()).element());
                inner.put(binding.text(), payload);
            } else if (!isOptional && variant.text().equals("success")) {
                Token binding = newName(scope);
                Type okType = isResult ? ((ResultType) function.type()).success() : function.type();
                payload = new Property(binding, okType);
                inner.put(binding.text(), payload);
            } else if (isResult && variant.text().equals("failure")) {
                Token binding = newName(scope);
                Type errType = ((ResultType) function.type()).failure();
                failurePayload = new Property(binding, errType);
                inner.put(binding.text(), failurePayload);
            }
            endLine();
            open();
            arms.put(variant.text(), block(inner, depth + 1, new HashSet<>(arrays)));
            close();
        }
        if (!remaining.isEmpty()) {
            throw new SourceError(name, "JGL115", "Missing match cases for '" + name.text() + "': "
                    + String.join(", ", remaining) + ".");
        }
        close();
        return new Match(call, java.util.Collections.unmodifiableMap(arms), payload, failurePayload);
    }

    private Return response(Map<String, Property> scope) {
        List<Field> fields = fields(scope);
        Token closingBrace = tokens.get(position - 1);
        expect("with");
        Token code = current();
        if (take("204")) {
            if (!fields.isEmpty()) throw syntax("Use return {} with 204 for a bodyless response.");
        } else if (take("201")) {
            if (method != Program.Method.POST && method != Program.Method.PUT) {
                throw syntax("Use 201 only for POST or PUT.");
            }
        } else if (!take("200") && !take("400") && !take("404") && !take("409")) {
            throw syntax("Expected status 200, 201, 204, 400, 404 or 409.");
        }
        endLine();
        return new Return(fields, closingBrace, code);
    }

    private List<Field> fields(Map<String, Property> scope) {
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
        return List.copyOf(fields);
    }

    private Expression expression(Map<String, Property> scope) {
        return orExpr(scope);
    }

    private Expression orExpr(Map<String, Property> scope) {
        Expression left = andExpr(scope);
        while (current().kind() == Kind.KEYWORD && current().text().equals("or")) {
            Token operator = current();
            position++;
            requireType(left.first(), left, Scalar.BOOLEAN, "Use or only between Boolean values.");
            Token rightStart = current();
            Expression right = andExpr(scope);
            requireType(rightStart, right, Scalar.BOOLEAN, "Use or only between Boolean values.");
            left = new Logical(left, LogicalOperator.OR, right);
        }
        return left;
    }

    private Expression andExpr(Map<String, Property> scope) {
        Expression left = notExpr(scope);
        while (current().kind() == Kind.KEYWORD && current().text().equals("and")) {
            Token operator = current();
            position++;
            requireType(left.first(), left, Scalar.BOOLEAN, "Use and only between Boolean values.");
            Token rightStart = current();
            Expression right = notExpr(scope);
            requireType(rightStart, right, Scalar.BOOLEAN, "Use and only between Boolean values.");
            left = new Logical(left, LogicalOperator.AND, right);
        }
        return left;
    }

    private Expression notExpr(Map<String, Property> scope) {
        if (current().kind() == Kind.KEYWORD && current().text().equals("not")) {
            Token operator = current();
            position++;
            Token operandStart = current();
            Expression operand = notExpr(scope);
            requireType(operandStart, operand, Scalar.BOOLEAN, "Use not only before a Boolean value.");
            return new Not(operator, operand);
        }
        return comparison(scope);
    }

    private Expression comparison(Map<String, Property> scope) {
        Expression left = additive(scope);
        Token operator = current();
        if (!take("is")) {
            return left;
        }
        Operator op = Operator.EQUAL;
        if (take("not")) {
            op = Operator.NOT_EQUAL;
        } else if (take("less") || take("greater")) {
            boolean less = tokens.get(position - 1).text().equals("less");
            expect("than");
            if (take("or")) {
                if (!current().text().equals("equal")) {
                    throw syntax("Expected equal after or in comparison.");
                }
                position++;
                expect("to");
                op = less ? Operator.LESS_OR_EQUAL : Operator.GREATER_OR_EQUAL;
            } else {
                op = less ? Operator.LESS : Operator.GREATER;
            }
            requireType(operator, left, Scalar.INTEGER, "Ordered comparisons require Number operands.");
        }
        Expression right = additive(scope);
        if (!left.type().equals(right.type())) {
            throw new SourceError(operator, "JGL109", "Compare values of the same type.");
        }
        return new Comparison(left, op, right);
    }

    private Expression additive(Map<String, Property> scope) {
        Expression left = multiplicative(scope);
        while (current().kind() == Kind.KEYWORD && (current().text().equals("plus") || current().text().equals("minus"))) {
            Token opToken = current();
            MathOperator op = opToken.text().equals("plus") ? MathOperator.PLUS : MathOperator.MINUS;
            position++;
            requireType(left.first(), left, Scalar.INTEGER, "Use " + opToken.text() + " only between Number values.");
            Token rightStart = current();
            Expression right = multiplicative(scope);
            requireType(rightStart, right, Scalar.INTEGER, "Use " + opToken.text() + " only between Number values.");
            left = new Arithmetic(left, op, right);
        }
        return left;
    }

    private Expression multiplicative(Map<String, Property> scope) {
        Expression left = joined(scope);
        while (current().kind() == Kind.KEYWORD && (current().text().equals("times") || current().text().equals("divided"))) {
            Token opToken = current();
            MathOperator op;
            if (opToken.text().equals("times")) {
                position++;
                op = MathOperator.TIMES;
            } else {
                position++;
                expect("by");
                op = MathOperator.DIVIDED_BY;
            }
            requireType(left.first(), left, Scalar.INTEGER, "Arithmetic requires Number values.");
            Token rightStart = current();
            Expression right = joined(scope);
            requireType(rightStart, right, Scalar.INTEGER, "Arithmetic requires Number values.");
            left = new Arithmetic(left, op, right);
        }
        return left;
    }

    private Expression joined(Map<String, Property> scope) {
        Token start = current();
        Expression first = atom(scope);
        if (!take("+")) {
            return first;
        }
        var parts = new ArrayList<Expression>();
        String message = "Use + only between Text values.";
        requireType(start, first, Scalar.TEXT, message);
        parts.add(first);
        do {
            Token part = current();
            Expression next = atom(scope);
            requireType(part, next, Scalar.TEXT, message);
            parts.add(next);
        } while (take("+"));
        return new Join(List.copyOf(parts));
    }

    private static void checkDepth(Token token, int depth) {
        if (depth > 16) throw new SourceError(token, "JGL112", "Use at most 16 nested arrays or objects.");
    }

    private static ObjectType objectType(Token start, Map<String, Type> fields) {
        int depth = 1;
        for (Type type : fields.values()) depth = Math.max(depth, 1 + type.depth());
        checkDepth(start, depth);
        return new ObjectType(java.util.Collections.unmodifiableMap(fields), depth);
    }

    private ArrayLiteral array(Map<String, Property> scope, ListType declared) {
        Token start = current();
        expect("[");
        var elements = new ArrayList<Expression>();
        if (!take("]")) {
            do {
                elements.add(expression(scope));
            } while (take(","));
            expect("]");
        }
        if (declared == null) {
            if (!take("as")) throw syntax("Declare the array type with 'as List of', for example '[] as List of Text'.");
            Token annotation = current();
            if (!(type() instanceof ListType list)) {
                throw new SourceError(annotation, "JGL109", "Expected a list type.");
            }
            declared = list;
        }
        for (var element : elements) {
            if (!declared.element().equals(element.type())) {
                throw new SourceError(element.first(), "JGL109", "Expected " + declared.element().spelling()
                        + " in " + declared.spelling() + ".");
            }
        }
        return new ArrayLiteral(start, List.copyOf(elements), declared, tokens.get(position - 1));
    }

    private ObjectLiteral object(Map<String, Property> scope, Token start) {
        var fields = fields(scope);
        var types = new LinkedHashMap<String, Type>();
        for (var field : fields) types.put(field.name(), field.expression().type());
        return new ObjectLiteral(start, fields, objectType(start, types), tokens.get(position - 1));
    }

    private Expression atom(Map<String, Property> scope) {
        Token token = current();
        if (token.text().equals("(")) {
            position++;
            Expression inner = expression(scope);
            Token closing = current();
            expect(")");
            return new Grouped(token, inner, closing);
        }
        if (token.text().equals("[") || token.text().equals("{")) {
            symbols.enter(token);
            try {
                return token.text().equals("[") ? array(scope, null) : object(scope, token);
            } finally {
                symbols.leave();
            }
        }
        return switch (token.kind()) {
            case STRING -> new Literal(token, Scalar.TEXT, string());
            case BOOLEAN -> {
                position++;
                yield new Literal(token, Scalar.BOOLEAN, Boolean.parseBoolean(token.text()));
            }
            case INTEGER -> {
                position++;
                try {
                    yield new Literal(token, Scalar.INTEGER, Long.parseLong(token.text()));
                } catch (NumberFormatException e) {
                    throw new SourceError(token, "JGL107", "Number is outside the signed 64-bit range.");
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
                if (definition.fallible()) {
                    throw new SourceError(token, "JGL115", "Use match to handle failures from '" + token.text() + "'.");
                }
                usesJava |= definition.usesJava();
                yield call(token, definition, scope);
            }
            default -> throw new SourceError(current(), "JGL001", "Expected a value or a declared name.",
                    List.copyOf(symbols.visible(scope.keySet(), token.file())));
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
        if (!expected.equals(value.type())) {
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

    private void open() {
        if (!at(Kind.INDENT)) throw syntax("Expected an indented block.");
        position++;
    }

    /** Returns the DEDENT that closes the block, which is placed at the next token or after the last line. */
    private Token close() {
        Token boundary = current();
        if (!at(Kind.DEDENT)) throw syntax("Expected the end of this block.");
        position++;
        return boundary;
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
        return new SourceError(errorSite(), "JGL001", message);
    }

    /** A DEDENT sits at the next declaration, so report a block that ends too early at its own last token. */
    private Token errorSite() {
        return at(Kind.DEDENT) ? previousLineEnd() : current();
    }
}
