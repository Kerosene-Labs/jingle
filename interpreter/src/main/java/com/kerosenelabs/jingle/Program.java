package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** A checked Jingle program. All evaluation state belongs to a single request. */
public final class Program {
    /** URL prefix where declared JSON API endpoints are mounted at runtime and in inspection output. */
    public static final String API_PREFIX = "/api";
    /** URL prefix reserved for the built-in web UI. */
    public static final String WEB_PREFIX = "/web";
    private static final String API_SEGMENT = "api";
    private static final int MAX_TEXT = 1_048_576;
    private static final int MAX_ITEMS = 10_000;
    /** Signals that runtime collection element or nesting limits were exceeded. */
    private static final class CollectionLimit extends RuntimeException {}
    /** Placeholder holding only UTF-16 length during compile-time shared-constant budget checks. */
    private record TextLength(int units) {}
    /** Signals that runtime generated text exceeded {@link #MAX_TEXT}. */
    private static final class TextLimit extends RuntimeException {}
    /** Signals that runtime call depth or step count exceeded safety limits. */
    private static final class CallLimit extends RuntimeException {}

    /** Runtime representation of a Jingle {@code Result of T or E} value. */
    sealed interface ResultValue {
        /**
         * Success variant wrapping the result payload.
         *
         * @param value success value
         */
        record Ok(Object value) implements ResultValue {}

        /**
         * Failure variant wrapping the error payload.
         *
         * @param value failure value
         */
        record Err(Object value) implements ResultValue {}
    }

    /** Runtime representation of a Jingle {@code Optional of T} value. */
    sealed interface OptionalValue {
        /**
         * Present variant wrapping a non-absent value.
         *
         * @param value wrapped value
         */
        record Present(Object value) implements OptionalValue {}

        /** Singleton marker representing an absent {@code Optional} value. */
        enum Absent implements OptionalValue { INSTANCE }
    }

    /**
     * Evaluated HTTP response status and immutable JSON object body.
     *
     * @param status HTTP status code
     * @param body   response JSON fields
     */
    public record Response(int status, Map<String, Object> body) {
        /** Copies and freezes {@code body} while preserving field order. */
        public Response {
            body = Collections.unmodifiableMap(new LinkedHashMap<>(body));
        }
    }

    /**
     * Evaluates a single request. {@code endpoint} is the declared template (such as
     * {@code GET /hello/{name}}), or {@code null} when no route matched. Runtime requests are mounted
     * under {@link #API_PREFIX}. {@code failure} is non-null only for runtime-generated error responses;
     * responses returned by Jingle source carry no failure.
     *
     * @param endpoint matched endpoint template, or {@code null}
     * @param failure  runtime failure code/field, or {@code null}
     * @param response evaluated HTTP response
     * @param allowed  permitted HTTP methods when status is {@code 405}
     */
    public record Outcome(String endpoint, Failure failure, Response response, List<Method> allowed) {
        /**
         * Creates an outcome without an {@code Allow} method list.
         *
         * @param endpoint matched endpoint template, or {@code null}
         * @param failure  runtime failure details, or {@code null}
         * @param response HTTP response
         */
        public Outcome(String endpoint, Failure failure, Response response) {
            this(endpoint, failure, response, List.of());
        }
    }

    /** HTTP methods supported by Jingle endpoints. */
    public enum Method { GET, POST, PUT, PATCH, DELETE }

    /**
     * Authenticated caller identity for access-rule enforcement and audit attribution.
     * Direct in-process/CLI calls use {@link #CLI}; HTTP requests pass {@link #ANONYMOUS} or an authenticated user.
     *
     * @param id           unique caller ID, or {@code null}
     * @param email        caller email address, or {@code null}
     * @param role         normalized lowercase role name, or {@code null}
     * @param bypassAccess {@code true} only for trusted internal/CLI invocations
     */
    public record Principal(String id, String email, String role, boolean bypassAccess) {
        /** Trusted principal used by direct in-process and CLI calls (bypasses HTTP access rules). */
        public static final Principal CLI = new Principal(null, null, null, true);
        /** Unauthenticated HTTP caller principal. */
        public static final Principal ANONYMOUS = new Principal(null, null, null, false);

