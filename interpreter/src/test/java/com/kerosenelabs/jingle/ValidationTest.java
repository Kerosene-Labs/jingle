package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class ValidationTest {

    @ParameterizedTest
    @ValueSource(strings = {"ada@example.com", "a.b+c@sub.domain.co", "user@localhost.local"})
    void acceptsValidEmails(String email) {
        assertEquals(email, Validation.email(email));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "plain", "a@@b.com", "@b.com", "a@", "a@nodot", "a@.com", "a@b.", "a@b..com", "a b@c.com"})
    void rejectsInvalidEmails(String email) {
        assertNull(Validation.email(email));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com", "http://localhost:8080/api?x=1"})
    void acceptsValidUrls(String url) {
        assertEquals(url, Validation.url(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ftp://example.com", "javascript:alert(1)", "https://", "not a url", "https://ex ample.com"})
    void rejectsInvalidUrls(String url) {
        assertNull(Validation.url(url));
    }

    @Test
    void validatesAndNormalizesTimestampsAndDecimals() {
        assertEquals("2026-12-20T12:00:00Z", Validation.timestamp("2026-12-20T12:00:00Z"));
        assertEquals("2026-12-20T12:00:00Z", Validation.timestamp("2026-12-20T12:00:00.000Z"));
        assertNull(Validation.timestamp("2026-12-20"));
        assertNull(Validation.timestamp("not-a-timestamp"));

        assertEquals("0", Validation.decimal("0"));
        assertEquals("19.99", Validation.decimal("19.99"));
        assertEquals("-123456789012345.1234", Validation.decimal("-123456789012345.1234"));
        assertNull(Validation.decimal("1.12345")); // scale > 4
        assertNull(Validation.decimal("1234567890123456")); // integer digits > 15
        assertNull(Validation.decimal("1e5")); // scientific notation
        assertNull(Validation.decimal("abc"));
    }

    @Test
    void validatesQueryAndBodyBoundariesInEndpoints() {
        var program = Program.parse("""
                endpoint POST "/signup"
                    allow public
                    accepts email as Email from body
                    accepts site as URL from body
                    accepts at as Timestamp from body
                    accepts price as Decimal from body
                    return {"email": email, "site": site, "at": at, "price": price} with 201
                endpoint GET "/lookup"
                    allow public
                    accepts email as Email from query
                    return {"email": email} with 200
                """);
        var ok = program.evaluate(new Program.Input(Program.Method.POST, "/api/signup",
                "{\"email\":\"ada@example.com\",\"site\":\"https://example.com\",\"at\":\"2026-12-20T12:00:00Z\",\"price\":\"42.50\"}",
                "application/json"));
        assertEquals(201, ok.response().status());
        assertEquals("42.50", ok.response().body().get("price"));

        var badEmail = program.evaluate(new Program.Input(Program.Method.POST, "/api/signup",
                "{\"email\":\"bad\",\"site\":\"https://example.com\",\"at\":\"2026-12-20T12:00:00Z\",\"price\":\"42.50\"}",
                "application/json"));
        assertEquals(400, badEmail.response().status());
        assertEquals("email", badEmail.failure().field());

        assertEquals(200, program.evaluate("/api/lookup?email=ada%40example.com").response().status());
        assertEquals(400, program.evaluate("/api/lookup?email=invalid").response().status());
    }

    @Test
    void validatesPersistentResourceFieldsAndDefaults() {
        var program = Program.parse("""
                resource Member
                """.replace("resource Member", """
                persistent resource Member
                    has id as UUID automatically generated
                    has email as Email required unique
                    has website as URL optional
                    has joinedAt as Timestamp default "2026-01-01T00:00:00Z"
                    has balance as Decimal default "0.00"
                    access
                        public has create
                """));
        assertEquals(1, program.models().size());
        assertEquals(4, program.models().getFirst().columns().size());

        assertThrows(SourceError.class, () -> Program.parse("""
                persistent resource Member
                    has id as UUID automatically generated
                    has email as Email default "not-an-email"
                    access
                        public has create
                """));
    }
}
