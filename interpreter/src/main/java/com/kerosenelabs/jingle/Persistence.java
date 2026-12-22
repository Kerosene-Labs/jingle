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

final class Persistence {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    static final int MAX_TEXT_FIELD = 4096;

    record Field(Token name, Token type, Token reference, Storage.Column column) {}
    record Declaration(Token name, boolean web, List<Field> fields, Map<Storage.Operation, Token> operations,
                       Map<Storage.Operation, String> accessRules, String section) {
        Declaration(Token name, boolean web, List<Field> fields, Map<Storage.Operation, Token> operations) {
            this(name, web, fields, operations, Map.of(), null);
        }
        Declaration(Token name, boolean web, List<Field> fields, Map<Storage.Operation, Token> operations,
                    Map<Storage.Operation, String> accessRules) {
            this(name, web, fields, operations, accessRules, null);
        }
        Storage.Model model() {
            return new Storage.Model(name.text(), ResourceNames.directory(ResourceNames.stem(name.text())), web,
                    fields.stream().map(Field::column).toList());
        }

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

    static Storage.Call bind(Storage.Model model, Storage.Operation operation, Map<String, Object> input) {
        return bind(model, operation, input, null);
    }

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

    private static UUID uuid(Object value, String field) {
        if (value == null) return null;
        var text = (String) value;
        if (!UUID_TEXT.matcher(text).matches()) throw new Request.BadInput("invalid_input", field);
        return UUID.fromString(text);
    }

    private static Token synthetic(String name, Token at) {
        return new Token(Lexer.Kind.NAME, name, at.line(), at.column(), at.file());
    }
}
