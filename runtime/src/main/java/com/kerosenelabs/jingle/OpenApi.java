package com.kerosenelabs.jingle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates an OpenAPI 3.1.0 document directly from a checked Jingle {@link Inspection}.
 */
final class OpenApi {
    /** Utility class; not instantiable. */
    private OpenApi() {}

    /**
     * Builds an OpenAPI 3.1.0 specification map for all routes and types in {@code program}.
     *
     * @param program checked Jingle program
     * @param title   API title (defaults to {@code "Jingle API"} if {@code null})
     * @return JSON-serializable OpenAPI document map
     */
    static Map<String, Object> spec(Program program, String title) {
        var inspection = Inspection.of(program);
        var modelChoices = new LinkedHashMap<String, Map<String, List<String>>>();
        for (var model : program.models()) {
            var byColumn = new LinkedHashMap<String, List<String>>();
            for (var column : model.columns()) {
                if (!column.choices().isEmpty()) byColumn.put(column.name(), column.choices());
            }
            if (!byColumn.isEmpty()) modelChoices.put(model.name(), byColumn);
        }
        var paths = new LinkedHashMap<String, Map<String, Object>>();
        for (var route : inspection.routes()) {
            var operations = paths.computeIfAbsent(route.path(), k -> new LinkedHashMap<>());
            operations.put(route.method().toLowerCase(Locale.ROOT),
                    operation(route, modelChoices.getOrDefault(route.resource(), Map.of())));
        }
        var doc = new LinkedHashMap<String, Object>();
        doc.put("openapi", "3.1.0");
        doc.put("info", Map.of("title", title == null ? "Jingle API" : title, "version", "0.1.0"));
        doc.put("paths", paths);
        var schemas = new LinkedHashMap<String, Object>();
        for (var type : inspection.types()) {
            if (!type.choices().isEmpty()) {
                schemas.put(type.name(), Map.of("type", "string", "enum", type.choices()));
                continue;
            }
            var properties = new LinkedHashMap<String, Object>();
            var required = new ArrayList<String>();
            for (var entry : type.fields().entrySet()) {
                properties.put(entry.getKey(), schema(entry.getValue()));
                required.add(entry.getKey());
            }
            var obj = new LinkedHashMap<String, Object>();
            obj.put("type", "object");
            obj.put("properties", properties);
            if (!required.isEmpty()) obj.put("required", required);
            schemas.put(type.name(), obj);
        }
        if (!schemas.isEmpty()) doc.put("components", Map.of("schemas", schemas));
        return doc;
    }

    /**
     * Converts a single {@link Inspection.Operation} into an OpenAPI Operation Object.
     *
     * @param route   inspected route metadata
     * @param choices map of field name to allowed enum values for the route's resource
     * @return OpenAPI operation map
     */
    private static Map<String, Object> operation(Inspection.Operation route, Map<String, List<String>> choices) {
        var op = new LinkedHashMap<String, Object>();
        if (route.resource() != null) op.put("tags", List.of(route.resource()));
        var parameters = new ArrayList<Map<String, Object>>();
        var bodyProps = new LinkedHashMap<String, Object>();
        var bodyReq = new ArrayList<String>();
        for (var input : route.inputs()) {
            var fieldChoices = choices.get(input.name());
            var inputSchema = fieldChoices != null
                    ? Map.<String, Object>of("type", "string", "enum", fieldChoices)
                    : schema(input.type());
            if (input.source().equals("BODY")) {
                bodyProps.put(input.name(), inputSchema);
                if (!input.optional()) bodyReq.add(input.name());
            } else {
                var param = new LinkedHashMap<String, Object>();
                param.put("name", input.name());
                param.put("in", input.source().toLowerCase(Locale.ROOT));
                param.put("required", !input.optional() || input.source().equals("PATH"));
                param.put("schema", inputSchema);
                parameters.add(param);
            }
        }
        if (!parameters.isEmpty()) op.put("parameters", parameters);
        if (!bodyProps.isEmpty()) {
            var bodySchema = new LinkedHashMap<String, Object>();
            bodySchema.put("type", "object");
            bodySchema.put("properties", bodyProps);
            if (!bodyReq.isEmpty()) bodySchema.put("required", bodyReq);
            op.put("requestBody", Map.of(
                    "required", !bodyReq.isEmpty(),
                    "content", Map.of("application/json", Map.of("schema", bodySchema))));
        }
        var okResponse = new LinkedHashMap<String, Object>();
        okResponse.put("description", "Success");
        if (route.responseType() != null) {
            okResponse.put("content", Map.of("application/json", Map.of(
                    "schema", Map.of("$ref", "#/components/schemas/" + route.responseType()))));
        }
        op.put("responses", Map.of("200", okResponse));
        return op;
    }

    /**
     * Converts a Jingle type name (including {@code List of ...} and scalar formats) into an OpenAPI
     * JSON Schema map.
     *
     * @param type Jingle type name
     * @return OpenAPI schema map
     */
    private static Map<String, Object> schema(String type) {
        if (type.startsWith("List of ")) {
            return Map.of("type", "array", "items", schema(type.substring("List of ".length())));
        }
        return switch (type.toUpperCase(Locale.ROOT)) {
            case "INTEGER", "NUMBER" -> Map.of("type", "integer");
            case "BOOLEAN" -> Map.of("type", "boolean");
            case "EMAIL" -> Map.of("type", "string", "format", "email");
            case "URL" -> Map.of("type", "string", "format", "uri");
            case "TIMESTAMP" -> Map.of("type", "string", "format", "date-time");
            case "DECIMAL" -> Map.of("type", "string", "pattern", "^-?[0-9]+(\\.[0-9]{1,4})?$");
            case "UUID" -> Map.of("type", "string", "format", "uuid");
            default -> Map.of("type", "string");
        };
    }
}
