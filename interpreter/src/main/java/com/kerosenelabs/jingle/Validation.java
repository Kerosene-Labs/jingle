package com.kerosenelabs.jingle;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * Shared boundary validation for Jingle's built-in validated scalar types:
 * {@code Email}, {@code URL}, {@code Timestamp}, and {@code Decimal}.
 */
public final class Validation {
    /** Maximum allowed length of a validated {@code Email} address (RFC 5321). */
    public static final int MAX_EMAIL_LENGTH = 254;
    /** Maximum allowed length of a validated {@code URL} string. */
    public static final int MAX_URL_LENGTH = 2048;
    /** Maximum total decimal digits allowed in a {@code Decimal} value ({@code numeric(19, 4)}). */
    public static final int MAX_DECIMAL_PRECISION = 19;
    /** Maximum fractional digits allowed in a {@code Decimal} value ({@code numeric(19, 4)}). */
    public static final int MAX_DECIMAL_SCALE = 4;

    private static final Pattern DECIMAL_TEXT = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");

    /** Prevents instantiation of this validation utility. */
    private Validation() {}

    /**
     * Validates an {@code Email} value against length, whitespace, and {@code local@domain.tld} syntax rules.
     *
     * @param raw candidate email address
     * @return {@code raw} if valid, or {@code null} otherwise
     */
    public static String email(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_EMAIL_LENGTH) return null;
        if (hasWhitespaceOrControl(raw)) return null;
        int at = raw.indexOf('@');
        if (at <= 0 || at != raw.lastIndexOf('@') || at == raw.length() - 1) return null;
        String domain = raw.substring(at + 1);
        int dot = domain.indexOf('.');
        if (dot <= 0 || domain.endsWith(".") || domain.contains("..")) return null;
        return raw;
    }

    /**
     * Validates a {@code URL} value, requiring an {@code http} or {@code https} URI with a non-blank host.
     *
     * @param raw candidate URL string
     * @return {@code raw} if valid, or {@code null} otherwise
     */
    public static String url(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_URL_LENGTH) return null;
        if (hasWhitespaceOrControl(raw)) return null;
        try {
            var uri = new URI(raw);
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equals("http") && !scheme.equals("https"))) return null;
            if (uri.getHost() == null || uri.getHost().isBlank()) return null;
            return raw;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /**
     * Validates and normalizes an ISO-8601 UTC {@code Timestamp} value via {@link Instant#parse(CharSequence)}.
     *
     * @param raw candidate timestamp string
     * @return canonical ISO-8601 instant string, or {@code null} if invalid
     */
    public static String timestamp(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Instant.parse(raw).toString();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * Validates and normalizes a {@code Decimal} string fitting within {@code numeric(19, 4)} bounds.
     *
     * @param raw candidate decimal text
     * @return plain decimal string representation, or {@code null} if invalid or out of range
     */
    public static String decimal(String raw) {
        if (raw == null || raw.isBlank() || !DECIMAL_TEXT.matcher(raw).matches()) return null;
        try {
            BigDecimal value = new BigDecimal(raw);
            if (value.scale() > MAX_DECIMAL_SCALE || value.precision() > MAX_DECIMAL_PRECISION) return null;
            // Ensure integer digits also fit within numeric(19, 4) -> max 15 integer digits.
            if (value.precision() - value.scale() > MAX_DECIMAL_PRECISION - MAX_DECIMAL_SCALE) return null;
            return value.toPlainString();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Validates and normalizes a string value for a validated {@link Ast.Scalar} type.
     *
     * @param type scalar type to validate against
     * @param raw  candidate string value
     * @return normalized valid value, or {@code null} if invalid
     */
    static String validate(Ast.Scalar type, String raw) {
        return switch (type) {
            case EMAIL -> email(raw);
            case URL -> url(raw);
            case TIMESTAMP -> timestamp(raw);
            case DECIMAL -> decimal(raw);
            default -> raw;
        };
    }

    /**
     * Validates and normalizes a string value for a persistent storage column type.
     *
     * @param type storage column type
     * @param raw  candidate string value
     * @return normalized valid value, or {@code null} if invalid
     */
    static String validate(Storage.Type type, String raw) {
        return switch (type) {
            case EMAIL -> email(raw);
            case URL -> url(raw);
            case TIMESTAMP -> timestamp(raw);
            case DECIMAL -> decimal(raw);
            default -> raw;
        };
    }

    /**
     * Reports whether {@code value} contains any ASCII control character, space, or DEL (127).
     *
     * @param value string to inspect
     * @return {@code true} if any character is {@code <= ' '} or {@code 127}
     */
    private static boolean hasWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= ' ' || c == 127) return true;
        }
        return false;
    }
}