        /**
         * Creates an HTTP caller principal with a normalized lowercase role name.
         *
         * @param id    unique caller ID, or {@code null}
         * @param email caller email address, or {@code null}
         * @param role  caller role name, or {@code null}
         */
        public Principal(String id, String email, String role) {
            this(id, email, role == null ? null : role.strip().toLowerCase(java.util.Locale.ROOT), false);
        }

        /**
         * Reports whether this principal represents an authenticated user (non-blank ID or email).
         *
         * @return {@code true} if authenticated
         */
        public boolean isAuthenticated() {
            return (id != null && !id.isBlank()) || (email != null && !email.isBlank());
        }

        /**
         * Returns the preferred audit actor string (email if present, otherwise ID).
         *
         * @return actor identifier, or {@code null} for unauthenticated/CLI principals
         */
        public String actor() {
            if (email != null && !email.isBlank()) return email;
            if (id != null && !id.isBlank()) return id;
            return null;
        }

        /**
         * Checks whether this principal satisfies a normalized endpoint or resource access rule.
         *
         * @param required normalized access rule ({@code "public"}, {@code "authenticated"}, or {@code "role:<name>"})
         * @return {@code true} if access is permitted
         */
        public boolean allows(String required) {
            if (bypassAccess || required == null || required.equals("public")) return true;
            if (!isAuthenticated()) return false;
            if (required.equals("authenticated")) return true;
            if (required.startsWith("role:")) {
                return required.substring("role:".length()).equals(role);
            }
            return false;
        }
    }

    /**
     * Normalized HTTP request input for {@link #evaluate(Input)}. {@code body} and {@code contentType}
     * are {@code null} when absent.
     *
     * @param method      HTTP method
     * @param target      raw request target starting with {@code /}
     * @param body        raw request body string, or {@code null}
     * @param contentType raw {@code Content-Type} header value, or {@code null}
     * @param principal   caller identity (defaults to {@link Principal#CLI} when {@code null})
     */
    public record Input(Method method, String target, String body, String contentType, Principal principal) {
        /** Defaults a {@code null} principal to {@link Principal#CLI}. */
        public Input {
            principal = principal == null ? Principal.CLI : principal;
        }

        /**
         * Creates a request input executed with {@link Principal#CLI}.
         *
         * @param method      HTTP method
         * @param target      raw request target starting with {@code /}
         * @param body        raw request body, or {@code null}
         * @param contentType raw {@code Content-Type} header, or {@code null}
         */
        public Input(Method method, String target, String body, String contentType) {
            this(method, target, body, contentType, Principal.CLI);
        }

        /**
         * Returns a copy of this input bound to {@code principal} (defaulting {@code null} to {@link Principal#ANONYMOUS}).
         *
         * @param principal caller identity for HTTP dispatch
         * @return updated input record
         */
        public Input withPrincipal(Principal principal) {
            return new Input(method, target, body, contentType, principal == null ? Principal.ANONYMOUS : principal);
        }
    }

    /**
     * Runtime failure code and, for input failures, the declared input name. Neither contains request values.
     *
     * @param code  machine-readable failure code
     * @param field declared input name for input failures, or {@code null}
     */
    public record Failure(String code, String field) {}

    final Ast tree;
    private final List<Endpoint> endpoints;
    private final Map<Endpoint, Storage.Model> storedEndpoints;
    private final List<Storage.Model> models;
    private final Storage storage;
    private volatile Map<Token, Object> constants;

    /**
     * Constructs a checked {@link Program} from linked scopes and project-wide shapes without storage.
     *
     * @param scopes checked resource or standalone scopes
     * @param shapes project-wide declared shapes
     */
    Program(List<Scope> scopes, Map<String, Shape> shapes) {
        this(new Ast(List.copyOf(scopes), Collections.unmodifiableMap(new LinkedHashMap<>(shapes))), null);
    }

