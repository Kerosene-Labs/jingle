package com.kerosenelabs.jingle.ui;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds a {@link Program.Input} from decoded HTML form parameters for a route. */
final class RequestBuilder {
    static final String PATH_PREFIX = "path.";
    static final String QUERY_PREFIX = "query.";
    static final String BODY_PREFIX = "body.";
    static final String RAW_JSON_FIELD = "__raw_json";

    // Inspection spells scalars in capitals and every other type as written in source, such as List of Text.
    static final String TEXT = "TEXT";
    static final String INTEGER = "INTEGER";
    static final String BOOLEAN = "BOOLEAN";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^/}]+)}");
    private static final Pattern DIGITS = Pattern.compile("-?[0-9]+");
    private static final ObjectMapper STRICT_JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private RequestBuilder() {}

    record BuiltRequest(Program.Input input, String displayTarget, String displayBody, String error) {
        static BuiltRequest failed(String displayTarget, String error) {
            return new BuiltRequest(null, displayTarget, null, error);
        }
    }

    static BuiltRequest build(Inspection.Operation op, Map<String, List<String>> form) {
        Program.Method method = Program.Method.valueOf(op.method());

        // Replace path placeholders with strictly encoded path segments.
        String pathTemplate = op.path();
        Matcher matcher = PLACEHOLDER.matcher(pathTemplate);
        var pathOut = new StringBuilder();
        while (matcher.find()) {
            String param = matcher.group(1);
            List<String> values = form.get(PATH_PREFIX + param);
            if (values == null || values.isEmpty()) {
                return BuiltRequest.failed(pathTemplate, "Missing path parameter: " + param + ".");
            }
            String raw = values.getFirst();
            if (raw.isEmpty() || raw.equals(".") || raw.equals("..")) {
                return BuiltRequest.failed(pathTemplate, "Invalid path parameter: " + param + ".");
            }
            matcher.appendReplacement(pathOut, Matcher.quoteReplacement(FormDecoder.encodePathSegment(raw)));
        }
        matcher.appendTail(pathOut);
        String resolvedPath = pathOut.toString();

        // Append query parameters (preserving duplicates so Program.evaluate reports duplicate_query).
        var query = new StringJoiner("&");
        for (Inspection.Input input : op.inputs()) {
            if (!"QUERY".equals(input.source())) continue;
            List<String> values = form.get(QUERY_PREFIX + input.name());
            if (values == null || values.isEmpty()) continue;
            for (String value : values) {
                query.add(FormDecoder.encodeQueryComponent(input.name()) + "="
                        + FormDecoder.encodeQueryComponent(value));
            }
        }
        String target = query.length() == 0 ? resolvedPath : resolvedPath + "?" + query;

        // Build JSON request body (raw JSON textarea takes precedence over typed fields).
        List<Inspection.Input> bodyInputs = op.inputs().stream()
                .filter(input -> "BODY".equals(input.source()))
                .toList();
        String rawJson = firstOrNull(form, RAW_JSON_FIELD);
        if (rawJson != null && !rawJson.isBlank()) {
            var input = new Program.Input(method, target, rawJson, "application/json");
            return new BuiltRequest(input, target, rawJson, null);
        }
        if (bodyInputs.isEmpty()) {
            var input = new Program.Input(method, target, null, null);
            return new BuiltRequest(input, target, null, null);
        }

        ObjectNode node = STRICT_JSON.createObjectNode();
        for (Inspection.Input field : bodyInputs) {
            List<String> values = form.get(BODY_PREFIX + field.name());
            if (values == null || values.isEmpty()) continue;
            String raw = values.getFirst();
            String type = field.type();
            if (TEXT.equals(type)) {
                node.put(field.name(), raw);
            } else if (INTEGER.equals(type)) {
                if (raw.isBlank()) continue;
                if (!DIGITS.matcher(raw.strip()).matches()) {
                    return BuiltRequest.failed(target, "Body field '" + field.name() + "' must be an integer.");
                }
                try {
                    node.put(field.name(), Long.parseLong(raw.strip()));
                } catch (NumberFormatException e) {
                    return BuiltRequest.failed(target, "Body field '" + field.name() + "' is out of integer range.");
                }
            } else if (BOOLEAN.equals(type)) {
                if (raw.isBlank()) continue;
                if ("true".equals(raw)) {
                    node.put(field.name(), true);
                } else if ("false".equals(raw)) {
                    node.put(field.name(), false);
                } else {
                    return BuiltRequest.failed(target, "Body field '" + field.name() + "' must be true or false.");
                }
            } else {
                if (raw.isBlank()) continue;
                try {
                    JsonNode parsed = STRICT_JSON.readTree(raw);
                    if (parsed == null) {
                        return BuiltRequest.failed(target, "Body field '" + field.name() + "' must be valid JSON.");
                    }
                    node.set(field.name(), parsed);
                } catch (JsonProcessingException e) {
                    return BuiltRequest.failed(target, "Body field '" + field.name() + "' must be valid JSON.");
                }
            }
        }
        try {
            String json = STRICT_JSON.writeValueAsString(node);
            var input = new Program.Input(method, target, json, "application/json");
            return new BuiltRequest(input, target, json, null);
        } catch (JsonProcessingException e) {
            return BuiltRequest.failed(target, "Could not encode JSON request body.");
        }
    }

    private static String firstOrNull(Map<String, List<String>> form, String key) {
        List<String> values = form.get(key);
        return values == null || values.isEmpty() ? null : values.getFirst();
    }
}
