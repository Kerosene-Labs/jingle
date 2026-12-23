package com.kerosenelabs.jingle;

import java.util.Optional;

/**
 * Canonical scalar types exposed by Jingle's inspection and API contracts.
 * Consumers such as the web console switch on this enum instead of matching raw strings.
 */
public enum ScalarType {
    /** UTF-8 text scalar ({@code Text}). */
    TEXT("Text"),
    /** Signed 64-bit integer scalar ({@code Number}). */
    INTEGER("Number"),
    /** Boolean scalar ({@code Boolean}). */
    BOOLEAN("Boolean"),
    /** Validated email address scalar ({@code Email}). */
    EMAIL("Email"),
    /** Validated HTTP/HTTPS URL scalar ({@code URL}). */
    URL("URL"),
    /** Validated ISO-8601 UTC timestamp scalar ({@code Timestamp}). */
    TIMESTAMP("Timestamp"),
    /** Validated fixed-precision decimal scalar ({@code Decimal}). */
    DECIMAL("Decimal");

    private final String spelling;

    /**
     * Creates a scalar type with its canonical Jingle source spelling.
     *
     * @param spelling Jingle source type name
     */
    ScalarType(String spelling) {
        this.spelling = spelling;
    }

    /**
     * Returns the human-readable Jingle type name (e.g. {@code "Number"} for {@link #INTEGER}).
     *
     * @return canonical Jingle source spelling
     */
    public String spelling() {
        return spelling;
    }

    /**
     * Parses an inspection scalar type name (enum constant name such as {@code "EMAIL"}), or returns
     * empty for {@code null} or non-scalar type names.
     *
     * @param name candidate enum name
     * @return matching {@link ScalarType}, or empty if none matches
     */
    public static Optional<ScalarType> parse(String name) {
        if (name == null) return Optional.empty();
        for (var value : values()) {
            if (value.name().equals(name)) return Optional.of(value);
        }
        return Optional.empty();
    }
}