    /**
     * Creates a copy of {@code tree} bound to {@code storage}, indexing endpoints and persistent
     * models and validating shared-constant evaluation budgets using text lengths only.
     *
     * @param tree    checked AST
     * @param storage backing storage implementation, or {@code null}
     */
    private Program(Ast tree, Storage storage) {
        this.tree = tree;
        this.storage = storage;
        endpoints = tree.scopes().stream().flatMap(s -> s.endpoints().stream()).toList();
        var models = new ArrayList<Storage.Model>();
        var mappings = new java.util.IdentityHashMap<Endpoint, Storage.Model>();
        for (var scope : tree.scopes()) {
            if (scope.persistence() == null) continue;
            var model = scope.persistence().model();
            models.add(model);
            for (var endpoint : scope.endpoints()) {
                if (endpoint.storage() != null) mappings.put(endpoint, model);
            }
        }
        this.models = List.copyOf(models);
        storedEndpoints = Collections.unmodifiableMap(mappings);
        // Check shared expansion with text lengths in place of generated strings.
        constants(true);
    }

    /**
     * Returns all persistent storage models declared in this program.
     *
     * @return immutable list of storage models
     */
    public List<Storage.Model> models() { return models; }

    /**
     * Returns all scheduled background jobs declared across the program's resources.
     *
     * @return immutable list of scheduled job metadata
     */
    public List<Inspection.Job> jobs() {
        var result = new ArrayList<Inspection.Job>();
        for (var scope : tree.scopes()) {
            String res = scope.resource() == null ? null : scope.resource().text();
            for (var job : scope.jobs()) {
                result.add(new Inspection.Job(res, job.schedule(), job.target().text(), new Inspection.Location(job.origin())));
            }
        }
        return List.copyOf(result);
    }

    /**
     * Executes a scheduled background job's zero-argument function and returns its evaluated value.
     *
     * @param job job metadata identifying the owning resource and target function
     * @return evaluated return value of the job function
     * @throws IllegalArgumentException if the target resource or zero-argument function does not exist
     */
    public Object runJob(Inspection.Job job) {
        initializeConstants();
        for (var scope : tree.scopes()) {
            String res = scope.resource() == null ? null : scope.resource().text();
            if (!java.util.Objects.equals(res, job.resource())) continue;
            for (var def : scope.definitions()) {
                if (def.name().text().equals(job.target()) && def.function() && def.parameters().isEmpty()) {
                    var call = new Call(def.name(), def, List.of(), List.of(), def.name());
                    return new Evaluation(constants, false).value(call, Map.of(), 0);
                }
            }
        }
        throw new IllegalArgumentException("Unknown job target: " + job.resource() + "." + job.target());
    }

    /**
     * Returns a copy of this program wired to the given {@link Storage} backend.
     *
     * @param storage non-null storage implementation
     * @return program instance backed by {@code storage}
     */
    public Program withStorage(Storage storage) {
        return new Program(tree, java.util.Objects.requireNonNull(storage));
    }

    /**
     * Parses and type-checks a single anonymous Jingle source string.
     *
     * @param source Jingle source text
     * @return checked {@link Program}
     * @throws SourceError if parsing or checking fails
     */
    public static Program parse(String source) {
        return single(null, source);
    }

    /**
     * Parses a single source file as either a standalone resource definition or a flat endpoint file.
     *
     * @param name   optional source key (may be {@code null})
     * @param source Jingle source text
     * @return checked {@link Program}
     */
    private static Program single(String name, String source) {
        var symbols = new Symbols();
        var parser = new Parser(name, source, symbols);
        return parser.startsResource() ? new ResourceChecker().single(name, source) : link(List.of(parser), symbols, Set.of());
    }

    /**
     * Parses and checks a set of named sources as one program in stable filename order.
     *
     * @param sources map from source keys to Jingle source text
     * @return checked {@link Program}
     * @throws IllegalArgumentException if {@code sources} is empty
     * @throws SourceError              if parsing, linking, or checking fails
     */
    public static Program parseFiles(Map<String, String> sources) {
        if (sources.isEmpty()) throw new IllegalArgumentException("No Jingle sources supplied.");
        if (sources.size() == 1) {
            var only = sources.entrySet().iterator().next();
            return single(only.getKey(), only.getValue());
        }
        var symbols = new Symbols();
        var files = new ArrayList<Parser>();
        new TreeMap<>(sources).forEach((name, source) -> files.add(new Parser(name, source, symbols)));
        return link(files, symbols, sources.keySet());
    }

