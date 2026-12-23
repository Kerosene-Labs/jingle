package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.ScalarType;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Tests {@link ScalarType} display spellings and strict case-sensitive name parsing.
 */
class ScalarTypeTest {

    /** Verifies that each {@link ScalarType} constant reports its canonical Jingle source spelling. */
    @Test
    void spellingsAreStable() {
        assertEquals("Text", ScalarType.TEXT.spelling());
        assertEquals("Number", ScalarType.INTEGER.spelling());
        assertEquals("Boolean", ScalarType.BOOLEAN.spelling());
        assertEquals("Email", ScalarType.EMAIL.spelling());
        assertEquals("URL", ScalarType.URL.spelling());
        assertEquals("Timestamp", ScalarType.TIMESTAMP.spelling());
        assertEquals("Decimal", ScalarType.DECIMAL.spelling());
    }

    /** Verifies that {@link ScalarType#parse} resolves every uppercase enum name. */
    @Test
    void parsesEveryName() {
        assertEquals(ScalarType.TEXT, ScalarType.parse("TEXT").get());
        assertEquals(ScalarType.INTEGER, ScalarType.parse("INTEGER").get());
        assertEquals(ScalarType.BOOLEAN, ScalarType.parse("BOOLEAN").get());
        assertEquals(ScalarType.EMAIL, ScalarType.parse("EMAIL").get());
        assertEquals(ScalarType.URL, ScalarType.parse("URL").get());
        assertEquals(ScalarType.TIMESTAMP, ScalarType.parse("TIMESTAMP").get());
        assertEquals(ScalarType.DECIMAL, ScalarType.parse("DECIMAL").get());
    }

    /** Verifies that {@code null}, empty, misspelled, and lowercase names parse to empty optionals. */
    @Test
    void missingAndUnknownNamesParseToNothing() {
        Optional<ScalarType> none = ScalarType.parse(null);
        assertTrue(!none.isPresent());
        assertTrue(!ScalarType.parse("").isPresent());
        assertTrue(!ScalarType.parse("TEXTT").isPresent());
        assertTrue(!ScalarType.parse("text").isPresent());
    }
}
