package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JavaBindingTest {
    /** The declarations inside the resource, so that tests can add to them or split them across files. */
    private static String example() throws IOException {
        String resource = Files.readString(Path.of("../docs/examples/numbers/resources/whole_numbers/whole_number.jgl"));
        return resource.substring(resource.indexOf('\n') + 1).indent(-4)
                .replace("\"/{raw}\"", "\"/whole_numbers/{raw}\"");
    }

    private static SourceError rejected(String source, String code) {
        var error = assertThrows(SourceError.class, () -> Program.parse(source));
        assertEquals(code, error.diagnostic().code(), error.getMessage());
        return error;
    }

    @Test
    void matchesTheDeclaredExceptionAndUsesTheExactLongOverload() throws Exception {
        var program = Program.parse(example());
        assertEquals(new Program.Response(200, Map.of("value", Long.MAX_VALUE)), program.get("/api/whole_numbers/" + Long.MAX_VALUE));
        assertEquals(0L, program.get("/api/whole_numbers/-7").body().get("value"));
        assertEquals(new Program.Response(400, Map.of("error", "Invalid integer")), program.get("/api/whole_numbers/oops"));
        assertNull(program.evaluate("/api/whole_numbers/oops").failure());
        var model = SemanticModel.of(program);
        assertEquals(2, model.symbols().stream().filter(s -> s.effects().contains(SemanticModel.Effect.JAVA)).count());
        assertEquals("success", model.calls().getLast().guards().getFirst().variant());
        var imported = model.symbols().getFirst();
        assertEquals("maximum", imported.name());
        assertEquals(new SemanticModel.Position(3, "    returns Number".length()), imported.extent().end());
        var payload = model.symbols().stream().filter(s -> s.kind() == SemanticModel.Kind.PAYLOAD).findFirst().orElseThrow();
        assertEquals(new SemanticModel.Position(17, 8), payload.visibility().end());
    }

    @Test
    void rejectsIncompleteDuplicatedOrDiscardedMatchesAndEscapingPayloads() throws Exception {
        var source = example();
        var missing = rejected(Files.readString(Path.of("../fixtures/invalid/missing-java-case.jgl")), "JGL115");
        assertEquals("parseInteger", missing.token());
        assertTrue(missing.getMessage().contains("InvalidInteger"));
        rejected(source.replace("on InvalidInteger", "on success duplicate"), "JGL115");
        rejected(source.replace("on InvalidInteger", "on Unexpected"), "JGL115");
        rejected(source.substring(0, source.indexOf("match parseInteger(raw)"))
                + "let n as Number be parseInteger(raw)\n    return {} with 200", "JGL115");
        rejected(source.replace("maximum(number, 0)", "maximum(parseInteger(raw), 0)"), "JGL115");
        rejected(source.replace("\"Invalid integer\"", "number"), "JGL108");
        rejected(source.replace("match parseInteger(raw)", "match maximum(1, 2)"), "JGL115");
    }

    @Test
    void checksEverySuccessResponseAndResolvesImportsAcrossFiles() throws Exception {
        String text = example();
        String library = text.substring(0, text.indexOf("endpoint"));
        String route = text.substring(text.indexOf("endpoint"));
        assertEquals(13L, Program.parseFiles(Map.of("a.jgl", """
                        import parseInteger from "./z"
                        import maximum from "./z"
                        """ + route, "z.jgl", library))
                .get("/api/whole_numbers/13").body().get("value"));
        var checker = new ResourceChecker();
        checker.type("types/value.jgl", "type Value\n    has value as Number");
        var scope = checker.newScope();
        scope.helper("lib/number.jgl", library);
        scope.definition("report.jgl", """
                import Value from "./types/value"
                import parseInteger from "./lib/number"
                import maximum from "./lib/number"
                resource Report
                """ + route.indent(4).replace("{raw}\"", "{raw}\" returns Value")
                .replace("with 400", "with 200"));
        var error = assertThrows(SourceError.class, checker::check);
        assertEquals("JGL204", error.diagnostic().code());
        assertEquals(2, error.failures().size());
    }

    @Test
    void importsAnyPublicStaticMethodWithoutHostSettings() throws Exception {
        var program = Program.parse(example().replace("java.lang.Math.max", "java.lang.Long.sum"));
        assertEquals(-7L, program.get("/api/whole_numbers/-7").body().get("value"));
        var missing = rejected(example().replace("java.lang.Math.max", "example.Missing.max"), "JGL114");
        assertTrue(missing.getMessage().contains("example.Missing is not on the classpath"), missing.getMessage());
    }

    @Test
    void rejectsWrongSignaturesAndIndirectSharedCalls() throws Exception {
        var source = example();
        rejected(source.replace("java.lang.Math.max", "java.lang.Math.pow"), "JGL114");
        rejected(source.replace("left as Number", "left as Text"), "JGL114");
        rejected(source.replace("returns Number", "returns Text"), "JGL114");
        rejected(source.replace("    fails with InvalidInteger on \"java.lang.NumberFormatException\"\n", ""), "JGL115");
        rejected(source.replace("maximum(number, 0)", "maximum(raw, 0)"), "JGL109");
        rejected(source + "let shared as Number be maximum(1, 2)\n", "JGL114");
        rejected(source + """
                function indirect returns Number
                    return maximum(1, 2)
                let shared as Number be indirect()
                """, "JGL114");
        rejected(source + "let maximum as Text be \"collision\"\n", "JGL110");
    }

    @Test
    void allowsCallsInsideLoopsAndOrdinaryHelpers() {
        var program = Program.parse("""
                import java "java.lang.Boolean.toString" as format
                    accepts value as Boolean
                    returns Text
                function show returns Text
                    accepts flag as Boolean
                    return format(flag)
                endpoint GET "/"
                    allow public
                    let results as List of Text be []
                    for each flag in [true, false] as List of Boolean
                        add show(flag) to results
                    return {"results": results} with 200
                """);
        assertEquals(java.util.List.of("true", "false"), program.get("/api").body().get("results"));
    }
}
