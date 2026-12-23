package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests typed list literals, {@code for each} loops, {@code add ... to ...} mutations,
 * immutability of returned collections, equality semantics, resource response contracts,
 * and nesting/size/text expansion bounds.
 */
class ArrayTest {
    /**
     * Wraps an expression in a public {@code GET /} endpoint returning {@code {"value": ...}}.
     *
     * @param expression the Jingle expression to evaluate and return
     * @return complete standalone endpoint source
     */
    private static String endpoint(String expression) {
        return """
                endpoint GET "/"
                    allow public
                    return {"value": %s} with 200
                """.formatted(expression);
    }

    /**
     * Executes the documented people example, verifies the inferred semantic type and deep
     * unmodifiability of returned collections, and confirms that {@code mixed-array.jgl}
     * fails with {@code JGL109} on the offending element {@code 42}.
     *
     * @throws Exception if reading the example or fixture file fails
     */
    @Test
    void runsTheGuideAndRejectsTheMixedElementAtItsSource() throws Exception {
        var app = Program.parse(Files.readString(Path.of("../docs/examples/people/resources/people/person.jgl")));
        assertEquals(List.of(), app.get("/api/people?empty=true").body().get("items"));
        var itemsType = SemanticModel.of(app).symbols().stream().filter(s -> s.name().equals("items"))
                .findFirst().orElseThrow().type();
        assertEquals("List of {\"message\": Text}", itemsType);
        var items = (List<?>) app.get("/api/people?empty=false").body().get("items");
        assertEquals(List.of(Map.of("message", "Hello, Ada"), Map.of("message", "Hello, Lin")), items);
        assertThrows(UnsupportedOperationException.class, items::clear);
        assertThrows(UnsupportedOperationException.class, ((Map<?, ?>) items.getFirst())::clear);
        var text = Files.readString(Path.of("../fixtures/invalid/mixed-array.jgl"));
        var error = assertThrows(SourceError.class, () -> Program.parse(text));
        assertEquals("42", error.token());
        assertEquals("JGL109", error.diagnostic().code());
    }

    /**
     * Builds a public {@code GET /} endpoint that executes the supplied statements before
     * returning {@code result} in the {@code value} field.
     *
     * @param statements indented-body statements to insert after {@code allow public}
     * @param result     expression returned as {@code {"value": result}}
     * @return complete standalone endpoint source
     */
    private static String withLoop(String statements, String result) {
        return endpoint(result).replace("allow public\n", "allow public\n" + statements.indent(4));
    }

    /**
     * Verifies that direct list initializers in both shared and local declarations are
     * checked against the declared element type and report {@code JGL109} at the bad item.
     */
    @Test
    void checksDirectArrayInitializersAgainstTheLeadingType() {
        String declaration = "let names as List of Text be [\"Ada\", \"Lin\"]";
        for (String program : List.of(declaration + "\n" + endpoint("names"), withLoop(declaration, "names"))) {
            assertEquals(List.of("Ada", "Lin"), Program.parse(program).get("/api").body().get("value"));
            var error = assertThrows(SourceError.class, () -> Program.parse(program.replace("\"Lin\"", "42")));
            assertEquals("JGL109", error.diagnostic().code());
            assertEquals("42", error.token());
        }
    }

    /**
     * Verifies nested {@code for each} loops building {@code List of List of Boolean}
     * values and passing shared empty and non-empty lists into typed functions.
     */
    @Test
    void checksNestedLoopsAndTypedSharedValues() {
        var app = Program.parse("""
                function compare returns List of List of Boolean
                    accepts numbers as List of List of Number
                    let matches as List of List of Boolean be []
                    for each row in numbers
                        let flags as List of Boolean be []
                        for each n in row
                            add n is 2 to flags
                        add flags to matches
                    return matches
                let empty as List of Number be []
                let data as List of List of Number be [empty, [2, 1, 2] as List of Number, empty]
                let result as List of List of Boolean be compare(data)
                """ + endpoint("result"));
        assertEquals(List.of(List.of(), List.of(true, false, true), List.of()), app.get("/api").body().get("value"));
    }

