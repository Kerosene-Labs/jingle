package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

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
            """;

    @Test
    void runsBothDocumentedPrograms() throws Exception {
        var health = Program.parse(Files.readString(EXAMPLES.resolve("greeting/resources/health/health.jgl")));
        var greeting = Program.parse(Files.readString(EXAMPLES.resolve("greeting/resources/greetings/greeting.jgl")));
        assertEquals(new Program.Response(200, Map.of("ready", true)), health.get("/api/health"));
        assertEquals(new Program.Response(200, Map.of("message", "Hello, Ada", "visits", 2L)),
                greeting.get("/api/greetings/Ada?visits=2"));
        assertEquals(new Program.Response(400, Map.of("error", "Visits must be positive")),
                greeting.get("/api/greetings/Ada?visits=-1"));
        assertEquals(404, greeting.get("/api/greetings").status());
        assertEquals(404, greeting.get("/api/not-here").status());
        assertEquals(404, greeting.get("/greetings/Ada?visits=2").status());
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
                    return {"q": q} with 200""");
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
                    else
                        return {} with 400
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
                    return {"greeting":"hi \\"猫\\" # \\n 👋","ok":true} with 200""");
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
    @CsvSource({"missing-policy,JGL104,2,5", "unknown-name,JGL108,4,22", "ambiguous,JGL103,6,14",
            "reserved-name,JGL001,1,5"})
    void reportsTheOffendingToken(String fixture, String code, int line, int column) throws Exception {
        String input = Files.readString(Path.of("../fixtures/invalid/" + fixture + ".jgl"));
        var problem = assertThrows(SourceError.class, () -> Program.parse(input)).diagnostic();
        assertEquals(code, problem.code());
        assertEquals(line, problem.line());
        assertEquals(column, problem.column());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            ``                        | JGL001
            GET                       | JGL001
            endpoint GET "unclosed    | JGL002
            endpoint GET "/bad\\q"    | JGL002
            endpoint GET "/{x}/{x}"   | JGL102
            """)
    void rejectsIncompleteOrUnsupportedSource(String header, String code) {
        String body = header.startsWith("endpoint") ? "\n    allow public\n    return {} with 200" : "";
        var error = assertThrows(SourceError.class, () -> Program.parse(header + body));
        assertEquals(code, error.diagnostic().code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"endpoint GET \"/\"", "endpoint POST \"/\"",
            "endpoint GET \"/\"\nallow public\nreturn {} with 200"})
    void requiresAnIndentedEndpointBody(String source) {
        var error = assertThrows(SourceError.class, () -> Program.parse(source));
        assertEquals("JGL003", error.diagnostic().code());
    }

    @Test
    void reportsUtf16ColumnsAndSpansAfterNonBmpTextOnCrLfLines() {
        String prefix = "    return {\"👋\": ";
        String source = "endpoint GET \"/\"\r\n    allow public\r\n" + prefix + "oops} with 200";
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
            source.append("        let s").append(i).append(" as Text be s").append(i - 1).append(" + s").append(i - 1).append("\n");
        }
        for (String fields : new String[]{"\"x\": s20 + s20", "\"x\": s19, \"y\": s19"}) {
            var program = Program.parse(source + "        return {" + fields
                    + "} with 200\n    else\n        return {} with 200");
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

    @Test
    void rejectsAnOldTerminatorWhereItAppears() {
        var error = assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/"
                    allow public
                    return {} with 200
                end
                """));
        assertEquals("JGL001", error.diagnostic().code());
        assertEquals(4, error.diagnostic().line());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            """
            endpoint GET "/"
                allow public
                if true
                    return {} with 200
                else
                    return {} with 400
                end
            end
            """,
            """
            endpoint GET "/"
                allow public
                let xs as List of Integer be []
                for each x in xs
                    add x to xs
                end
                return {} with 200
            end
            """,
            """
            function same returns Text
                accepts value as Text
                return value
            end

            function other returns Text
                return "x"
            end
            """,
            """
            import java "java.lang.Long.toString" as text
                accepts value as Integer
                returns Text
            end
            """,
            """
            resource Item
                endpoint GET "/"
                    allow public
                    return {} with 200
                end
            end
            """})
    void reportsTheFirstOldTerminator(String source) {
        int first = source.lines().map(String::strip).toList().indexOf("end") + 1;
        var error = assertThrows(SourceError.class, () -> Program.parse(source));
        assertEquals("JGL001", error.diagnostic().code());
        assertEquals(first, error.diagnostic().line());
        assertEquals("end", error.token());
    }

    @Test
    void reportsAnOldTerminatorAfterAType() {
        var error = assertThrows(SourceError.class, () ->
                new ResourceChecker().type("types/value.jgl", "type Value\n    has value as Integer\nend\n"));
        assertEquals("JGL001", error.diagnostic().code());
        assertEquals(3, error.diagnostic().line());
    }

    @Test
    void allowsEndAsAName() {
        var app = Program.parse("""
                endpoint GET "/{end}"
                    allow public
                    accepts end as Text from path
                    return {"end": end} with 200
                """);
        assertEquals(Map.of("end", "x"), app.get("/api/x").body());
    }

    @Test
    void rejectsTerminalStatementsMovedAcrossABlock() {
        String source = """
                function shout returns Text
                    accepts value as Text
                    let mark as Text be "!"
                    return value + mark

                import java "java.lang.Long.parseLong" as parse
                    accepts value as Text
                    returns Integer
                    fails with Invalid on "java.lang.NumberFormatException"

                endpoint GET "/{raw}"
                    allow public
                    accepts raw as Text from path
                    let words as List of Text be []
                    for each word in [raw] as List of Text
                        let loud as Text be shout(word)
                        add loud to words
                    match parse(raw)
                        on success number
                            let small as Boolean be number is less than 10
                            if small
                                let one as Boolean be number is 1
                                if one
                                    let a as Text be "one"
                                    return {"value": a, "words": words} with 200
                                else
                                    let b as Text be "few"
                                    return {"value": b, "words": words} with 200
                            else
                                let c as Text be "many"
                                return {"value": c, "words": words} with 200
                        on Invalid
                            let d as Text be "invalid"
                            return {"error": d} with 400

                endpoint GET "/"
                    allow public
                    return {} with 200
                """;
        assertEquals(Map.of("value", "one", "words", List.of("1!")), Program.parse(source).get("/api/1").body());
        var lines = source.lines().toList();
        int moved = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.strip().startsWith("return ") && !line.strip().startsWith("add ")) continue;
            for (String changed : new String[]{"    " + line, line.substring(4)}) {
                var variant = new ArrayList<>(lines);
                variant.set(i, changed);
                String text = String.join("\n", variant);
                assertThrows(SourceError.class, () -> Program.parse(text), text);
                moved++;
            }
        }
        assertEquals(14, moved);
    }

    @Test
    void keepsLocalsVisibleUntilTheNextToken() {
        String source = """
                function first returns Text
                    accepts value as Text
                    let local as Text be value
                    return local + "!"

                function second returns Text
                    return "x"

                endpoint GET "/"
                    allow public
                    accepts q as Text from query
                    let xs as List of Text be []
                    for each x in [q] as List of Text
                        add x to xs

                    return {"xs": xs} with 200
                """;
        var symbols = SemanticModel.of(Program.parse(source)).symbols().stream()
                .collect(Collectors.toMap(SemanticModel.Symbol::name, s -> s));
        var second = new SemanticModel.Position(5, 0);
        assertEquals(second, symbols.get("local").visibility().end());
        assertEquals(second, symbols.get("value").visibility().end());
        assertEquals(new SemanticModel.Position(3, "    return local + \"!\"".length()),
                symbols.get("first").extent().end());
        assertEquals(new SemanticModel.Position(15, 4), symbols.get("x").visibility().end());
        assertEquals(new SemanticModel.Position(13, "        add x to xs".length()), symbols.get("x").extent().end());
        var afterLastLine = new SemanticModel.Position(17, 0);
        assertEquals(afterLastLine, symbols.get("xs").visibility().end());
        assertEquals(afterLastLine, symbols.get("q").visibility().end());
        assertEquals(new SemanticModel.Position(15, "    return {\"xs\": xs} with 200".length()),
                symbols.get("GET /").extent().end());
    }

    @Test
    void keepsLocalsVisibleOnAFinalBlankLine() {
        String source = """
                endpoint GET "/"
                    allow public
                    accepts q as Text from query
                    let outer as Text be q
                    if q is "a"
                        let first as Text be q
                        return {"q": first} with 200
                    else
                        let inner as Text be outer
                        return {"q": inner} with 200
                """ + "        ";
        var cursor = new SemanticModel.Position(10, 8);
        var visible = SemanticModel.of(Program.parseFiles(Map.of("a.jgl", source))).symbols().stream()
                .filter(s -> s.visibility() != null && s.visibility().contains("a.jgl", cursor))
                .map(SemanticModel.Symbol::name).toList();
        assertEquals(List.of("q", "outer", "inner"), visible);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            'function f returns Text\\n    let a as Text be "x"' | 2 | 22 | 3 | Expected 'return'.
            'endpoint GET "/"\\n    allow public\\n    if true\\n        return {} with 200' | 4 | 24 | 3 | Expected 'else'.
            'function f returns Text\\n    let xs as List of Text be []\\n    for each x in xs\\n        let y as Text be x' | 4 | 26 | 1 | Expected 'add'.
            'endpoint GET "/"\\n    allow public' | 2 | 11 | 6 | Expected let, for each, if, match or return.
            'endpoint GET "/{id}"\\n    allow public' | 2 | 11 | 6 | Declare the path input {id}.
            """)
    void reportsAnUnfinishedBlockAtItsLastToken(String block, int line, int column, int length, String message) {
        String source = block.replace("\\n", "\n");
        String next = "\n\n# Another endpoint.\nendpoint GET \"/next\"\n    allow public\n    return {} with 200\n";
        String code = message.startsWith("Declare") ? "JGL105" : "JGL001";
        var expected = new SourceError.Diagnostic(code, line, column, length, message);
        assertAll(Stream.of(source, source + "\n\n    ", source + next).map(text -> () ->
                assertEquals(expected, assertThrows(SourceError.class, () -> Program.parse(text)).diagnostic(), text)));
    }
}
