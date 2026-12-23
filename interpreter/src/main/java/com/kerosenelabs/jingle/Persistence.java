package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.Binding;
import com.kerosenelabs.jingle.Ast.Endpoint;
import com.kerosenelabs.jingle.Ast.Scalar;
import com.kerosenelabs.jingle.Ast.Source;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Persistent resource schema representation, synthetic CRUD endpoint generation, and typed request
 * binding/validation against {@link Storage.Model} definitions.
 */
final class Persistence {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    static final int MAX_TEXT_FIELD = 4096;

    /**
     * Source-backed declaration of a single persistent resource column.
     *
     * @param name      column name token
     * @param type      type token
     * @param reference referenced resource token for foreign keys, or {@code null}
     * @param column    normalized storage column descriptor
     */
    record Field(Token name, Token type, Token reference, Storage.Column column) {}

    /**
     * Checked declaration of a {@code persistent [web] resource} and its exposed CRUD operations.
     *
     * @param name        resource declaration token
     * @param web         whether the resource is marked {@code web}
     * @param fields      declared stored fields (excluding the automatic {@code id} key)
     * @param operations  enabled storage operations mapped to their declaration tokens
     * @param accessRules enabled storage operations mapped to normalized access policies
     * @param section     optional nested resource directory prefix
     */
    record Declaration(Token name, boolean web, List<Field> fields, Map<Storage.Operation, Token> operations,
                       Map<Storage.Operation, String> accessRules, String section) {
        /**
         * Creates a persistent declaration without explicit access rules or section prefix.
         *
         * @param name       resource declaration token
         * @param web        whether the resource is marked {@code web}
         * @param fields     declared stored fields
         * @param operations enabled storage operations
         */
        Declaration(Token name, boolean web, List<Field> fields, Map<Storage.Operation, Token> operations) {
            this(name, web, fields, operations, Map.of(), null);
        }

        /**
         * Creates a persistent declaration without a nested section prefix.
         *
         * @param name        resource declaration token
         * @param web         whether the resource is marked {@code web}
         * @param fields      declared stored fields
         * @param operations  enabled storage operations
         * @param accessRules normalized access policies per operation
         */
        Declaration(Token name, boolean web, List<Field> fields, Map<Storage.Operation, Token> operations,
                    Map<Storage.Operation, String> accessRules) {
            this(name, web, fields, operations, accessRules, null);
        }

        /**
         * Builds the runtime {@link Storage.Model} corresponding to this declaration.
         *
         * @return storage model with pluralized table name and columns
         */
        Storage.Model model() {
            return new Storage.Model(name.text(), ResourceNames.directory(ResourceNames.stem(name.text())), web,
                    fields.stream().map(Field::column).toList());
        }

        /**
         * Generates synthetic CRUD {@link Endpoint} definitions for all declared operations and registers
         * their routes in {@code routes}.
         *
         * @param routes existing route table updated with the generated routes
         * @return immutable list of synthetic CRUD endpoints
         * @throws SourceError with {@code JGL103} if any generated route overlaps an existing endpoint
         */
        List<Endpoint> endpoints(Map<Route, Token> routes) {
            var endpoints = new ArrayList<Endpoint>();
            operations.forEach((operation, at) -> {
                var inputs = new ArrayList<Binding>();
                var method = switch (operation) {
                    case CREATE -> Program.Method.POST;
                    case FIND, LIST -> Program.Method.GET;
                    case UPDATE -> Program.Method.PATCH;
                    case REPLACE -> Program.Method.PUT;
                    case DELETE -> Program.Method.DELETE;
                };
                boolean single = operation == Storage.Operation.FIND || operation == Storage.Operation.UPDATE
                        || operation == Storage.Operation.REPLACE || operation == Storage.Operation.DELETE;
                var segments = new ArrayList<String>();
                if (section != null && !section.isEmpty()) {
                    for (String part : section.split("/")) segments.add(part);
                }
                segments.add(model().table());
                if (single) segments.add("{id}");
                var route = new Route(method, List.copyOf(segments),
                        single ? Map.of("id", at) : Map.of());
                if (single) inputs.add(new Binding(synthetic("id", at), Scalar.TEXT, Source.PATH));
                if (operation == Storage.Operation.CREATE || operation == Storage.Operation.UPDATE
                        || operation == Storage.Operation.REPLACE) {
                    for (var field : fields) {
                        var column = field.column();
                        var type = switch (column.type()) {
                            case TEXT, UUID -> Scalar.TEXT;
                            case EMAIL -> Scalar.EMAIL;
                            case URL -> Scalar.URL;
                            case TIMESTAMP -> Scalar.TIMESTAMP;
                            case DECIMAL -> Scalar.DECIMAL;
                            case INTEGER -> Scalar.INTEGER;
                            case BOOLEAN -> Scalar.BOOLEAN;
                        };
                        inputs.add(new Binding(field.name(), type, Source.BODY,
                                operation == Storage.Operation.UPDATE || column.optional()
                                        || column.defaultValue() != null));
                    }
                }
                if (operation == Storage.Operation.LIST) {
                    inputs.add(new Binding(synthetic("after", at), Scalar.TEXT, Source.QUERY, true));
                    inputs.add(new Binding(synthetic("limit", at), Scalar.INTEGER, Source.QUERY, true));
                }
                for (var earlier : routes.entrySet()) {
                    if (route.overlaps(earlier.getKey())) throw new SourceError(at, "JGL103",
                            "This storage route overlaps the endpoint at " + earlier.getValue().location() + ".");
                }
                routes.put(route, at);
                String access = accessRules.getOrDefault(operation, "authenticated");
                endpoints.add(new Endpoint(route, List.copyOf(inputs), null, at, null, null, at, at, operation, access));
            });
            return List.copyOf(endpoints);
        }
    }