    /**
     * Verifies that appending during iteration preserves order, iterates over a snapshot
     * without infinite looping, and leaves aliases and shared seed lists unmodified across requests.
     */
    @Test
    void appendsInOrderWithoutChangingAliasesOrSharedInputs() {
        var app = Program.parse("""
                let seed as List of Text be ["a"]
                endpoint GET "/"
                    allow public
                    let names as List of Text be seed
                    let before as List of Text be names
                    for each name in names
                        add name + "!" to names
                    for each name in [] as List of Text
                        add name to names
                    return {"names": names, "before": before, "seed": seed} with 200
                """);
        for (int i = 0; i < 2; i++) {
            assertEquals(Map.of("names", List.of("a", "a!"), "before", List.of("a"), "seed", List.of("a")),
                    app.get("/api").body());
        }
    }

    /**
     * Verifies that loop iteration and local bindings do not escape the loop body,
     * duplicate Unicode-escaped object keys fail with {@code JGL106}, and type mismatches
     * or unknown append targets report {@code JGL109} and {@code JGL108}.
     */
    @Test
    void checksEmptyBodiesAndKeepsIterationBindingsLocal() {
        String loop = """
                let flags as List of Boolean be []
                for each n in [] as List of Number
                    let flag as Boolean be n is 1
                    add flag to flags
                """;
        for (String name : List.of("n", "flag")) {
            var escaped = assertThrows(SourceError.class, () -> Program.parse(withLoop(loop, name)));
            assertEquals("JGL108", escaped.diagnostic().code());
        }
        var duplicate = assertThrows(SourceError.class, () -> Program.parse(endpoint("{\"a\": 1, \"\\u0061\": 2}")));
        assertEquals("JGL106", duplicate.diagnostic().code());
        var dead = assertThrows(SourceError.class, () ->
                Program.parse(withLoop(loop.replace("add flag", "add n"), "flags")));
        assertEquals("JGL109", dead.diagnostic().code());
        var unknown = assertThrows(SourceError.class, () ->
                Program.parse(withLoop(loop.replace("to flags", "to missing"), "flags")));
        assertEquals("JGL108", unknown.diagnostic().code());
        assertEquals("missing", unknown.token());
    }

    /**
     * Verifies that local and shared declarations reject missing, redundant, or mismatched
     * type annotations and incompatible list initializers.
     *
     * @param declaration the invalid {@code let} declaration snippet under test
     */
    @ParameterizedTest
    @ValueSource(strings = {"let x be 1 as Number", "let x be [1] as List of Number",
            "let x as List of Number be [1] as List of Number", "let x be 1", "let x as Text be 1", "let x be []", "let x be [1]",
            "let x as List of Text be [1]", "let x as Text be []", "let x as List of Number be 1",
            "let x as List of List of Number be [[1]]", "let x as List of Number be [1]\nlet y be x"})
    void requiresMatchingTypesForLocalAndSharedDeclarations(String declaration) {
        assertThrows(SourceError.class, () -> Program.parse(withLoop(declaration, "x")));
        assertThrows(SourceError.class, () -> Program.parse(declaration + "\n" + endpoint("x")));
    }

    /**
     * Verifies that invalid {@code for each} and {@code add} constructs fail with their
     * expected diagnostic code.
     *
     * @param statements loop and statement lines with literal {@code \n} escapes
     * @param code       expected Jingle diagnostic code
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            for each n in 1\\n    add n to xs | JGL109
            for each n in []\\n    add n to xs | JGL001
            for each n in [1] as List of Number\\n    add n to n | JGL108
            add 1 to xs | JGL001
            for each n in xs\\nadd n to xs | JGL003
            for each n in xs\\n    return n | JGL001
            for each n in xs\\n    add n to other | JGL109
            for each n in xs\\n    let m as Number be n | JGL001
            for each n in xs\\n    for each n in xs\\n        add n to xs\\n    add n to xs | JGL110
            """)
    void rejectsInvalidLoopBlocks(String statements, String code) {
        String declarations = "let xs as List of Number be []\nlet other as Number be 1\n";
        String source = withLoop(declarations + statements.replace("\\n", "\n"), "xs");
        var error = assertThrows(SourceError.class, () -> Program.parse(source));
        assertEquals(code, error.diagnostic().code(), error.getMessage());
    }

    /**
     * Verifies that malformed, untyped, or unsupported list expressions are rejected at parse time.
     *
     * @param expression the invalid expression placed in the endpoint return object
     */
    @ParameterizedTest
    @ValueSource(strings = {"for n in [1] yield n", "[]", "[1]", "[1,] as List of Number", "[1",
            "[1] as List of Number + [2] as List of Number", "[{\"id\": true}] as List of {\"id\": Number}",
            "[[1] as List of Number] as List of List of Boolean"})
    void rejectsMalformedOrUntypedExpressions(String expression) {
        assertThrows(SourceError.class, () -> Program.parse(endpoint(expression)));
    }

