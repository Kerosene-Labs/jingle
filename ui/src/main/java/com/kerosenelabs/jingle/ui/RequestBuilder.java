package com.kerosenelabs.jingle.ui;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** Builds an API request from a submitted form, or explains which fields to correct. */
final class RequestBuilder {
    // Inspection spells scalars in capitals and every other type as written in source, such as List of Text.
    static final String TEXT = "TEXT";
    static final String INTEGER = "INTEGER";
    static final String BOOLEAN = "BOOLEAN";
    /** Prefixes field names so an input called action or id cannot shadow a property of the form element. */
    static final String PREFIX = "in.";

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    /** Utility class; not instantiable. */
    private RequestBuilder() {}

    /**
     * Result of converting a submitted form into an API request. Exactly one of {@code input} or
     * {@code errors} is populated: {@code errors} is empty when the request can be sent.
     *
     * @param input  built {@link Program.Input}, or {@code null} on validation errors
     * @param errors field-level validation error messages keyed by input name
     */
    record Built(Program.Input input, Map<String, String> errors) {}

    /** Stackless internal validation error carrying a user-facing field message. */
    private static final class Invalid extends RuntimeException {
        /**
         * Creates a validation error without capturing a stack trace.
         *
         * @param message user-facing error message
         */
        Invalid(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * Converts submitted form values into a {@link Program.Input} or field-level validation errors.
     *
     * @param operation target operation metadata
     * @param values    raw form values keyed by input name
     * @return built request input or validation error map
     */
    static Built build(Inspection.Operation operation, Map<String, String> values) {
        var errors = new LinkedHashMap<String, String>();
        String path = operation.path();
        var query = new StringJoiner("&");
        ObjectNode body = JSON.createObjectNode();
        for (var input : operation.inputs()) {
            String raw = values.getOrDefault(input.name(), "");
            if (input.optional() && raw.isEmpty()) continue;
            try {
                JsonNode value = value(input, raw);
                String encoded = FormDecoder.encodeComponent(value.asText());
                switch (input.source()) {
                    case "PATH" -> {
                        if (raw.isEmpty()) throw new Invalid(required(input));
                        if (raw.equals(".") || raw.equals("..")) throw new Invalid("Use more than dots.");
                        path = path.replace("{" + input.name() + "}", encoded);
                    }
                    case "QUERY" -> query.add(FormDecoder.encodeComponent(input.name()) + "=" + encoded);
                    default -> body.set(input.name(), value);
                }
            } catch (Invalid problem) {
                errors.put(input.name(), problem.getMessage());
            }
        }
        if (!errors.isEmpty()) return new Built(null, errors);
        String target = query.length() == 0 ? path : path + "?" + query;
        boolean hasBody = operation.inputs().stream().anyMatch(input -> input.source().equals("BODY"));
        return new Built(new Program.Input(Program.Method.valueOf(operation.method()), target,
                hasBody ? body.toString() : null, hasBody ? "application/json" : null), Map.of());
    }

    /**
     * Returns a user-facing prompt explaining that a required input is missing.
     *
     * @param input missing operation input
     * @return validation message
     */
    static String required(Inspection.Input input) {
        if (input.type().equals(BOOLEAN)) return "Choose yes or no.";
        return "Enter the " + Wording.words(input.name()) + ".";
    }

    /**
     * Returns a user-facing prompt explaining the expected format for an invalid input.
     *
     * @param input invalid operation input
     * @return validation message
     */
    static String invalid(Inspection.Input input) {
        return switch (input.type()) {
            case INTEGER -> "Enter a whole number.";
            case BOOLEAN -> "Choose yes or no.";
            case "EMAIL" -> "Enter a valid email address (for example, name@example.com).";
            case "URL" -> "Enter a valid http or https URL.";
            case "TIMESTAMP" -> "Enter an ISO-8601 UTC timestamp (for example, 2026-12-20T12:00:00Z).";
            case "DECIMAL" -> "Enter a decimal number (up to 15 whole digits and 4 decimal places).";
            case TEXT -> "Some of these characters can't be used.";
            default -> "Check this and try again.";
        };
    }

    /**
     * Returns the element type of a list that fits one entry per line, or {@code null} for any other type.
     *
     * @param type Jingle inspection type name
     * @return element scalar constant ({@link #TEXT}, {@link #INTEGER}, or {@link #BOOLEAN}), or {@code null}
     */
    static String lineType(String type) {
        return switch (type) {
            case "List of Text" -> TEXT;
            case "List of Number" -> INTEGER;
            case "List of Boolean" -> BOOLEAN;
            default -> null;
        };
    }

    /**
     * Converts a raw form field string into a {@link JsonNode} matching {@code input.type()},
     * handling scalars, line-delimited lists, and strict JSON values.
     *
     * @param input operation input metadata
     * @param raw   raw submitted form string
     * @return parsed JSON node
     * @throws Invalid if the value is missing, malformed, or not valid JSON
     */
    private static JsonNode value(Inspection.Input input, String raw) {
        String type = input.type();
        if (type.equals(TEXT) || type.equals(INTEGER) || type.equals(BOOLEAN)
                || type.equals("EMAIL") || type.equals("URL") || type.equals("TIMESTAMP") || type.equals("DECIMAL")) {
            if (!type.equals(TEXT) && raw.isBlank()) throw new Invalid(required(input));
            return scalar(type, raw, invalid(input));
        }
        String element = lineType(type);
        if (element != null) {
            var items = JSON.createArrayNode();
            raw.lines().filter(line -> !line.isBlank()).forEach(line -> items.add(scalar(element, line.strip(),
                    element.equals(INTEGER) ? "Enter one whole number per line." : "Enter yes or no on each line.")));
            return items;
        }
        if (raw.isBlank()) throw new Invalid(required(input));
        try {
            return JSON.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new Invalid("This isn't valid JSON.");
        }
    }

    /**
     * Parses a scalar form string into a Jackson {@link JsonNode}.
     *
     * @param type    scalar inspection type name
     * @param raw     raw submitted string
     * @param problem error message to report on invalid format
     * @return scalar JSON node
     * @throws Invalid if {@code raw} does not match {@code type} or overflows {@code long}
     */
    private static JsonNode scalar(String type, String raw, String problem) {
        var nodes = JsonNodeFactory.instance;
        try {
            return switch (type) {
                case INTEGER -> {
                    if (!raw.strip().matches("-?[0-9]+")) throw new Invalid(problem);
                    yield nodes.numberNode(Long.parseLong(raw.strip()));
                }
                case BOOLEAN -> switch (raw.toLowerCase(java.util.Locale.ROOT)) {
                    case "true", "yes" -> nodes.booleanNode(true);
                    case "false", "no" -> nodes.booleanNode(false);
                    default -> throw new Invalid(problem);
                };
                default -> nodes.textNode(raw);
            };
        } catch (NumberFormatException e) {
            throw new Invalid("This number is too large.");
        }
    }
}
