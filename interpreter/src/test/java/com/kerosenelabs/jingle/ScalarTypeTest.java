package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.ScalarType;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Check the scalar type names and their parsing from source text. */
class ScalarTypeTest {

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

    @Test
    void missingAndUnknownNamesParseToNothing() {
        Optional<ScalarType> none = ScalarType.parse(null);
        assertTrue(!none.isPresent());
        assertTrue(!ScalarType.parse("").isPresent());
        assertTrue(!ScalarType.parse("TEXTT").isPresent());
        assertTrue(!ScalarType.parse("text").isPresent());
    }
}
