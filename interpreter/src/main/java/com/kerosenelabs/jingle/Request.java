package com.kerosenelabs.jingle;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record Request(List<String> segments, Map<String, String> query) {
    public static final class BadInput extends RuntimeException {
        private final Program.Failure failure;

        BadInput(String code) {
            this(code, null);
        }

        BadInput(String code, String field) {
            failure = new Program.Failure(code, field);
        }

        Program.Failure failure() {
            return failure;
        }
    }

    public static Request parse(String target) {
        if (target == null || target.length() > 8192 || !target.startsWith("/") || target.contains("#")
                || target.chars().anyMatch(c -> c <= ' ' || c == 127)) {
            throw new BadInput("invalid_target");
        }
        int question = target.indexOf('?');
        String path = question < 0 ? target : target.substring(0, question);
        List<String> segments = new ArrayList<>();
        if (!path.equals("/")) {
            for (String raw : path.substring(1).split("/", -1)) {
                String part = decode(raw);
                if (part.isEmpty() || part.equals(".") || part.equals("..")
                        || part.contains("/") || part.contains("\\") || part.indexOf('\0') >= 0) {
                    throw new BadInput("invalid_path");
                }
                segments.add(part);
            }
        }

        Map<String, String> query = new HashMap<>();
        if (question >= 0 && question < target.length() - 1) {
            for (String pair : target.substring(question + 1).split("&", -1)) {
                int equals = pair.indexOf('=');
                if (equals <= 0) {
                    throw new BadInput("invalid_query");
                }
                String key = decode(pair.substring(0, equals).replace('+', ' '));
                String value = decode(pair.substring(equals + 1).replace('+', ' '));
                if (key.indexOf('\0') >= 0 || value.indexOf('\0') >= 0) {
                    throw new BadInput("invalid_query");
                }
                if (query.putIfAbsent(key, value) != null) {
                    throw new BadInput("duplicate_query");
                }
            }
        }
        return new Request(List.copyOf(segments), Map.copyOf(query));
    }

    // Decode once, after splitting delimiters. Reject malformed UTF-8 rather than replacing bytes.
    private static String decode(String raw) {
        if (!raw.contains("%")) {
            return raw;
        }
        var bytes = new ByteArrayOutputStream();
        for (int i = 0; i < raw.length();) {
            if (raw.charAt(i) != '%') {
                int next = raw.indexOf('%', i);
                int end = next < 0 ? raw.length() : next;
                bytes.writeBytes(raw.substring(i, end).getBytes(StandardCharsets.UTF_8));
                i = end;
            } else {
                if (i + 2 >= raw.length() || raw.charAt(i + 1) > 127 || raw.charAt(i + 2) > 127) {
                    throw new BadInput("invalid_encoding");
                }
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new BadInput("invalid_encoding");
                }
                bytes.write(hi * 16 + lo);
                i += 3;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new BadInput("invalid_encoding");
        }
    }

    static Object convert(Ast.Scalar type, String name, String raw) {
        if (raw == null) {
            throw new BadInput("missing_input", name);
        }
        return switch (type) {
            case TEXT -> {
                if (raw.indexOf('\0') >= 0) throw new BadInput("invalid_input", name);
                yield raw;
            }
            case EMAIL, URL, TIMESTAMP, DECIMAL -> {
                String valid = Validation.validate(type, raw);
                if (valid == null) throw new BadInput("invalid_input", name);
                yield valid;
            }
            case BOOLEAN -> switch (raw) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new BadInput("invalid_input", name);
            };
            case INTEGER -> {
                if (!raw.matches("-?[0-9]+")) {
                    throw new BadInput("invalid_input", name);
                }
                try {
                    yield Long.parseLong(raw);
                } catch (NumberFormatException e) {
                    throw new BadInput("invalid_input", name);
                }
            }
        };
    }
}
