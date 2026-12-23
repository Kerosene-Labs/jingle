package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests multi-file project parsing ({@link Program#parseFiles}), cross-file helper
 * resolution, conflict/cycle diagnostics, call bounds, and {@code web resource} opt-in.
 */
class ProjectTest {
    /** Sample public {@code GET /{who}} endpoint delegating to {@code decorate(who, suffix)}. */
    private static final String ROUTE = """
            endpoint GET "/{who}"
                allow public
                accepts who as Text from path
                return {"value": decorate(who, suffix)} with 200""";

    /**
     * Verifies forward references across multiple imported files and confirms that
     * concurrent parallel requests remain isolated.
     */
    @Test
    void resolvesLaterDefinitionsAcrossFilesAndIsolatesCalls() {
        var program = Program.parseFiles(Map.of(
                "a.jgl", "import decorate from \"./c\"\nimport suffix from \"./b\"\n" + ROUTE,
                "b.jgl", "import ending from \"./d\"\nlet suffix as Text be ending()",
                "c.jgl", """
                        import welcome from "./d"
                        function decorate returns Text
                            accepts first as Text
                            accepts second as Text
                            return welcome(first) + second
                        """,
                "d.jgl", """
                        function welcome returns Text
                            accepts who as Text
                            return prefix + who
                        function ending returns Text
                            return "!"
                        let prefix as Text be "Hi "
                        """));
        IntStream.range(0, 200).parallel().forEach(i ->
                assertEquals(Map.of("value", "Hi " + i + "!"), program.get("/api/" + i).body()));
    }

    /**
     * Verifies that helpers declared after an endpoint are visible to it and that
     * function parameters shadow shared declarations of the same name.
     */
    @Test
    void allowsHelpersAfterAnEndpointAndKeepsLocalNamesLocal() {
        var program = Program.parse(ROUTE + "\n" + """
                function decorate returns Text
                    accepts who as Text
                    accepts suffix as Text
                    return who + suffix
                let suffix as Text be "!"
                """);
        assertEquals("Ada!", program.get("/api/Ada").body().get("value"));
    }

    /**
     * Verifies that conflicting route declarations report {@code JGL103} naming both
     * file locations deterministically regardless of map insertion order.
     */
    @Test
    void namesBothConflictingPathsRegardlessOfInsertionOrder() {
        var files = new LinkedHashMap<String, String>();
        files.put("z.jgl", "endpoint GET \"/known\"\n    allow public\n    return {} with 200");
        files.put("a.jgl", ROUTE.replace("decorate(who, suffix)", "who"));
        for (var order : java.util.List.of(files, files.reversed())) {
            var error = assertThrows(SourceError.class, () -> Program.parseFiles(order));
            assertEquals("z.jgl", error.file());
            assertEquals("JGL103", error.diagnostic().code());
            assertTrue(error.getMessage().contains("a.jgl:1:14"));
        }
    }

    /**
     * Verifies that duplicate top-level names report {@code JGL110} referencing the prior
     * declaration while mutually recursive shared values report {@code JGL111}.
     */
    @Test
    void distinguishesDuplicateAndCircularDeclarations() {
        var duplicate = assertThrows(SourceError.class, () -> Program.parseFiles(Map.of(
                "b.jgl", "function name returns Text\n    return \"b\"", "a.jgl", "let name as Text be \"a\"")));
        assertEquals("b.jgl", duplicate.file());
        assertEquals("JGL110", duplicate.diagnostic().code());
        assertTrue(duplicate.getMessage().contains("a.jgl:1:5"));
        var cycle = assertThrows(SourceError.class, () -> Program.parseFiles(Map.of(
                "a.jgl", "import loop from \"./b\"\nlet value as Text be loop()",
                "b.jgl", "import value from \"./a\"\nfunction loop returns Text\n    return value")));
        assertEquals("b.jgl", cycle.file());
        assertEquals("JGL111", cycle.diagnostic().code());
        assertEquals(3, cycle.diagnostic().line());
    }

    /**
     * Verifies that errors inside an imported helper report the helper's own file, line,
     * and column rather than the caller's location.
     */
    @Test
    void reportsTheOriginalFileAndLineOfACalledHelper() {
        var error = assertThrows(SourceError.class, () -> Program.parseFiles(Map.of(
                "a.jgl", "import label from \"./z\"\nlet s as Text be label()",
                "z.jgl", "# helper\r\nfunction label returns Text\r\n    return missing")));
        assertEquals("z.jgl", error.file());
        assertEquals("JGL108", error.diagnostic().code());
        assertEquals(3, error.diagnostic().line());
        assertEquals(12, error.diagnostic().column());
    }

    /**
     * Verifies rejection of wrong arity ({@code JGL113}), bare function references
     * ({@code JGL001}), and mismatched argument types ({@code JGL109}) in the calling file.
     *
     * @param expression invalid call expression to substitute into {@link #ROUTE}
     */
    @ParameterizedTest
    @ValueSource(strings = {"join()", "join(true)", "join(1, 2)", "join", "join(join(42))"})
    void rejectsWrongArgumentTypesOrArity(String expression) {
        var problem = assertThrows(SourceError.class, () -> Program.parseFiles(Map.of(
                "route.jgl", "import join from \"./fn\"\n" + ROUTE.replace("decorate(who, suffix)", expression),
                "fn.jgl", "function join returns Text\n    accepts count as Number\n    return \"ok\"")));
        assertEquals("route.jgl", problem.file());
        assertEquals(switch (expression) {
            case "join()", "join(1, 2)" -> "JGL113";
            case "join" -> "JGL001";
            default -> "JGL109";
        }, problem.diagnostic().code());
    }

    /**
     * Verifies that even unused helper functions are type-checked and cannot reference
     * endpoint-local inputs or undeclared names.
     */
    @Test
    void checksEvenUnusedFunctionsAndKeepsEndpointLocalsPrivate() {
        for (String body : new String[]{"who", "false", "unused()"}) {
            var error = assertThrows(SourceError.class, () -> Program.parseFiles(Map.of(
                    "route.jgl", ROUTE.replace("decorate(who, suffix)", "who"),
                    "helper.jgl", "function unused returns Text\n    return " + body)));
            assertEquals("helper.jgl", error.file());
        }
    }

    /**
     * Verifies constant folding preserves original types and equality semantics while
     * rejecting unbounded compile-time text doubling with {@code JGL112}.
     */
    @Test
    void checksConstantBoundsAndKeepsTheirOriginalTypesAndValues() {
        String source = """
                function twice returns Text
                    accepts value as Text
                    return value + value
                let s0 as Text be "x"
                let equal as Boolean be "A" is "A"
                let different as Boolean be "A" is "B"
                let positive as Boolean be 3 is greater than 2
                endpoint GET "/"
                    allow public
                    return {"a": equal, "b": different, "c": positive, "text": s0} with 200
                """;
        var program = Program.parse(source);
        assertEquals(Map.of("a", true, "b", false, "c", true, "text", "x"), program.get("/api").body());
        var growing = new StringBuilder(source);
        for (int i = 1; i <= 21; i++) {
            growing.append("let s").append(i).append(" as Text be twice(s").append(i - 1).append(")\n");
        }
        var problem = assertThrows(SourceError.class, () -> Program.parse(growing.toString()));
        assertEquals("JGL112", problem.diagnostic().code());
        assertEquals("s21", problem.token());
    }

    /**
     * Verifies that deeply nested acyclic call trees fail at runtime with HTTP 500
     * and code {@code call_limit}.
     */
    @Test
    void preventsRunawayExpansionOfAcyclicCalls() {
        var source = new StringBuilder("function f0 returns Text\n    return \"\"\n");
        for (int i = 1; i <= 14; i++) {
            String previous = "f" + (i - 1) + "()";
            source.append("function f").append(i).append(" returns Text\n    return ")
                    .append(previous).append(" + ").append(previous).append("\n");
        }
        var program = Program.parse(source + ROUTE.replace("decorate(who, suffix)", "f14()"));
        assertEquals(new Program.Response(500, Map.of("code", "call_limit")), program.get("/api/x"));
    }

    /**
     * Verifies that the {@code web} modifier opts a resource and its routes into the
     * web console, while duplicate or misplaced {@code web} modifiers fail with {@code JGL001}.
     */
    @Test
    void resourcesOptIntoTheWebConsole() {
        for (String prefix : new String[]{"", "web "}) {
            var checker = new ResourceChecker();
            checker.newScope().definition("resources/items/item.jgl", prefix + """
                    resource Item
                        endpoint GET "/"
                            allow public
                            return {"ready": true} with 200
                    """);
            var program = checker.check();
            assertEquals(!prefix.isEmpty(), Inspection.of(program).resource("Item").web());
            assertEquals(!prefix.isEmpty(), Inspection.of(program).routes().getFirst().web());
            assertEquals(200, program.get("/api/items").status());
        }
        for (String invalid : new String[]{"web web resource Item\n    allow public", "public resource Item",
                "web endpoint GET \"/\"\n    allow public"}) {
            assertEquals("JGL001", assertThrows(SourceError.class, () -> new ResourceChecker().newScope()
                    .definition("resources/items/item.jgl", invalid)).diagnostic().code());
        }
        assertThrows(SourceError.class, () -> Program.parse("let web as Text be \"x\"\n" + ROUTE));
    }
}