    /**
     * Links declarations, imports, and endpoints across flat (non-resource) source parsers.
     *
     * @param files      parsers created for each source file
     * @param symbols    shared symbol table for all files
     * @param importable source keys allowed as import targets
     * @return checked {@link Program}
     * @throws SourceError if no endpoints are declared or checking fails
     */
    private static Program link(List<Parser> files, Symbols symbols, Set<String> importable) {
        var pending = new ArrayList<Parser>();
        for (Parser file : files) file.source(pending);
        symbols.linkImports(importable, Map.of());
        symbols.checkAll();
        if (pending.isEmpty()) {
            throw new SourceError(files.getFirst().current(), "JGL001", "Declare at least one endpoint.");
        }
        var failures = new ArrayList<SourceError>();
        var scope = symbols.link(null, false, null, pending, new LinkedHashMap<>(), Map.of(), failures);
        failures.addAll(symbols.unusedImports(failures));
        SourceError.reject(failures, List.of(scope), List.of());
        return new Program(List.of(scope), Map.of());
    }

    /**
     * Evaluates a {@code GET} request target such as {@code /api/hello/Ada?visits=2} without opening a socket.
     *
     * @param target raw request target
     * @return evaluated HTTP response
     */
    public Response get(String target) {
        return evaluate(target).response();
    }

    /**
     * Evaluates a {@code GET} request under {@link #API_PREFIX} and identifies what handled it,
     * without exposing the raw target.
     *
     * @param target raw request target
     * @return evaluation outcome
     */
    public Outcome evaluate(String target) {
        return evaluate(new Input(Method.GET, target, null, null));
    }

    /**
     * Evaluates an HTTP {@link Input} against this program's endpoints without opening a network socket.
     *
     * @param input HTTP method, raw target, optional body/content type, and caller principal
     * @return evaluation outcome containing the matched endpoint, optional failure, and HTTP response
     */
    public Outcome evaluate(Input input) {
        String matched = null;
        try {
            var request = Request.parse(input.target());
            if (request.segments().isEmpty() || !request.segments().getFirst().equals(API_SEGMENT)) {
                return failed(null, 404, new Failure("not_found", null));
            }
            var routeSegments = request.segments().subList(1, request.segments().size());
            var allowed = java.util.EnumSet.noneOf(Method.class);
            for (Endpoint endpoint : endpoints) {
                var captures = endpoint.path().match(routeSegments);
                if (captures == null) continue;
                if (endpoint.path().method() != input.method()) {
                    allowed.add(endpoint.path().method());
                    continue;
                }
                matched = endpoint.name();
                if (!input.principal().allows(endpoint.access())) {
                    return !input.principal().isAuthenticated()
                            ? failed(matched, 401, new Failure("authentication_required", null))
                            : failed(matched, 403, new Failure("forbidden", null));
                }
                if (input.body() != null && !input.body().isEmpty()) {
                    if (input.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1_048_576) {
                        return failed(matched, 413, new Failure("payload_too_large", null));
                    }
                    if (!JsonBody.supports(input.contentType())) {
                        return failed(matched, 415, new Failure("unsupported_media_type", null));
                    }
                    if (input.method() == Method.GET) throw new Request.BadInput("unexpected_body");
                }
                return execute(endpoint, captures, request.query(), input.body(), input.principal());
            }
            if (!allowed.isEmpty()) {
                var error = failed(null, 405, new Failure("method_not_allowed", null));
                return new Outcome(null, error.failure(), error.response(), List.copyOf(allowed));
            }
            return failed(null, 404, new Failure("not_found", null));
        } catch (Request.BadInput e) {
            return failed(matched, 400, e.failure());
        } catch (JavaBinding.Failure e) {
            return failed(matched, 500, new Failure("java_failure", null));
        } catch (CollectionLimit e) {
            return failed(matched, 500, new Failure("collection_limit", null));
        } catch (CallLimit e) {
            return failed(matched, 500, new Failure("call_limit", null));
        } catch (TextLimit e) {
            return failed(matched, 500, new Failure("text_limit", null));
        }
    }

    /**
     * Constructs a runtime failure {@link Outcome} with a JSON body containing {@code code} and
     * optional {@code field}.
     *
     * @param endpoint matched endpoint template, or {@code null}
     * @param status   HTTP status code
     * @param failure  failure code and optional field
     * @return failure outcome
     */
    private static Outcome failed(String endpoint, int status, Failure failure) {
        var body = new LinkedHashMap<String, Object>();
        body.put("code", failure.code());
        if (failure.field() != null) body.put("field", failure.field());
        return new Outcome(endpoint, failure, new Response(status, body));
    }

