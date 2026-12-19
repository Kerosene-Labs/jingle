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

    private FormDecoder() {}

    static final class FormException extends RuntimeException {
        private final int status;

        FormException(int status, String message) {
            super(message);
            this.status = status;
        }

        int status() {
            return status;
        }
    }

    static Map<String, List<String>> decode(String body, String contentType) {
        if (body == null || body.isEmpty()) {
            return Map.of();
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new FormException(413, "Form body exceeds the 1 MiB limit.");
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

    static String decodePathSegment(String raw) {
        return decodeComponent(raw, false);
    }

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

    private static int hexDigit(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        if (ch >= 'a' && ch <= 'f') return ch - 'a' + 10;
        if (ch >= 'A' && ch <= 'F') return ch - 'A' + 10;
        return -1;
    }

    static String encodePathSegment(String value) {
        return encodeUnreserved(value);
    }

    static String encodeQueryComponent(String value) {
        return encodeUnreserved(value);
    }

    private static String encodeUnreserved(String value) {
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
