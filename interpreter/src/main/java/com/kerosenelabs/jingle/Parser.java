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

    /**
     * Creates a parser using this class's {@link ClassLoader} and no external response shapes.
     *
     * @param file    source key or file path (may be {@code null})
     * @param source  Jingle source text
     * @param symbols shared symbol table for this compilation scope
     */
    Parser(String file, String source, Symbols symbols) {
        this(file, source, symbols, Parser.class.getClassLoader());
    }

    /**
     * Creates a parser using the given class loader and no external response shapes.
     *
     * @param file      source key or file path (may be {@code null})
     * @param source    Jingle source text
     * @param symbols   shared symbol table for this compilation scope
     * @param libraries class loader used to resolve {@code import java} bindings
     */
    Parser(String file, String source, Symbols symbols, ClassLoader libraries) {
        this(file, source, symbols, libraries, Map.of());
    }

    /**
     * Creates a parser over the layout-processed token stream for {@code source}.
     *
     * @param file      source key or file path (may be {@code null})
     * @param source    Jingle source text
     * @param symbols   shared symbol table for this compilation scope
     * @param libraries class loader used to resolve {@code import java} bindings
     * @param shapes    project-wide declared {@code type} and {@code choice} shapes
     */
    Parser(String file, String source, Symbols symbols, ClassLoader libraries, Map<String, Shape> shapes) {
        this.libraries = libraries;
        this.shapes = shapes == null ? Map.of() : shapes;
        tokens = Layout.of(source, file);
        this.symbols = symbols;
    }

    /**
     * Copies a parser's token stream, cursor position, and context metadata so deferred bodies and
     * endpoints can be parsed independently without mutating the parent cursor.
     *
     * @param source parser to snapshot
     */
    private Parser(Parser source) {
        tokens = source.tokens;
        position = source.position;
        symbols = source.symbols;
        libraries = source.libraries;
        shapes = source.shapes;
        resource = source.resource;
        section = source.section;
    }

    /**
     * Sets an optional nested directory section prefix (e.g. {@code "sales"}) prepended to generated
     * resource route templates.
     *
     * @param section nested section prefix, or {@code null}/blank for top-level resources
     */
    void section(String section) {
        this.section = (section == null || section.isBlank()) ? null : section;
    }

    /**
     * Parses a standalone {@code type} or {@code choice} declaration file, enforcing exactly one
     * PascalCase declaration and no imports.
     *
     * @return parsed {@link Shape}
     * @throws SourceError with {@code JGL203} or {@code JGL001} if malformed
     */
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

    /**
     * Looks past leading file imports without advancing this parser to check whether the source
     * begins a {@code resource}, {@code web resource}, or {@code persistent resource} declaration.
     *
     * @return {@code true} if the source declares a resource
     */
    boolean startsResource() {
        var ahead = new Parser(this);
        ahead.blankLines();
        while (ahead.atImport()) ahead.skipLine();
        String first = ahead.current().text();
        return first.equals("resource") || first.equals("web") || first.equals("persistent");
    }

    /**
     * Returns {@code true} when the cursor sits at a Jingle file import (distinguished from
     * {@code import java} declarations).
     *
     * @return {@code true} at a file {@code import} statement
     */
    private boolean atImport() {
        return current().text().equals("import") && !tokens.get(position + 1).text().equals("java");
    }

    /**
     * Throws a {@code JGL001} syntax error if the cursor is positioned at a file {@code import}.
     *
     * @param message diagnostic message
     * @throws SourceError if at a file import
     */
    private void rejectImport(String message) {
        if (atImport()) throw syntax(message);
    }

    /**
     * Parses all leading single-name file {@code import Name from "path"} statements and queues
     * them in {@link #symbols}.
     */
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

    /**
     * Parses a resource definition file header, optional persistent schema, nested declarations, and
     * queues endpoint parsers into {@code endpoints}.
     *
     * @param endpoints collector receiving a snapshotted parser at each endpoint declaration
     * @return resource name token
     * @throws SourceError on invalid resource names, missing endpoints in non-persistent resources, or trailing tokens
     */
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

    /**
     * Returns the parsed persistent schema declaration for this resource, or {@code null} if not persistent.
     *
     * @return persistent declaration, or {@code null}
     */
    Persistence.Declaration persistence() { return persistence; }

    private final AccessParser accessParser = new AccessParser(this);
    private final ModelParser modelParser = new ModelParser(this, accessParser);

    /**
     * Delegates parsing of a persistent resource's {@code has} fields and {@code access} block to
     * {@link ModelParser}.
     *
     * @param resourceName resource name token
     * @return parsed persistence declaration
     */
    private Persistence.Declaration persistentModel(Token resourceName) {
        return modelParser.parse(resourceName, web, shapes, section);
    }

    /**
     * Returns {@code true} if the parsed resource was marked with {@code web}.
     *
     * @return whether the resource is exposed in the web console
     */
    boolean web() {
        return web;
    }

    /**
     * Asserts that a reserved supporting file contains only blank lines and EOF.
     *
     * @throws SourceError with {@code JGL202} if any declaration or token is present
     */
    void requireEmpty() {
        blankLines();
        if (!at(Kind.EOF)) throw new SourceError(current(), "JGL202",
                "This supporting file is reserved. Put helper declarations in service.jgl or lib/.");
    }

    /**
     * Parses a resource helper file ({@code service.jgl} or {@code lib/*.jgl}), rejecting any
     * endpoint declarations.
     *
     * @throws SourceError with {@code JGL202} if an endpoint is declared inside a helper file
     */
    void helpers() {
        var endpoints = new ArrayList<Parser>();
        source(endpoints);
        if (!endpoints.isEmpty()) throw new SourceError(endpoints.getFirst().current(), "JGL202",
                "Declare endpoints in the resource definition.");
    }

    /**
     * Parses a complete file of leading imports and top-level declarations without an enclosing
     * {@code resource} block.
     *
     * @param endpoints collector receiving snapshotted parsers for any endpoint declarations
     */
    void source(List<Parser> endpoints) {
        imports();
        declarations(endpoints);
    }

    /**
     * Indexes top-level declarations (endpoints, Java imports, scheduled jobs, functions, and shared
     * constants), saving cursor snapshots so bodies are resolved after all files are discovered.
     *
     * @param endpoints collector for snapshotted endpoint parsers
     */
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

    /**
     * Parses an {@code every ...} or {@code schedule "cron"} background job declaration and queues
     * it in {@link #symbols}.
     *
     * @throws SourceError with {@code JGL220} on invalid intervals, times, cron expressions, or missing {@code run} target
     */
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

    /**
     * Parses zero or more {@code accepts <name> as <type>} parameter declarations into {@code parameters}.
     *
     * @param parameters ordered map collecting declared parameters
     */
    private void readParameters(Map<String, Property> parameters) {
        while (take("accepts")) {
            Token parameter = newName(parameters);
            expect("as");
            parameters.put(parameter.text(), new Property(parameter, type()));
            endLine();
        }
    }

    /**
     * Parses an {@code import java "class.method" as name} binding, links it via {@link JavaBinding},
     * and registers it immediately in {@link #symbols}.
     *
     * @throws SourceError with {@code JGL114} if the Java target or failure mappings are invalid
     */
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

    /**
     * Skips over an already-opened indented block until its matching closing {@code DEDENT} is consumed.
     */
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

    /** Advances past the remainder of the current logical line and any trailing blank lines. */
    private void skipLine() {
        while (!at(Kind.NEWLINE) && !at(Kind.EOF)) position++;
        endLine();
    }

    /**
     * Parses and type-checks a deferred function body or shared constant initializer.
     *
     * @param name       declaration name token
     * @param parameters declared parameters (empty for shared constants)
     * @param function   {@code true} for a function, {@code false} for a shared constant
     * @param result     declared return or value type
     * @return checked {@link Definition}
     * @throws SourceError with {@code JGL114} if a shared constant calls Java
     */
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

    /**
     * Parses a function body consisting of statements followed by either {@code return} or {@code if / else}.
     *
     * @param scope  visible local bindings and parameters
     * @param depth  current nesting depth
     * @param arrays names of local list variables eligible for {@code add ... to}
     * @param result declared return type enforced on every branch
     * @return parsed {@link FunctionBody}
     */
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

    /**
     * Parses a {@code success(...)}/{@code failure(...)} literal when expecting a {@link ResultType},
     * a {@code present(...)}/{@code absent} literal when expecting an {@link OptionalType}, or a
     * general expression otherwise.
     *
     * @param scope    visible local bindings
     * @param declared expected type guiding constructor resolution
     * @return parsed expression
     */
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

    /**
     * Parses an {@code if / else [if]} branch inside a function body, enforcing a Boolean condition
     * and maximum nesting depth of 32.
     *
     * @param scope  visible local bindings
     * @param depth  current nesting depth
     * @param arrays names of local list variables in scope
     * @param result declared return type enforced on both branches
     * @return parsed {@link FunctionBranch}
     */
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

    /**
     * Returns the last real source token of a {@link FunctionBody}.
     *
     * @param body function body
     * @return trailing token
     */
    private static Token bodyEnd(FunctionBody body) {
        return switch (body.result()) {
            case FunctionReturn ret -> ret.value().last();
            case FunctionBranch branch -> bodyEnd(branch.no());
        };
    }

    /**
     * Parses a variable or constant initializer matching {@code declared}, allowing untyped array
     * literals {@code [...]} when {@code declared} is a {@link ListType}.
     *
     * @param scope    visible local bindings
     * @param declared declared target type
     * @return checked initializer expression
     */
    private Expression initializer(Map<String, Property> scope, Type declared) {
        if (declared instanceof ListType list && current().text().equals("[")) {
            return array(scope, list);
        }
        Expression value = resultValueOrExpression(scope, declared);
        requireType(value.first(), value, declared, "Value does not match its declared type " + declared.spelling() + ".");
        return value;
    }

    /**
     * Walks backward from the cursor to find the last non-layout token on the preceding line.
     *
     * @return last real token before the current position
     */
    Token previousLineEnd() {
        int index = position - 1;
        while (isLayout(tokens.get(index))) index--;
        return tokens.get(index);
    }

    /**
     * Returns {@code true} if {@code token} is a {@code NEWLINE}, {@code INDENT}, or {@code DEDENT} marker.
     *
     * @param token token to inspect
     * @return {@code true} for layout tokens
     */
    private static boolean isLayout(Token token) {
        return switch (token.kind()) {
            case NEWLINE, INDENT, DEDENT -> true;
            default -> false;
        };
    }

    /**
     * Returns the token at the current cursor position without advancing.
     *
     * @return current token
     */
    Token current() {
        return tokens.get(position);
    }

    /**
     * Parses an endpoint using a snapshot parser so linking can be repeated after collecting
     * additional declarations.
     *
     * @param routes existing route table updated to detect overlapping endpoints
     * @param shapes project-wide declared shapes
     * @return checked {@link Endpoint}
     */
    Endpoint endpoint(Map<Route, Token> routes, Map<String, Shape> shapes) {
        // Linking can be repeated after collecting additional declarations.
        return new Parser(this).readEndpoint(routes, shapes);
    }

    /**
     * Parses an endpoint header (HTTP method, route template, optional response type), validates
     * route non-overlap, and parses its body.
     *
     * @param routes existing route table updated with the new route
     * @param shapes project-wide declared shapes
     * @return checked {@link Endpoint}
     * @throws SourceError with {@code JGL001}, {@code JGL103}, or {@code JGL203} on invalid endpoint headers
     */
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

    /**
     * Parses a Jingle type expression starting at nesting depth 0.
     *
     * @return parsed {@link Type}
     */
    private Type type() {
        return type(0);
    }

    /**
     * Parses a scalar, {@code List of}, {@code Result of ... or ...}, {@code Optional of}, or
     * structural object type, enforcing a maximum nesting depth of 16.
     *
     * @param depth current type nesting depth
     * @return parsed {@link Type}
     * @throws SourceError with {@code JGL106} or {@code JGL112} on duplicate fields or excessive nesting
     */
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

    /**
     * Parses a built-in scalar type keyword ({@code Text}, {@code Number}, {@code Boolean},
     * {@code Email}, {@code URL}, {@code Timestamp}, or {@code Decimal}).
     *
     * @return matching {@link Scalar}
     * @throws SourceError with {@code JGL001} if the token is not a scalar type name
     */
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

    /**
     * Parses an endpoint body: optional {@code allow} directive, {@code accepts} input bindings,
     * and the terminal control-flow/return block.
     *
     * @param route        parsed route template
     * @param path         route string token
     * @param returns      response type token, or {@code null}
     * @param responseType resolved response shape, or {@code null}
     * @return checked {@link Endpoint}
     * @throws SourceError with {@code JGL105} on missing or invalid path/query/body bindings
     */
    private Endpoint endpointBody(Route route, Token path, Token returns, Shape responseType) {
        String access = accessParser.parseEndpointAllow();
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

    /**
     * Parses zero or more consecutive {@code let} bindings and {@code for each} loops.
     *
     * @param scope  mutable local scope updated with new bindings
     * @param depth  current nesting depth (max 32)
     * @param arrays mutable set tracking local list variables eligible for appending
     * @return immutable list of parsed statements
     */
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

    /**
     * Parses a {@code for each item in source ... add expr to target} list comprehension loop.
     *
     * @param scope  outer local scope containing {@code target}
     * @param depth  current nesting depth
     * @param arrays names of local list variables declared in {@code scope}
     * @return parsed {@link Loop}
     * @throws SourceError with {@code JGL109} if {@code source} or {@code target} is not a compatible list
     */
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

    /**
     * Parses an endpoint block consisting of statements followed by {@code if}, {@code match}, or {@code return}.
     *
     * @param scope  visible local bindings
     * @param depth  current nesting depth
     * @param arrays names of local list variables in scope
     * @return parsed {@link Block}
     */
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

    /**
     * Parses an {@code if / else [if]} branch inside an endpoint block.
     *
     * @param scope  visible local bindings
     * @param depth  current nesting depth (max 32)
     * @param arrays names of local list variables in scope
     * @return parsed {@link Branch}
     */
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

    /**
     * Parses an exhaustive {@code match call(...) on ...} block over a fallible Java binding,
     * {@code Result}, or {@code Optional} function call.
     *
     * @param scope  visible local bindings
     * @param depth  current nesting depth
     * @param arrays names of local list variables in scope
     * @return parsed {@link Match}
     * @throws SourceError with {@code JGL115} on non-fallible calls, duplicate/unknown arms, or missing arms
     */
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

    /**
     * Parses a {@code return { ... } with <status>} statement, enforcing allowed status codes and
     * bodyless {@code 204} / {@code POST|PUT}-only {@code 201} rules.
     *
     * @param scope visible local bindings
     * @return parsed {@link Return}
     */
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

    /**
     * Parses a brace-delimited JSON object field list, rejecting duplicate keys with {@code JGL106}.
     *
     * @param scope visible local bindings
     * @return immutable list of parsed fields
     */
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

    /**
     * Parses a full expression starting at the lowest precedence ({@code or}).
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
    private Expression expression(Map<String, Property> scope) {
        return orExpr(scope);
    }

    /**
     * Parses left-associative Boolean {@code or} expressions.
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses left-associative Boolean {@code and} expressions.
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses right-associative unary Boolean {@code not} expressions.
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses non-chaining equality and ordered relational comparisons ({@code is}, {@code is not},
     * {@code is less/greater than [or equal to]}).
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses left-associative integer {@code plus} and {@code minus} expressions.
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses left-associative integer {@code times} and {@code divided by} expressions.
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses flattened {@code Text} concatenation expressions joined by {@code +}.
     *
     * @param scope visible local bindings
     * @return parsed atom or {@link Join} expression
     */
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

    /**
     * Enforces the maximum nesting depth of 16 for arrays and objects.
     *
     * @param token source token used for diagnostics
     * @param depth nesting depth to check
     * @throws SourceError with {@code JGL112} if {@code depth > 16}
     */
    private static void checkDepth(Token token, int depth) {
        if (depth > 16) throw new SourceError(token, "JGL112", "Use at most 16 nested arrays or objects.");
    }

    /**
     * Constructs an immutable {@link ObjectType} after checking its structural nesting depth.
     *
     * @param start  opening brace or type token for diagnostics
     * @param fields field types keyed by field name
     * @return validated {@link ObjectType}
     */
    private static ObjectType objectType(Token start, Map<String, Type> fields) {
        int depth = 1;
        for (Type type : fields.values()) depth = Math.max(depth, 1 + type.depth());
        checkDepth(start, depth);
        return new ObjectType(java.util.Collections.unmodifiableMap(fields), depth);
    }

    /**
     * Parses an array literal {@code [...]}, requiring an explicit {@code as List of T} annotation
     * when {@code declared} is {@code null}, and type-checks every element.
     *
     * @param scope    visible local bindings
     * @param declared expected list type from context, or {@code null}
     * @return parsed {@link ArrayLiteral}
     */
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

    /**
     * Parses a brace-delimited object literal expression and derives its structural {@link ObjectType}.
     *
     * @param scope visible local bindings
     * @param start opening brace token
     * @return parsed {@link ObjectLiteral}
     */
    private ObjectLiteral object(Map<String, Property> scope, Token start) {
        var fields = fields(scope);
        var types = new LinkedHashMap<String, Type>();
        for (var field : fields) types.put(field.name(), field.expression().type());
        return new ObjectLiteral(start, fields, objectType(start, types), tokens.get(position - 1));
    }

    /**
     * Parses a primary expression atom: parenthesized group, array/object literal, scalar literal,
     * local variable, shared constant, or function call.
     *
     * @param scope visible local bindings
     * @return parsed expression
     */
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

    /**
     * Parses a parenthesized argument list for a resolved function call, attaching incomplete-call
     * metadata to any {@link SourceError} thrown mid-call.
     *
     * @param name     function identifier token
     * @param function resolved target definition
     * @param scope    visible local bindings
     * @return parsed {@link Call}
     * @throws SourceError with {@code JGL109} or {@code JGL113} on argument type or arity mismatch
     */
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

    /**
     * Asserts that {@code value.type()} equals {@code expected}.
     *
     * @param token    token used for error reporting
     * @param value    checked expression
     * @param expected required type
     * @param message  diagnostic message on mismatch
     * @throws SourceError with {@code JGL109} if types do not match
     */
    private void requireType(Token token, Expression value, Type expected, String message) {
        if (!expected.equals(value.type())) {
            throw new SourceError(token, "JGL109", message);
        }
    }

    /**
     * Consumes and JSON-decodes a double-quoted string literal token, rejecting unpaired UTF-16
     * surrogates and invalid escapes.
     *
     * @return decoded string value
     * @throws SourceError with {@code JGL002} on malformed JSON string escapes or unpaired surrogates
     */
    String string() {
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

    /** Consumes and returns the current token, advancing the cursor by one. */
    Token advance() {
        Token token = current();
        position++;
        return token;
    }

    /**
     * Requires the current token to be an unreserved identifier not yet present in {@code scope}.
     *
     * @param scope active symbol map checked for collisions
     * @return consumed identifier token
     * @throws SourceError with {@code JGL001} if reserved or {@code JGL110} if already declared
     */
    Token newName(Map<String, ?> scope) {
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

    /** Returns {@code true} if the current token has the given {@link Kind}. */
    boolean at(Kind kind) {
        return current().kind() == kind;
    }

    /**
     * Consumes the current token if its text exactly matches {@code text}.
     *
     * @param text expected token text
     * @return {@code true} if matched and consumed
     */
    boolean take(String text) {
        if (!current().text().equals(text)) {
            return false;
        }
        position++;
        return true;
    }

    /**
     * Requires the current token to match {@code text} and advances past it.
     *
     * @param text expected token text
     * @throws SourceError with {@code JGL001} if the token does not match
     */
    void expect(String text) {
        if (!take(text)) {
            throw syntax("Expected '" + text + "'.");
        }
    }

    /** Consumes the {@link Kind#INDENT} marker opening a nested block. */
    void open() {
        if (!at(Kind.INDENT)) throw syntax("Expected an indented block.");
        position++;
    }

    /** Returns the DEDENT that closes the block, which is placed at the next token or after the last line. */
    Token close() {
        Token boundary = current();
        if (!at(Kind.DEDENT)) throw syntax("Expected the end of this block.");
        position++;
        return boundary;
    }

    /** Asserts that the current logical line has ended and skips any following blank lines. */
    void endLine() {
        if (!at(Kind.NEWLINE) && !at(Kind.EOF)) {
            throw syntax("Expected the end of the line.");
        }
        blankLines();
    }

    /**
     * Consumes consecutive {@link Kind#NEWLINE} tokens following the end of a logical line.
     */
    private void blankLines() {
        while (at(Kind.NEWLINE)) {
            position++;
        }
    }

    /** Creates a {@code JGL001} syntax error anchored at {@link #errorSite()}. */
    SourceError syntax(String message) {
        return new SourceError(errorSite(), "JGL001", message);
    }

    /**
     * Returns the token to blame for a syntax error: {@link #previousLineEnd()} when at a
     * {@link Kind#DEDENT} (which sits at the next declaration), or {@link #current()} otherwise.
     *
     * @return diagnostic anchor token
     */
    private Token errorSite() {
        return at(Kind.DEDENT) ? previousLineEnd() : current();
    }
}