    /**
     * Binds path, query, and body inputs for a matched endpoint and executes either its persistence
     * operation or its Jingle AST block.
     *
     * @param endpoint  matched endpoint definition
     * @param captures  captured path parameters
     * @param query     decoded query parameters
     * @param body      raw request body, or {@code null}
     * @param principal caller identity
     * @return evaluation outcome
     */
    private Outcome execute(Endpoint endpoint, Map<String, String> captures, Map<String, String> query, String body,
                            Principal principal) {
        var locals = JsonBody.bind(endpoint.inputs(), body);
        int queryCount = 0;
        for (Binding binding : endpoint.inputs()) {
            String name = binding.name().text();
            if (binding.source() == Source.BODY) continue;
            boolean fromQuery = binding.source() == Source.QUERY;
            String value = (fromQuery ? query : captures).get(name);
            if (binding.optional() && value == null) continue;
            if (fromQuery) queryCount++;
            locals.put(name, Request.convert((Scalar) binding.type(), name, value));
        }
        if (queryCount != query.size()) throw new Request.BadInput("unknown_query");
        if (endpoint.storage() != null) return stored(endpoint, locals, principal.actor());
        if (constants == null) initializeConstants();
        return new Outcome(endpoint.name(), null, new Evaluation(constants, false).execute(endpoint.block(), locals));
    }

    /**
     * Executes a synthetic persistence CRUD endpoint against the wired {@link Storage} backend.
     *
     * @param endpoint persistence-backed endpoint
     * @param locals   bound path, query, and body values
     * @param actor    authenticated actor identifier for audit attribution, or {@code null}
     * @return evaluation outcome mapped from the {@link Storage.Result}
     */
    private Outcome stored(Endpoint endpoint, Map<String, Object> locals, String actor) {
        var call = Persistence.bind(storedEndpoints.get(endpoint), endpoint.storage(), locals, actor);
        if (storage == null) return failed(endpoint.name(), 503, new Failure("storage_unavailable", null));
        return switch (storage.execute(call)) {
            case Storage.Result.Row row -> new Outcome(endpoint.name(), null,
                    new Response(call.operation() == Storage.Operation.CREATE ? 201 : 200, row.fields()));
            case Storage.Result.Page page -> new Outcome(endpoint.name(), null,
                    new Response(200, page.next() == null ? Map.of("items", page.items())
                            : Map.of("items", page.items(), "next", page.next())));
            case Storage.Result.Status status -> switch (status) {
                case DELETED -> new Outcome(endpoint.name(), null, new Response(204, Map.of()));
                case MISSING -> failed(endpoint.name(), 404, new Failure("not_found", null));
                case CONFLICT -> failed(endpoint.name(), 409, new Failure("storage_conflict", null));
                case UNAVAILABLE -> failed(endpoint.name(), 503, new Failure("storage_unavailable", null));
                case FAILED -> failed(endpoint.name(), 500, new Failure("storage_failure", null));
            };
        };
    }

    /** Lazily evaluates and caches shared constant values once on first execution. */
    private synchronized void initializeConstants() {
        if (constants == null) constants = constants(false);
    }

    /**
     * Evaluates all top-level shared constants in dependency order (already ordered by the resolver).
     *
     * @param lengthsOnly {@code true} during construction to validate budgets without allocating strings
     * @return immutable map from declaration token to evaluated value or {@link TextLength}
     * @throws SourceError with {@code JGL112} if a shared initializer exceeds evaluation limits
     */
    private Map<Token, Object> constants(boolean lengthsOnly) {
        var values = new HashMap<Token, Object>();
        for (var scope : tree.scopes()) {
            for (var definition : scope.definitions()) {
                if (definition.function()) continue;
                try {
                    var evaluation = new Evaluation(values, lengthsOnly);
                    values.put(definition.name(), evaluation.value(definition.value(), Map.of(), 0));
                } catch (CollectionLimit | TextLimit | CallLimit e) {
                    throw new SourceError(definition.name(), "JGL112", "Shared value exceeds the evaluation limit.");
                }
            }
        }
        return Map.copyOf(values);
    }