    /**
     * Binds and validates request inputs into a {@link Storage.Call} without an explicit actor.
     *
     * @param model     target storage model
     * @param operation CRUD operation to execute
     * @param input     bound path, query, and body values
     * @return validated storage call
     */
    static Storage.Call bind(Storage.Model model, Storage.Operation operation, Map<String, Object> input) {
        return bind(model, operation, input, null);
    }

    /**
     * Binds and validates request inputs into a {@link Storage.Call} attributed to {@code actor}.
     *
     * @param model     target storage model
     * @param operation CRUD operation to execute
     * @param input     bound path, query, and body values
     * @param actor     authenticated actor identifier, or {@code null}
     * @return validated storage call
     * @throws Request.BadInput on invalid UUIDs, out-of-range limits, invalid choices, or validation failures
     */
    static Storage.Call bind(Storage.Model model, Storage.Operation operation, Map<String, Object> input, String actor) {
        UUID id = uuid(input.get("id"), "id");
        UUID after = operation == Storage.Operation.LIST ? uuid(input.get("after"), "after") : null;
        long limit = operation == Storage.Operation.LIST ? (Long) input.getOrDefault("limit", 25L) : 0;
        if (operation == Storage.Operation.LIST && (limit < 1 || limit > 100)) throw new Request.BadInput("invalid_input", "limit");
        var fields = new LinkedHashMap<String, Object>();
        if (operation == Storage.Operation.CREATE || operation == Storage.Operation.UPDATE
                || operation == Storage.Operation.REPLACE) {
            boolean partial = operation == Storage.Operation.UPDATE;
            for (var column : model.columns()) {
                String name = column.name();
                if (partial && !input.containsKey(name)) continue;
                Object value = partial ? input.get(name) : input.getOrDefault(name, column.defaultValue());
                if (value == null) continue;
                if (column.type() == Storage.Type.UUID) value = uuid(value, name).toString();
                if (value instanceof String text && (column.type() == Storage.Type.EMAIL
                        || column.type() == Storage.Type.URL || column.type() == Storage.Type.TIMESTAMP
                        || column.type() == Storage.Type.DECIMAL)) {
                    String valid = Validation.validate(column.type(), text);
                    if (valid == null) throw new Request.BadInput("invalid_input", name);
                    value = valid;
                }
                if (value instanceof String text && !column.choices().isEmpty()) {
                    if (!column.choices().contains(text)) throw new Request.BadInput("invalid_input", name);
                }
                if (value instanceof String text && column.type() == Storage.Type.TEXT) {
                    if (!column.optional() && text.isBlank()) throw new Request.BadInput("missing_input", name);
                    if (text.length() > MAX_TEXT_FIELD) throw new Request.BadInput("invalid_input", name);
                }
                fields.put(name, value);
            }
        }
        return new Storage.Call(model, operation, id, fields, after, (int) limit, actor);
    }

    /**
     * Validates and parses a canonical hyphenated UUID string.
     *
     * @param value candidate UUID string, or {@code null}
     * @param field input field name for error reporting
     * @return parsed {@link UUID}, or {@code null} if {@code value} is {@code null}
     * @throws Request.BadInput with {@code invalid_input} if the string is not a valid UUID
     */
    private static UUID uuid(Object value, String field) {
        if (value == null) return null;
        var text = (String) value;
        if (!UUID_TEXT.matcher(text).matches()) throw new Request.BadInput("invalid_input", field);
        return UUID.fromString(text);
    }

    /**
     * Creates a synthetic identifier token anchored at {@code at} for generated persistence inputs.
     *
     * @param name synthetic input name (e.g. {@code "id"}, {@code "after"}, {@code "limit"})
     * @param at   declaration token providing source coordinates
     * @return synthetic {@link Token}
     */
    private static Token synthetic(String name, Token at) {
        return new Token(Lexer.Kind.NAME, name, at.line(), at.column(), at.file());
    }
}
