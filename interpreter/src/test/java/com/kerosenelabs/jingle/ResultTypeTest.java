package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResultTypeTest {

    @Test
    void matchesSuccessAndFailureArmsExhaustively() {
        var program = Program.parse("""
                function parseAge returns Result of Number or Text
                    accepts n as Number
                    if n is less than 0
                        return failure("Age cannot be negative")
                    else if n is greater than 150
                        return failure("Age is unrealistic")
                    else
                        return success(n)

                endpoint GET "/users"
                    allow public
                    accepts age as Number from query
                    match parseAge(age)
                        on success value
                            return {"age": value} with 200
                        on failure message
                            return {"error": message} with 400
                """);

        var ok = program.evaluate("/api/users?age=28");
        assertEquals(200, ok.response().status());
        assertEquals(28L, ok.response().body().get("age"));

        var neg = program.evaluate("/api/users?age=-1");
        assertEquals(400, neg.response().status());
        assertEquals("Age cannot be negative", neg.response().body().get("error"));

        var high = program.evaluate("/api/users?age=200");
        assertEquals(400, high.response().status());
        assertEquals("Age is unrealistic", high.response().body().get("error"));
    }

    @Test
    void supportsObjectFailurePayloadsAndSemanticModel() {
        var program = Program.parse("""
                function checkCode returns Result of Text or {"code": Text, "retryable": Boolean}
                    accepts raw as Text
                    if raw is ""
                        return failure({"code": "empty", "retryable": false})
                    else
                        return success("OK:" + raw)

                endpoint GET "/code"
                    allow public
                    accepts raw as Text from query
                    match checkCode(raw)
                        on failure err
                            return {"err": err} with 400
                        on success value
                            return {"value": value} with 200
                """);

        assertEquals(200, program.evaluate("/api/code?raw=abc").response().status());
        assertEquals("OK:abc", program.evaluate("/api/code?raw=abc").response().body().get("value"));
        var bad = program.evaluate("/api/code?raw=");
        assertEquals(400, bad.response().status());
        assertTrue(bad.response().body().get("err").toString().contains("empty"));
        assertFalse(SemanticModel.of(program).symbols().isEmpty());
    }

    @Test
    void rejectsMissingArmDuplicateArmAndWrongConstructorTypes() {
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Result of Number or Text
                    accepts n as Number
                    return success(n)
                endpoint GET "/x"
                    allow public
                    match f(1)
                        on success v
                            return {"v": v} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Result of Number or Text
                    accepts n as Number
                    return success(n)
                endpoint GET "/x"
                    allow public
                    match f(1)
                        on success v
                            return {"v": v} with 200
                        on failure e
                            return {"e": e} with 400
                        on failure e2
                            return {"e": e2} with 400
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Result of Number or Text
                    accepts n as Number
                    return success("wrong")
                endpoint GET "/x"
                    allow public
                    match f(1)
                        on success v
                            return {"v": v} with 200
                        on failure e
                            return {"e": e} with 400
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                function f returns Result of Number or Text
                    accepts n as Number
                    return failure(123)
                endpoint GET "/x"
                    allow public
                    match f(1)
                        on success v
                            return {"v": v} with 200
                        on failure e
                            return {"e": e} with 400
                """));
    }
}
