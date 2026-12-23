package com.kerosenelabs.jingle.ui;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Strict, bounded {@code application/x-www-form-urlencoded} decoder. */
final class FormDecoder {
    static final int MAX_BYTES = 1_048_576;
    private static final Pattern FORM_URLENCODED = Pattern.compile(
            "(?i)application/x-www-form-urlencoded(?:\\s*;\\s*charset\\s*=\\s*(?:utf-8|\"utf-8\"))?");

    /** Utility class; not instantiable. */
    private FormDecoder() {}

    /** Runtime failure carrying the HTTP status code for malformed, oversized, or unsupported form inputs. */
    static final class FormException extends RuntimeException {
        private final int status;

        /**
         * Creates a form decoding exception with an HTTP status code and user-facing message.
         *
         * @param status  HTTP status code (e.g. {@code 400}, {@code 413}, {@code 415})
         * @param message error description
         */
        FormException(int status, String message) {
            super(message);
            this.status = status;
        }

        /**
         * Returns the HTTP status code associated with this decoding failure.
         *
         * @return HTTP status code
         */
        int status() {
            return status;
        }
    }

    /**
     * Decodes a URL-encoded form body into an unmodifiable map of field names to value lists.
     *
     * @param body        raw request body
     * @param contentType request {@code Content-Type} header
     * @return decoded form parameters
     * @throws FormException if the body exceeds {@link #MAX_BYTES}, uses an unsupported media type, or is malformed
     */
    static Map<String, List<String>> decode(String body, String contentType) {
        if (body == null || body.isEmpty()) {
            return Map.of();
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new FormException(413, "That's too much to send at once. Shorten it and try again.");
        }
        if (contentType == null || !FORM_URLENCODED.matcher(contentType.strip()).matches()) {
            throw new FormException(415, "Expected Content-Type: application/x-www-form-urlencoded.");
        }
        var result = new LinkedHashMap<String, List<String>>();
        int start = 0;
        int len = body.length();
        while (start <= len) {
            int amp = body.indexOf('&', start);
            int end = amp < 0 ? len : amp;
            if (end > start) {
                String pair = body.substring(start, end);
                int eq = pair.indexOf('=');
                String rawKey = eq < 0 ? pair : pair.substring(0, eq);
                String rawValue = eq < 0 ? "" : pair.substring(eq + 1);
                String key = decodeComponent(rawKey, true);
                String value = decodeComponent(rawValue, true);
                if (!key.isEmpty()) {
                    result.computeIfAbsent(key, ignored -> new ArrayList<>()).add(value);
                }
            }
            if (amp < 0) break;
            start = amp + 1;
        }
        var frozen = new LinkedHashMap<String, List<String>>();
        result.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
        return Collections.unmodifiableMap(frozen);
    }

    /**
     * Percent-decodes a single URL path segment as strict UTF-8 without treating {@code '+'} as a space.
     *
     * @param raw raw path segment
     * @return decoded segment text
     * @throws FormException if percent-encoding or UTF-8 bytes are invalid
     */
    static String decodePathSegment(String raw) {
        return decodeComponent(raw, false);
    }

    /**
     * Strictly percent-decodes a form or path component as UTF-8, rejecting truncated escapes,
     * invalid hex digits, and malformed UTF-8 byte sequences.
     *
     * @param raw         raw encoded string
     * @param plusAsSpace whether {@code '+'} decodes to a space character
     * @return decoded text
     * @throws FormException with status {@code 400} on invalid percent-encoding or UTF-8
     */
    private static String decodeComponent(String raw, boolean plusAsSpace) {
        if (raw.isEmpty()) return "";
        if (!raw.contains("%") && (!plusAsSpace || !raw.contains("+"))) {
            return raw;
        }
        var bytes = new ByteArrayOutputStream(raw.length());
        for (int i = 0; i < raw.length();) {
            char ch = raw.charAt(i);
            if (plusAsSpace && ch == '+') {
                bytes.write(' ');
                i++;
            } else if (ch == '%') {
                if (i + 2 >= raw.length()) {
                    throw new FormException(400, "Invalid percent-encoding.");
                }
                char c1 = raw.charAt(i + 1);
                char c2 = raw.charAt(i + 2);
                int hi = hexDigit(c1);
                int lo = hexDigit(c2);
                if (hi < 0 || lo < 0) {
                    throw new FormException(400, "Invalid percent-encoding.");
                }
                bytes.write((hi << 4) | lo);
                i += 3;
            } else {
                int next = i + 1;
                while (next < raw.length()) {
                    char n = raw.charAt(next);
                    if (n == '%' || (plusAsSpace && n == '+')) break;
                    next++;
                }
                bytes.writeBytes(raw.substring(i, next).getBytes(StandardCharsets.UTF_8));
                i = next;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray()))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new FormException(400, "Invalid UTF-8 sequence.");
        }
    }

    /**
     * Converts a single ASCII hexadecimal digit character to its integer value ({@code 0..15}).
     *
     * @param ch candidate hex digit
     * @return numeric value {@code 0..15}, or {@code -1} if not a valid hex digit
     */
    private static int hexDigit(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        if (ch >= 'a' && ch <= 'f') return ch - 'a' + 10;
        if (ch >= 'A' && ch <= 'F') return ch - 'A' + 10;
        return -1;
    }

    /**
     * Percent-encodes a UTF-8 value for safe use in a URL path segment or query parameter, leaving
     * only RFC 3986 unreserved characters literal.
     *
     * @param value plain string value
     * @return percent-encoded string
     */
    static String encodeComponent(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        var out = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%');
                out.append(HEX[c >>> 4]);
                out.append(HEX[c & 0x0F]);
            }
        }
        return out.toString();
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
}