    /** Per-request evaluator enforcing call, text, and collection budgets. */
    private static final class Evaluation {
        private final Map<Token, Object> constants;
        private final boolean lengthsOnly;
        private int remaining = 10_000;
        private int slots = MAX_ITEMS;
        private final ValueBudget comparisons = new ValueBudget();
        private int collectionDepth;
        private int generatedText = MAX_TEXT;

        /**
         * Creates an evaluator for a single request or shared-constant pass.
         *
         * @param constants   pre-evaluated shared constant map
         * @param lengthsOnly {@code true} to measure string lengths instead of materializing strings
         */
        Evaluation(Map<Token, Object> constants, boolean lengthsOnly) {
            this.constants = constants;
            this.lengthsOnly = lengthsOnly;
        }

        /** Executes a sequence of local bindings and loops in order. */
        private void execute(List<Statement> statements, Map<String, Object> locals, int depth) {
            for (var statement : statements) {
                switch (statement) {
                    case Local local -> locals.put(local.declaration().name().text(), value(local.expression(), locals, depth));
                    case Loop loop -> append(loop, locals, depth);
                }
            }
        }

        /** Evaluates a list comprehension loop, publishing the updated list only after all iterations complete. */
        private void append(Loop loop, Map<String, Object> locals, int depth) {
            if (++collectionDepth > 64) throw new CollectionLimit();
            var source = (List<?>) value(loop.source(), locals, depth);
            if (source.isEmpty()) {
                collectionDepth--;
                return;
            }
            reserve(source.size());
            String target = loop.target().text();
            var previous = (List<?>) locals.get(target);
            // Publish once at end so aliases, including the loop source, retain their original values.
            var result = new ArrayList<>(previous.size() + source.size());
            result.addAll(previous);
            var inner = new HashMap<>(locals);
            for (var item : source) {
                inner.put(loop.item().name().text(), item);
                execute(loop.statements(), inner, depth);
                result.add(value(loop.body(), inner, depth));
            }
            locals.put(target, List.copyOf(result));
            collectionDepth--;
        }

        /** Executes an endpoint block to produce an HTTP {@link Response}. */
        Response execute(Block block, Map<String, Object> locals) {
            execute(block.statements(), locals, 0);
            if (block.result() instanceof Branch(var condition, var yes, var no)) {
                return execute((boolean) value(condition, locals, 0) ? yes : no, locals);
            }
            if (block.result() instanceof Match match) {
                Object result;
                try {
                    result = value(match.call(), locals, 0);
                } catch (JavaBinding.Failure failure) {
                    if (failure.variant == null) throw failure;
                    return execute(match.arms().get(failure.variant), locals);
                }
                if (result instanceof ResultValue.Ok ok) {
                    locals.put(match.payload().name().text(), ok.value());
                    return execute(match.arms().get("success"), locals);
                }
                if (result instanceof ResultValue.Err err) {
                    locals.put(match.failurePayload().name().text(), err.value());
                    return execute(match.arms().get("failure"), locals);
                }
                if (result instanceof OptionalValue.Present present) {
                    locals.put(match.payload().name().text(), present.value());
                    return execute(match.arms().get("present"), locals);
                }
                if (result == OptionalValue.Absent.INSTANCE) {
                    return execute(match.arms().get("absent"), locals);
                }
                locals.put(match.payload().name().text(), result);
                return execute(match.arms().get("success"), locals);
            }
            var response = (Return) block.result();
            var body = new LinkedHashMap<String, Object>();
            var output = new ValueBudget();
            for (Field field : response.fields()) {
                Object value = value(field.expression(), locals, 0);
                output.charge(field.name());
                output.charge(value);
                body.put(field.name(), value);
            }
            return new Response(Integer.parseInt(response.status().text()), body);
        }

        /** Reserves {@code count} collection slots against the per-request {@link #MAX_ITEMS} budget. */
        private void reserve(int count) {
            if ((slots -= count) < 0) throw new CollectionLimit();
        }

        /** Recursive traversal budget charged on repeated references during comparisons and serialization. */
        private static final class ValueBudget {
            private int items = MAX_ITEMS;
            private int text = MAX_TEXT;

