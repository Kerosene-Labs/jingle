package com.kerosenelabs.jingle;

import java.util.Optional;

/**
 * Canonical scalar types exposed by Jingle's inspection and API contracts.
 * Consumers such as the web console switch on this enum instead of matching raw strings.
 */
public enum ScalarType {
    TEXT("Text"),
    INTEGER("Number"),
    BOOLEAN("Boolean"),
    EMAIL("Email"),
    URL("URL"),
    TIMESTAMP("Timestamp"),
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

    /** Human-readable Jingle type name (e.g. {@code "Number"} for {@link #INTEGER}). */
    public String spelling() {
        return spelling;
    }

    /** Parse an inspection scalar type name (enum name such as {@code "EMAIL"}), or empty for non-scalars. */
    public static Optional<ScalarType> parse(String name) {
        if (name == null) return Optional.empty();
        for (var value : values()) {
            if (value.name().equals(name)) return Optional.of(value);
        }
        return Optional.empty();
    }
}
