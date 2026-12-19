package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ProgramTest {
    private static final Path EXAMPLES = Path.of("../docs/examples");
    private static final String HELLO = """
            endpoint GET "/hello/{who}"
                allow public
                accepts who as Text from path
                accepts formal as Boolean from query
                let suffix as Text be "!" # a comment
                if formal
                    return {"value": "Welcome " + who + suffix} with 200
                else
                    return {"value": "Hi " + who, "formal": formal} with 200
                end
            end
            """;

    @Test
    void runsBothDocumentedPrograms() throws Exception {
        var health = Program.parse(Files.readString(EXAMPLES.resolve("health.jgl")));
        var greeting = Program.parse(Files.readString(EXAMPLES.resolve("greeting.jgl")));
        assertEquals(new Program.Response(200, Map.of("ready", true)), health.get("/api/health"));
        assertEquals(health.get("/api/health"), greeting.get("/api/health"));
        assertEquals(new Program.Response(200, Map.of("message", "Hello, Ada", "visits", 2L)),
                greeting.get("/api/hello/Ada?visits=2"));
        assertEquals(new Program.Response(400, Map.of("error", "Visits must be positive")),
                greeting.get("/api/hello/Ada?visits=-1"));
        assertEquals(404, greeting.get("/api/hello").status());
        assertEquals(404, greeting.get("/api/not-here").status());
        assertEquals(404, greeting.get("/health").status());
        assertEquals(404, greeting.get("/hello/Ada?visits=2").status());
        assertEquals(404, greeting.get("/").status());
    }

    @Test
    void decodesOnlyOnceAndKeepsPathPlusLiteral() {
        var app = Program.parse(HELLO.replace("\n", "\r\n"));
        assertEquals(Map.of("value", "Welcome é+%2F!"), app.get("/api/hello/%C3%A9+%252F?formal=true").body());
        assertEquals(Map.of("value", "Hi A B", "formal", false), app.get("/api/hello/A%20B?formal=false").body());
        var echo = Program.parse("""
                endpoint GET "/"
                    allow public
                    accepts q as Text from query
                    return {"q": q} with 200
                end""");
        assertEquals("a b+c&d", echo.get("/api?q=a+b%2Bc%26d").body().get("q"));
        assertEquals("x=y?z", echo.get("/api?q=x=y?z").body().get("q"));
        assertEquals("", echo.get("/api?q=").body().get("q"));
        assertEquals("invalid_query", echo.get("/api?q").body().get("code"));
        assertEquals("duplicate_query", echo.get("/api?q=1&%71=2").body().get("code"));
        assertEquals(404, echo.get("/?q=test").status());
        assertEquals(400, echo.get("/api/").status());
    }

    @Test
    void interpretsBothSidesOfTypedComparisonsAndNestedBranches() {
        var app = Program.parse("""
                endpoint GET "/{id}"
                    allow public
                    accepts id as Integer from path
                    let positive as Boolean be id is greater than 0
                    if positive
                        let found as Boolean be id is 42
                        if found
                            return {"id": id, "other": id is not 42} with 200
                        else
                            return {"message": "unknown"} with 404
                        end
                    else
                        return {} with 400
                    end
                end
                """);
        assertEquals(Map.of("id", 42L, "other", false), app.get("/api/42").body());
        assertEquals(404, app.get("/api/9223372036854775807").status());
        assertEquals(400, app.get("/api/-9223372036854775808").status());
        assertEquals("invalid_input", app.get("/api/9223372036854775808").body().get("code"));
        assertEquals(400, app.get("/api/+1").status());
    }

    @Test
    void handlesEscapesUnicodeCommentsAndOptionalFinalNewline() {
        var app = Program.parse("""
                # a blank line follows

                endpoint GET "/"
                    allow public # comment
                    return {"greeting":"hi \\"猫\\" # \\n 👋","ok":true} with 200
                end""");
        assertEquals("hi \"猫\" # \n 👋", app.get("/api").body().get("greeting"));
        assertEquals("/api", Inspection.of(app).routes().getFirst().path());
        assertEquals("/api/hello/{who}", Inspection.of(Program.parse(HELLO)).routes().getFirst().path());
    }

    @ParameterizedTest
    @CsvSource({
            "/api/hello/A,missing_input",
            "/api/hello/A?formal=yes,invalid_input",
            "/api/hello/A?formal=true&formal=false,duplicate_query",
            "/api/hello/A?formal=true&other=no,unknown_query",
            "/api/hello/A?formal,invalid_query",
            "/api/hello/A?formal=,invalid_input",
            "/hello/A B?formal=true,invalid_target",
            "/api/hello/A B?formal=true,invalid_target",
            "/hello/A?formal=true#fragment,invalid_target",
            "/api/hello/A?formal=true#fragment,invalid_target",
            "/api/hello/%４１?formal=true,invalid_encoding",
            "/api/hello/%5C?formal=true,invalid_path",
            "/api/hello/%2F?formal=true,invalid_path",
            "/api/hello/%2e%2E?formal=true,invalid_path",
            "/api/hello/%FF?formal=true,invalid_encoding",
            "/api/hello/%?formal=true,invalid_encoding",
            "/api/hello/%xz?formal=true,invalid_encoding"
    })
    void rejectsBadRequests(String target, String code) {
        var result = Program.parse(HELLO).get(target);
        assertEquals(400, result.status());
        assertEquals(code, result.body().get("code"));
    }

    @ParameterizedTest
    @CsvSource({"missing-policy,JGL104,2,5", "unknown-name,JGL108,4,22", "ambiguous,JGL103,7,14",
            "reserved-name,JGL001,1,5"})
    void reportsTheOffendingToken(String fixture, String code, int line, int column) throws Exception {
        String input = Files.readString(Path.of("../fixtures/invalid/" + fixture + ".jgl"));
        var problem = assertThrows(SourceError.class, () -> Program.parse(input)).diagnostic();
        assertEquals(code, problem.code());
        assertEquals(line, problem.line());
        assertEquals(column, problem.column());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "GET", "endpoint GET \"/\"", "endpoint GET \"unclosed",
            "endpoint GET \"/bad\\q\"", "endpoint POST \"/\"",
            "endpoint GET \"/\"\nallow public\nreturn {} with 200", "endpoint GET \"/{x}/{x}\""})
    void rejectsIncompleteOrUnsupportedSource(String source) {
        assertThrows(SourceError.class, () -> Program.parse(source));
    }

    @Test
    void reportsUtf16ColumnsAndSpansAfterNonBmpTextOnCrLfLines() {
        String prefix = "    return {\"👋\": ";
        String source = "endpoint GET \"/\"\r\n    allow public\r\n" + prefix + "oops} with 200\r\nend";
        var problem = assertThrows(SourceError.class, () -> Program.parse(source)).diagnostic();
        assertEquals("JGL108", problem.code());
        assertEquals(3, problem.line());
        assertEquals(prefix.length() + 1, problem.column());
        assertEquals(4, problem.length());
    }

    @Test
    void limitsTextExpansionAndOnlyEvaluatesTheChosenBranch() {
        StringBuilder source = new StringBuilder("""
                endpoint GET "/"
                    allow public
                    accepts expand as Boolean from query
                    if expand
                        let s0 as Text be "x"
                """);
        for (int i = 1; i <= 20; i++) {
            source.append("let s").append(i).append(" as Text be s").append(i - 1).append(" + s").append(i - 1).append("\n");
        }
        for (String fields : new String[]{"\"x\": s20 + s20", "\"x\": s19, \"y\": s19"}) {
            var program = Program.parse(source + "return {" + fields + "} with 200\nelse\nreturn {} with 200\nend\nend");
            assertEquals(new Program.Response(500, Map.of("code", "text_limit")), program.get("/api?expand=true"));
            assertEquals(new Program.Response(200, Map.of()), program.get("/api?expand=false"));
        }
    }

    @Test
    void consistentlyReservesDeclarationKeywordsInBindingsAndPathParameters() {
        for (var word : new String[]{"resource", "type", "has", "function", "returns", "for", "each", "in", "add", "to", "List", "of"}) {
            var declaration = assertThrows(SourceError.class, () -> Program.parse("let " + word + " as Integer be 1\n" + HELLO));
            assertEquals("JGL001", declaration.diagnostic().code());
            var parameter = assertThrows(SourceError.class, () -> Program.parse(HELLO.replace("{who}", "{" + word + "}")));
            assertEquals("JGL101", parameter.diagnostic().code());
        }
    }

    @Test
    void checksNamesTypesAndControlFlowBeforeExecution() {
        for (String invalid : new String[]{
                HELLO + HELLO,
                HELLO.replace("allow public", "allow private"),
                HELLO.replace("accepts who", "accepts someone"),
                HELLO.replace("who as Text from path", "who as Text from query"),
                HELLO.replace("let suffix", "let who"),
                HELLO.replace("if formal", "if who"),
                HELLO.replace("if formal", "if formal is 1"),
                HELLO.replace("if formal", "if formal is greater than true"),
                HELLO.replace(" + suffix", " + formal"),
                HELLO.replace("else", ""),
                HELLO.replace("with 200", "with 201"),
                HELLO.replace("\"formal\": formal", "\"value\": false"),
                HELLO.replace("\"formal\": formal", "\"formal\": 9223372036854775808"),
                HELLO.replace("else", "else\n        let field as Text be neverDeclared")
        }) {
            assertThrows(SourceError.class, () -> Program.parse(invalid), invalid);
        }
    }

    @Test
    void isolatesVariablesBetweenConcurrentRequests() {
        var app = Program.parse(HELLO);
        IntStream.range(0, 200).parallel().forEach(i -> {
            var result = app.get("/api/hello/" + i + "?formal=" + (i % 2 == 0));
            assertEquals(i % 2 == 0 ? "Welcome " + i + "!" : "Hi " + i, result.body().get("value"));
        });
    }

    @Test
    void outcomesNameTheEndpointAndSeparateRuntimeFailuresFromReturnedErrors() {
        var program = Program.parse("""
                endpoint GET "/hello/{name}"
                    allow public
                    accepts name as Text from path
                    accepts visits as Integer from query
                    return {"code": name} with 400
                end
                """);
        var returned = program.evaluate("/api/hello/private?visits=1");
        assertEquals("GET /hello/{name}", returned.endpoint());
        assertNull(returned.failure());
        assertEquals(400, returned.response().status());
        var invalid = program.evaluate("/api/hello/private?visits=private");
        assertEquals("GET /hello/{name}", invalid.endpoint());
        assertEquals(new Program.Failure("invalid_input", "visits"), invalid.failure());
        var missing = program.evaluate("/api/private");
        assertNull(missing.endpoint());
        assertEquals(new Program.Failure("not_found", null), missing.failure());
        var unprefixed = program.evaluate("/hello/private?visits=1");
        assertNull(unprefixed.endpoint());
        assertEquals(404, unprefixed.response().status());
        assertEquals(new Program.Failure("not_found", null), unprefixed.failure());
    }
}
