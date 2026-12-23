package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@code Optional of T} return types, {@code present}/{@code absent} constructors,
 * exhaustive {@code match} expressions, and type checking of optional match arms.
 */
class OptionalTypeTest {

    /**
     * Verifies exhaustive matching on {@code present} and {@code absent} for
     * {@code Optional of Text} and confirms semantic model symbol population.
     */
    @Test
    void matchesPresentAndAbsentExhaustively() {
        var program = Program.parse("""
                function findNickname returns Optional of Text
                    accepts name as Text
                    if name is "Ada"
                        return present("Lady Lovelace")
                    else
                        return absent

                endpoint GET "/nick"
                    allow public
                    accepts name as Text from query
                    match findNickname(name)
                        on present nick
                            return {"nick": nick} with 200
                        on absent
                            return {"error": "No nickname found"} with 404
                """);

        var found = program.evaluate("/api/nick?name=Ada");
        assertEquals(200, found.response().status());
        assertEquals("Lady Lovelace", found.response().body().get("nick"));

        var missing = program.evaluate("/api/nick?name=Bob");
        assertEquals(404, missing.response().status());
        assertEquals("No nickname found", missing.response().body().get("error"));
        assertFalse(SemanticModel.of(program).symbols().isEmpty());
    }

    /**
     * Verifies matching {@code Optional of Number} with {@code on absent} listed before
     * {@code on present} and binding the numeric payload correctly.
     */
    @Test
    void supportsOptionalLocalBindingsAndNumberPayload() {
        var program = Program.parse("""
                function doubleIfPositive returns Optional of Number
                    accepts n as Number
                    if n is greater than 0
                        return present(n times 2)
                    else
                        return absent

                endpoint GET "/double"
                    allow public
                    accepts n as Number from query
                    match doubleIfPositive(n)
                        on absent
                            return {"value": 0} with 200
                        on present doubled
                            return {"value": doubled} with 200
                """);

        assertEquals(14L, program.evaluate("/api/double?n=7").response().body().get("value"));
        assertEquals(0L, program.evaluate("/api/double?n=-3").response().body().get("value"));
    }

    /**
     * Verifies that missing {@code on absent} arms, duplicate {@code on absent} arms,
     * and mismatched {@code present(...)} payload types fail with {@link SourceError}.
     */
    @Test
    void rejectsMissingDuplicateAndMistypedOptionalCases() {
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Optional of Text
                    accepts name as Text
                    return present(name)
                endpoint GET "/x"
                    allow public
                    match f("a")
                        on present v
                            return {"v": v} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Optional of Text
                    accepts name as Text
                    return present(name)
                endpoint GET "/x"
                    allow public
                    match f("a")
                        on present v
                            return {"v": v} with 200
                        on absent
                            return {} with 404
                        on absent
                            return {} with 404
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Optional of Number
                    accepts name as Text
                    return present(name)
                endpoint GET "/x"
                    allow public
                    match f("a")
                        on present v
                            return {"v": v} with 200
                        on absent
                            return {} with 404
                """));
    }
}