    /**
     * Verifies that resource response types enforce list element types across imports and
     * that query parameters continue to reject non-scalar {@code List} types.
     */
    @Test
    void enforcesListContractsOnResourceResponsesAndKeepsRequestInputsScalar() {
        var checker = new ResourceChecker();
        checker.type("types/page.jgl", "type Page\n    has items as List of Number");
        String resource = "import Page from \"./types/page\"\nresource Report\n    endpoint GET \"/\" returns Page\n        allow public\n"
                + "        return {\"items\": [1, 2] as List of Number} with 200";
        checker.newScope().definition("report.jgl", resource);
        assertEquals("List of Number", Inspection.of(checker.check()).types().getFirst().fields().get("items"));
        var bad = new ResourceChecker();
        bad.type("types/page.jgl", "type Page\n    has items as List of Text");
        bad.newScope().definition("report.jgl", resource);
        var error = assertThrows(SourceError.class, bad::check);
        assertEquals("List of Number", error.field().actual());
        assertEquals("List of Text", error.field().expected());
        assertThrows(SourceError.class, () -> Program.parse(endpoint("q").replace("allow public",
                "allow public\n    accepts q as List of Text from query")));
    }

    /**
     * Verifies that list equality is order-sensitive while object equality is key-based
     * and order-independent.
     */
    @Test
    void comparesArraysInOrderAndObjectsByKey() {
        var app = Program.parse(endpoint("""
                [[1, 2] as List of Number is not [2, 1] as List of Number, [] as List of Number is [1] as List of Number, {"a": 1, "b": 2} is {"b": 2, "a": 1}] as List of Boolean"""));
        assertEquals(List.of(true, false, true), app.get("/api").body().get("value"));
    }

    /**
     * Verifies compile-time ({@code JGL112}) and runtime ({@code collection_limit},
     * {@code text_limit}) safeguards against excessive nesting, Cartesian list growth,
     * aliased repetition, and expanded output size.
     */
    @Test
    void boundsNestingConstructionAndExpandedOutput() {
        var depth = assertThrows(SourceError.class, () -> Program.parse(endpoint("[] as " + "List of ".repeat(17) + "Number")));
        assertEquals("JGL112", depth.diagnostic().code());
        String values = "let xs as List of Number be [" + "1,".repeat(100) + "1]\n";
        var large = """
                let rows as List of List of Boolean be []
                for each x in xs
                    let row as List of Boolean be []
                    for each y in xs
                        add x is y to row
                    add row to rows
                """;
        var limit = new Program.Response(500, Map.of("code", "collection_limit"));
        assertEquals(limit, Program.parse(values + withLoop(large, "rows")).get("/api"));
        String repeatedRows = "let rows as List of List of Number be []\nfor each x in xs\n    add xs to rows";
        assertEquals(limit, Program.parse(values + withLoop(repeatedRows, "rows")).get("/api"));
        assertEquals(limit, Program.parse(values + withLoop(repeatedRows, "[] as List of List of Number is rows")).get("/api"));
        String shared = values + "function build returns List of List of Boolean\n" + large.indent(4)
                + "    return rows\nlet big as List of List of Boolean be build()\n" + endpoint("big");
        assertEquals("JGL112", assertThrows(SourceError.class, () -> Program.parse(shared)).diagnostic().code());
        var repeated = Program.parse("let text as Text be \"" + "a".repeat(11_000) + "\"\n" + values
                + withLoop("let rows as List of {\"label\": Text} be []\nfor each x in xs\n    add {\"label\": text} to rows", "rows"));
        assertEquals("text_limit", repeated.get("/api").body().get("code"));
    }
}
