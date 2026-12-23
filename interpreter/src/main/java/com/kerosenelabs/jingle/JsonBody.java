package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.kerosenelabs.jingle.Ast.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Decode only declared fields. The checked type bounds recursion and no input is coerced. */
final class JsonBody {
    private static final Pattern JSON = Pattern.compile(
            "(?i)application/json(?:\\s*;\\s*charset\\s*=\\s*(?:utf-8|\"utf-8\"))?");
    private static final JsonFactory FACTORY = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private int remaining = 10_000;

    /**
     * Checks whether the HTTP {@code Content-Type} header denotes {@code application/json} (optionally UTF-8).
     *
     * @param contentType raw {@code Content-Type} header value, or {@code null}
     * @return {@code true} if the content type is supported for JSON body parsing
     */
    static boolean supports(String contentType) {
        return contentType != null && JSON.matcher(contentType.strip()).matches();
    }

    /**
     * Parses a JSON object request body and binds only declared {@link Source#BODY} endpoint inputs.
     *
     * @param inputs declared endpoint input bindings
     * @param body   raw request body string, or {@code null} when absent
     * @return mutable map of bound body input values keyed by input name
     * @throws Request.BadInput on malformed JSON, unknown fields, missing required inputs, or invalid values
     */
    static Map<String, Object> bind(List<Binding> inputs, String body) {
        var fields = new LinkedHashMap<String, Type>();
        var optional = new java.util.HashSet<String>();
        for (var input : inputs) {
            if (input.source() != Source.BODY) continue;
            fields.put(input.name().text(), input.type());
            if (input.optional()) optional.add(input.name().text());
        }
        if (body == null || body.isEmpty()) {
            for (String name : fields.keySet()) {
                if (!optional.contains(name)) throw new Request.BadInput("missing_input", name);
            }
            return new HashMap<>();
        }
        try (var parser = FACTORY.createParser(body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) throw new Request.BadInput("invalid_body");
            var locals = new JsonBody().object(parser, fields, null, optional);
            if (parser.nextToken() != null) throw new Request.BadInput("invalid_body");
            return locals;
        } catch (IOException invalid) {
            throw new Request.BadInput("invalid_body");
        }
    }

    /**
     * Parses a JSON object matching {@code fields}, rejecting unknown keys, duplicate keys, missing
     * required keys, and any uncoerced value mismatches.
     *
     * @param parser   streaming JSON parser positioned at {@code START_OBJECT}
     * @param fields   expected field names mapped to their declared types
     * @param owner    enclosing top-level input name for error attribution, or {@code null} at root
     * @param optional field names allowed to be absent at this object level
     * @return decoded field values keyed by field name
     * @throws IOException      if Jackson encounters malformed JSON
     * @throws Request.BadInput on unknown fields, missing required fields, or invalid values
     */
    private Map<String, Object> object(JsonParser parser, Map<String, Type> fields, String owner, Set<String> optional) throws IOException {
        var result = new LinkedHashMap<String, Object>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (!parser.hasToken(JsonToken.FIELD_NAME)) throw new Request.BadInput("invalid_body");
            String key = parser.currentName();
            Type type = fields.get(key);
            if (type == null) throw new Request.BadInput("unknown_body_field", owner);
            parser.nextToken();
            result.put(key, value(parser, type, owner == null ? key : owner));
        }
        for (String key : fields.keySet()) {
            if (!result.containsKey(key) && !optional.contains(key)) throw new Request.BadInput("missing_input", owner == null ? key : owner);
        }
        return result;
    }

    /**
     * Parses a single JSON value strictly against {@code type}, decrementing the node budget to bound
     * total decoded elements. Rejects NUL characters and unpaired UTF-16 surrogates in {@code Text} values.
     *
     * @param parser streaming JSON parser positioned at the value token
     * @param type   expected Jingle type
     * @param field  top-level input name used in failure payloads
     * @return decoded runtime value
     * @throws IOException      if Jackson encounters malformed JSON
     * @throws Request.BadInput on {@code collection_limit} or {@code invalid_input}
     */
    private Object value(JsonParser parser, Type type, String field) throws IOException {
        if (--remaining < 0) throw new Request.BadInput("collection_limit", field);
        if (type == Scalar.TEXT && parser.hasToken(JsonToken.VALUE_STRING)) {
            String text = parser.getText();
            if (text.indexOf('\0') < 0 && text.codePoints().noneMatch(c -> c >= 0xd800 && c <= 0xdfff)) return text;
        } else if ((type == Scalar.EMAIL || type == Scalar.URL || type == Scalar.TIMESTAMP || type == Scalar.DECIMAL)
                && parser.hasToken(JsonToken.VALUE_STRING)) {
            String valid = Validation.validate((Scalar) type, parser.getText());
            if (valid != null) return valid;
        } else if (type == Scalar.INTEGER && parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
            return parser.getLongValue();
        } else if (type == Scalar.BOOLEAN && parser.currentToken() != null && parser.currentToken().isBoolean()) {
            return parser.getBooleanValue();
        } else if (type instanceof ObjectType object && parser.hasToken(JsonToken.START_OBJECT)) {
            return object(parser, object.fields(), field, Set.of());
        } else if (type instanceof ListType list && parser.hasToken(JsonToken.START_ARRAY)) {
            var items = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_ARRAY) items.add(value(parser, list.element(), field));
            return List.copyOf(items);
        }
        throw new Request.BadInput("invalid_input", field);
    }
}