            /** Charges text length and container element counts recursively against this budget. */
            void charge(Object value) {
                if (value instanceof String string && (text -= string.length()) < 0) throw new TextLimit();
                if (value instanceof TextLength length && (text -= length.units()) < 0) throw new TextLimit();
                if (value instanceof List<?> list) {
                    if ((items -= list.size()) < 0) throw new CollectionLimit();
                    for (Object element : list) charge(element);
                }
                if (value instanceof Map<?, ?> map) {
                    if ((items -= map.size()) < 0) throw new CollectionLimit();
                    for (var field : map.entrySet()) {
                        charge(field.getKey());
                        charge(field.getValue());
                    }
                }
            }
        }

        /** Validates and copies a raw return value from a Java binding into an immutable Jingle runtime value. */
        private Object javaResult(Type type, Object result) {
            if (type == Scalar.TEXT && result instanceof String text) {
                if ((generatedText -= text.length()) < 0) throw new TextLimit();
                if (text.codePoints().anyMatch(c -> c >= 0xd800 && c <= 0xdfff)) throw new JavaBinding.Failure(null);
                return text;
            }
            if ((type == Scalar.EMAIL || type == Scalar.URL || type == Scalar.TIMESTAMP || type == Scalar.DECIMAL)
                    && result instanceof String text) {
                if ((generatedText -= text.length()) < 0) throw new TextLimit();
                String valid = Validation.validate((Scalar) type, text);
                if (valid == null) throw new JavaBinding.Failure(null);
                return valid;
            }
            if (type == Scalar.INTEGER && result instanceof Long) return result;
            if (type == Scalar.BOOLEAN && result instanceof Boolean) return result;
            if (type instanceof ListType list && result instanceof List<?> values) {
                var copy = new ArrayList<>();
                for (var element : values) {
                    reserve(1);
                    copy.add(javaResult(list.element(), element));
                }
                return List.copyOf(copy);
            }
            throw new JavaBinding.Failure(null);
        }

        /** Evaluates a typed expression node within {@code locals} at call nesting {@code depth}. */
        Object value(Expression expression, Map<String, Object> locals, int depth) {
            boolean collection = expression instanceof ArrayLiteral || expression instanceof ObjectLiteral;
            if (collection && ++collectionDepth > 64) throw new CollectionLimit();
            Object evaluated = switch (expression) {
                case JavaBinding binding -> {
                    if (lengthsOnly) throw new IllegalStateException("Java call in a shared initializer");
                    Object result = binding.invoke(locals);
                    try {
                        yield javaResult(binding.type(), result);
                    } catch (TextLimit | CollectionLimit | JavaBinding.Failure failure) {
                        throw failure;
                    } catch (Throwable failure) {
                        JavaBinding.propagateFatal(failure);
                        throw new JavaBinding.Failure(null);
                    }
                }
                case ArrayLiteral array -> {
                    reserve(array.elements().size());
                    var result = new ArrayList<>();
                    for (var element : array.elements()) result.add(value(element, locals, depth));
                    yield List.copyOf(result);
                }
                case ObjectLiteral object -> {
                    reserve(object.fields().size());
                    var result = new LinkedHashMap<String, Object>();
                    for (var field : object.fields()) {
                        result.put(field.name(), value(field.expression(), locals, depth));
                    }
                    yield Collections.unmodifiableMap(result);
                }
                case Literal literal -> lengthsOnly && literal.value() instanceof String text
                        ? new TextLength(text.length()) : literal.value();
                case Variable variable -> locals.get(variable.declaration().name().text());
                case Shared shared -> constants.get(shared.declaration().name());
                case Call call -> {
                    if (depth >= 64 || --remaining < 0) throw new CallLimit();
                    var parameters = new HashMap<String, Object>();
                    for (int i = 0; i < call.arguments().size(); i++) {
                        String name = call.declaration().parameters().get(i).name().text();
                        parameters.put(name, value(call.arguments().get(i), locals, depth + 1));
                    }
                    if (call.declaration().body() != null) {
                        yield evaluateBody(call.declaration().body(), parameters, depth + 1);
                    }
                    execute(call.declaration().statements(), parameters, depth + 1);
                    yield value(call.declaration().value(), parameters, depth + 1);
                }
                case Join join -> {
                    var result = new StringBuilder();
                    int size = 0;
                    for (Expression part : join.parts()) {
                        Object text = value(part, locals, depth);
                        int length = lengthsOnly ? ((TextLength) text).units() : ((String) text).length();
                        if (length > MAX_TEXT - size) throw new TextLimit();
                        size += length;
                        if (!lengthsOnly) result.append(text);
                    }
                    if (collectionDepth > 0 && (generatedText -= size) < 0) throw new TextLimit();
                    yield lengthsOnly ? new TextLength(size) : result.toString();
                }
                case Arithmetic arithmetic -> {
                    Object leftVal = value(arithmetic.left(), locals, depth);
                    Object rightVal = value(arithmetic.right(), locals, depth);
                    if (lengthsOnly) yield 0L;
                    long a = (long) leftVal;
                    long b = (long) rightVal;
                    try {
                        yield switch (arithmetic.operator()) {
                            case PLUS -> Math.addExact(a, b);
                            case MINUS -> Math.subtractExact(a, b);
                            case TIMES -> Math.multiplyExact(a, b);
                            case DIVIDED_BY -> {
                                if (b == 0L) throw new Request.BadInput("division_by_zero");
                                if (a == Long.MIN_VALUE && b == -1L) throw new Request.BadInput("number_overflow");
                                yield a / b;
                            }
                        };
                    } catch (ArithmeticException overflow) {
                        throw new Request.BadInput("number_overflow");
                    }
                }
                case Comparison comparison -> {
                    Object a = value(comparison.left(), locals, depth);
                    Object b = value(comparison.right(), locals, depth);
                    if (a instanceof List<?> || a instanceof Map<?, ?>) {
                        comparisons.charge(a);
                        comparisons.charge(b);
                    }
                    // No control flow in a shared expression depends on a comparison result.
                    if (lengthsOnly) yield false;
                    if (comparison.left().type() == Scalar.DECIMAL) {
                        boolean same = new java.math.BigDecimal((String) a)
                                .compareTo(new java.math.BigDecimal((String) b)) == 0;
                        yield comparison.operator() == Operator.EQUAL ? same : !same;
                    }
                    yield switch (comparison.operator()) {
                        case EQUAL -> a.equals(b);
                        case NOT_EQUAL -> !a.equals(b);
                        case LESS -> (long) a < (long) b;
                        case GREATER -> (long) a > (long) b;
                        case LESS_OR_EQUAL -> (long) a <= (long) b;
                        case GREATER_OR_EQUAL -> (long) a >= (long) b;
                    };
                }
                case Not not -> {
                    Object operand = value(not.operand(), locals, depth);
                    yield lengthsOnly ? false : !(boolean) operand;
                }
                case Logical logical -> {
                    if (lengthsOnly) {
                        value(logical.left(), locals, depth);
                        value(logical.right(), locals, depth);
                        yield false;
                    }
                    boolean left = (boolean) value(logical.left(), locals, depth);
                    yield switch (logical.operator()) {
                        case AND -> left && (boolean) value(logical.right(), locals, depth);
                        case OR -> left || (boolean) value(logical.right(), locals, depth);
                    };
                }
                case Grouped grouped -> value(grouped.inner(), locals, depth);
                case ResultLiteral literal -> {
                    Object inner = value(literal.value(), locals, depth);
                    yield literal.success() ? new ResultValue.Ok(inner) : new ResultValue.Err(inner);
                }
                case OptionalLiteral literal -> literal.value() == null
                        ? OptionalValue.Absent.INSTANCE
                        : new OptionalValue.Present(value(literal.value(), locals, depth));
            };
            if (collection) collectionDepth--;
            return evaluated;
        }

        /** Evaluates a branching function body within {@code locals} at call nesting {@code depth}. */
        private Object evaluateBody(FunctionBody body, Map<String, Object> locals, int depth) {
            execute(body.statements(), locals, depth);
            return switch (body.result()) {
                case FunctionReturn ret -> value(ret.value(), locals, depth);
                case FunctionBranch branch -> {
                    if (lengthsOnly) {
                        value(branch.condition(), locals, depth);
                        yield evaluateBody(branch.yes(), new HashMap<>(locals), depth);
                    }
                    boolean taken = (boolean) value(branch.condition(), locals, depth);
                    yield evaluateBody(taken ? branch.yes() : branch.no(), new HashMap<>(locals), depth);
                }
            };
        }
    }
}
