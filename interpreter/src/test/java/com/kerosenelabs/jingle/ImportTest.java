package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests file-scoped {@code import} resolution across resources, helpers, types, and Java
 * bindings, including privacy boundaries, import suggestions, unused-import diagnostics
 * ({@code JGL206}), shadowing, and standalone source behavior.
 */
final class ImportTest {
    /** Path of the primary report resource definition used across import tests. */
    private static final String REPORT = "resources/reports/report.jgl";
    /** Path of a sibling helper file in the report resource. */
    private static final String SERVICE = "resources/reports/service.jgl";
    /** Path of a nested library helper file in the report resource. */
    private static final String LABELS = "resources/reports/lib/labels.jgl";
    /** Path of a resource-local type file owned by the report resource. */
    private static final String SUMMARY = "resources/reports/types/summary.jgl";
    /** Path of a separate order resource definition used to test cross-resource visibility. */
    private static final String ORDER = "resources/orders/order.jgl";
    /** Path of a private helper file owned by the order resource. */
    private static final String SECRETS = "resources/orders/lib/secrets.jgl";
    /** Path of a type file owned by the order resource. */
    private static final String TOTAL = "resources/orders/types/total.jgl";

    /** Reusable {@code label} helper function source. */
    private static final String LABEL = """
            function label returns Text
                accepts name as Text
                return "Report for " + name
            """;
    /** Reusable {@code Summary} type definition source. */
    private static final String SUMMARY_TYPE = "type Summary\n    has label as Text\n";
    /** Convenience import line referencing {@link #LABEL}. */
    private static final String IMPORT_LABEL = "import label from \"./lib/labels\"\n";
    /** Minimal {@code Order} resource definition used as another resource owner. */
    private static final String ORDERS = """
            resource Order
                endpoint GET "/"
                    allow public
                    return {} with 200
            """;

    /**
     * Builds a {@code Report} resource definition with the given import header, optional
     * response type clause, and returned {@code label} expression.
     *
     * @param imports    leading import statements
     * @param returns    optional {@code returns Type} suffix (or empty string)
     * @param expression expression returned in the {@code label} field
     * @return complete {@code Report} resource source
     */
    private static String report(String imports, String returns, String expression) {
        return imports + """
                resource Report
                    endpoint GET "/"%s
                        allow public
                        return {"label": %s} with 200
                """.formatted(returns, expression);
    }

    /**
     * Registers alternating file paths and sources in a {@link ResourceChecker} matching
     * the project loader's layout rules and returns the checked {@link Program}.
     *
     * @param files alternating path/source pairs
     * @return the checked program
     */
    private static Program check(String... files) {
        var sources = new LinkedHashMap<String, String>();
        for (int i = 0; i < files.length; i += 2) sources.put(files[i], files[i + 1]);
        var checker = new ResourceChecker();
        var scopes = new LinkedHashMap<String, ResourceChecker.Scope>();
        sources.forEach((file, source) -> {
            if (file.startsWith("types/") || file.contains("/types/")) {
                checker.type(file, source);
                return;
            }
            var scope = scopes.computeIfAbsent(file.split("/")[1], key -> checker.newScope());
            if (file.equals(REPORT) || file.equals(ORDER)) scope.definition(file, source);
            else scope.helper(file, source);
        });
        return checker.check();
    }

    /**
     * Asserts that checking {@code files} throws a {@link SourceError} with the given
     * diagnostic code, file, line, and span matching the first occurrence of {@code text}.
     *
     * @param code  expected diagnostic code
     * @param file  expected offending file path
     * @param line  expected 1-based line number
     * @param text  expected offending token substring on that line
     * @param files alternating path/source pairs
     * @return the thrown {@link SourceError}
     */
    private static SourceError rejects(String code, String file, int line, String text, String... files) {
        var error = assertThrows(SourceError.class, () -> check(files));
        assertEquals(code, error.diagnostic().code(), error::getMessage);
        assertEquals(file, error.file());
        assertEquals(line, error.diagnostic().line());
        String source = null;
        for (int i = 0; i < files.length; i += 2) if (files[i].equals(file)) source = files[i + 1];
        assertEquals(source.split("\n")[line - 1].indexOf(text) + 1, error.diagnostic().column());
        assertEquals(text.length(), error.diagnostic().length());
        return error;
    }

    /** Verifies importing helpers, shared values, Java bindings, local types, and root types in one file. */
    @Test
    void usesImportedHelpersValuesAliasesAndTypes() {
        var program = check(
                REPORT, report("""
                        # Comments and blank lines may appear among imports.
                        import label from "./lib/labels"

                        import Summary from "./types/summary"
                        import suffix from "./service"
                        import Status from "types/status"
                        import digits from "./lib/java"

                        """, " returns Summary", "label(digits(42)) + suffix")
                        + "    endpoint GET \"/ready\" returns Status\n        allow public\n"
                        + "        return {\"ready\": true} with 200\n",
                LABELS, LABEL,
                SERVICE, "let suffix as Text be \"!\"",
                "resources/reports/lib/java.jgl", """
                        import java "java.lang.Long.toString" as digits
                            accepts value as Number
                            returns Text
                        """,
                SUMMARY, SUMMARY_TYPE,
                "types/status.jgl", "type Status\n    has ready as Boolean");
        assertEquals(new Program.Response(200, Map.of("label", "Report for 42!")), program.get("/api/reports"));
        assertEquals(new Program.Response(200, Map.of("ready", true)), program.get("/api/reports/ready"));
    }

    /** Verifies that a resource can import a type owned by another resource even when registered earlier. */
    @Test
    void importsTypesOwnedByAnotherResource() {
        // The owner is registered later, so types must be linked after every resource is loaded.
        var program = check(
                REPORT, report("import Total from \"resources/orders/types/total\"\n", " returns Total", "\"x\""),
                ORDER, ORDERS,
                TOTAL, "type Total\n    has label as Text");
        assertEquals(200, program.get("/api/reports").status());
    }

    /** Verifies that a helper file can import from another directory inside the same resource. */
    @Test
    void importsHelpersFromAFileInAnotherDirectoryOfTheResource() {
        var program = check(
                REPORT, report(IMPORT_LABEL, "", "label(\"a\")"),
                LABELS, "import prefix from \"resources/reports/service\"\n" + LABEL.replace("\"Report for \"", "prefix"),
                SERVICE, "let prefix as Text be \"> \"");
        assertEquals(Map.of("label", "> a"), program.get("/api/reports").body());
    }

    /** Verifies that referencing an unimported helper suggests the exact import line instead of naming it as a candidate. */
    @Test
    void suggestsTheLineForAnUnimportedHelper() {
        var error = rejects("JGL108", REPORT, 4, "label", LABELS, LABEL,
                REPORT, report("", "", "label(\"a\")").replace("\"label\":", "\"text\":"));
        assertEquals("import label from \"./lib/labels\"", error.importLine());
        assertTrue(error.getMessage().contains(error.importLine()));
        assertFalse(error.candidates().contains("label"));
    }

    /** Verifies that imports are strictly file-scoped and are not inherited across files in the same resource. */
    @Test
    void requiresEachFileToImportForItself() {
        var error = rejects("JGL108", SERVICE, 1, "label", LABELS, LABEL,
                SERVICE, "let greeting as Text be label(\"a\")",
                REPORT, report(IMPORT_LABEL, "", "label(\"a\")"));
        assertEquals("import label from \"./lib/labels\"", error.importLine());
    }

    /** Verifies that referencing an unimported type suggests its import line with {@code JGL203}. */
    @Test
    void suggestsTheLineForAnUnimportedType() {
        var error = rejects("JGL203", REPORT, 2, "Summary", SUMMARY, SUMMARY_TYPE,
                REPORT, report("", " returns Summary", "\"a\""));
        assertEquals("import Summary from \"./types/summary\"", error.importLine());
        assertTrue(error.getMessage().contains(error.importLine()));
        assertEquals(List.of(), error.candidates());
    }

    /** Verifies that typo suggestions for unknown types include only types already visible in the file. */
    @Test
    void offersOnlyVisibleTypesAsCandidates() {
        var error = rejects("JGL203", REPORT, 3, "Sumary", SUMMARY, SUMMARY_TYPE,
                "types/status.jgl", "type Status\n    has ready as Boolean",
                REPORT, report("import Summary from \"./types/summary\"\n", " returns Sumary", "\"a\""));
        assertEquals(List.of("Summary"), error.candidates());
        assertNull(error.importLine());
    }

    /** Verifies that another resource's private helper is never leaked via import hints or candidates. */
    @Test
    void neverRevealsAnotherResourcesHelper() {
        var error = rejects("JGL108", REPORT, 4, "secret", ORDER, ORDERS,
                SECRETS, "let secret as Text be \"x\"", REPORT, report("", "", "secret"));
        assertNull(error.importLine());
        assertFalse(error.candidates().contains("secret"));
        assertEquals("Unknown name 'secret'.", error.getMessage());
    }

    /**
     * Verifies that importing a non-type file from another resource is rejected uniformly
     * with {@code JGL205} and no import hint.
     *
     * @param file relative path under {@code resources/orders/}
     */
    @ParameterizedTest
    @ValueSource(strings = {"lib/secrets", "lib/absent", "service", "order"})
    void rejectsImportingAnotherResourcesHelper(String file) {
        for (String name : List.of("secret", "missing", "label")) {
            String path = "\"resources/orders/" + file + "\"";
            var error = rejects("JGL205", REPORT, 1, path, ORDER, ORDERS, LABELS, LABEL,
                    SECRETS, "let secret as Text be \"x\"",
                    REPORT, report("import " + name + " from " + path + "\n", "", "\"a\""));
            assertEquals("Only types can be imported from another resource.", error.getMessage());
            assertNull(error.importLine());
            assertEquals(List.of(), error.candidates());
        }
    }

    /**
     * Verifies that letter-case mismatches in another resource's type import path produce
     * the corrected {@code import} line suggestion.
     *
     * @param path differently cased type import path
     */
    @ParameterizedTest
    @ValueSource(strings = {"resources/orders/Types/total", "resources/orders/TYPES/total", "resources/Orders/Types/Total"})
    void correctsLetterCaseInAnotherResourcesTypePath(String path) {
        var error = rejects("JGL205", REPORT, 1, '"' + path + '"', ORDER, ORDERS, TOTAL, "type Total\n    has label as Text",
                REPORT, report("import Total from \"" + path + "\"\n", " returns Total", "\"a\""));
        assertEquals("import Total from \"resources/orders/types/total\"", error.importLine());
        assertTrue(error.getMessage().contains(error.importLine()), error::getMessage);
    }

    /**
     * Verifies that diagnostics for private cross-resource paths are identical whether or
     * not the target file exists, preventing file-existence probing.
     *
     * @param path relative path under {@code resources/orders/}
     */
    @ParameterizedTest
    @ValueSource(strings = {"lib/secrets", "Lib/secrets", "lib/types/secrets", "lib/Types/secrets", "Types/secrets"})
    void answersTheSameWhetherOrNotAPrivateFileExists(String path) {
        String source = report("import secret from \"resources/orders/" + path + "\"\n", "", "\"a\"");
        String secret = "let secret as Text be \"x\"";
        var absent = assertThrows(SourceError.class, () -> check(ORDER, ORDERS, REPORT, source));
        var present = assertThrows(SourceError.class, () -> check(ORDER, ORDERS, SECRETS, secret,
                "resources/orders/lib/Types.jgl", "let other as Text be \"x\"", REPORT, source));
        assertEquals(absent.diagnostic(), present.diagnostic());
        assertNull(present.importLine());
        boolean types = path.startsWith("Types/");
        assertEquals(!types, present.getMessage().equals("Only types can be imported from another resource."), present::getMessage);
    }

    /** Verifies that a wrong relative path matching another resource's private helper gives no hint. */
    @Test
    void neverHintsAtAPrivateHelperFromAWrongPath() {
        var error = rejects("JGL205", REPORT, 1, "\"./lib/secrets\"", ORDER, ORDERS,
                SECRETS, "let secret as Text be \"x\"",
                REPORT, report("import secret from \"./lib/secrets\"\n", "", "\"a\""));
        assertNull(error.importLine());
        assertFalse(error.getMessage().contains("orders"));
    }

    /** Verifies {@code JGL205} errors when either the target file or requested symbol name does not exist. */
    @Test
    void rejectsMissingFilesAndNames() {
        var file = rejects("JGL205", REPORT, 1, "\"./lib/absent\"", LABELS, LABEL,
                REPORT, report("import other from \"./lib/absent\"\n", "", "\"a\""));
        assertNull(file.importLine());
        var name = rejects("JGL205", REPORT, 1, "other", LABELS, LABEL,
                REPORT, report("import other from \"./lib/labels\"\n", "", "\"a\""));
        assertTrue(name.getMessage().contains(LABELS));
        assertNull(name.importLine());
    }

    /** Verifies that importing a real symbol from the wrong path suggests the canonical import line. */
    @Test
    void givesTheCorrectLineWhenTheNameIsImportableFromAnotherFile() {
        for (String path : List.of("./lib/absent", "../lib/labels", "resources/reports/lib/labels", "labels")) {
            var error = rejects("JGL205", REPORT, 1, '"' + path + '"', LABELS, LABEL,
                    REPORT, report("import label from \"" + path + "\"\n", "", "label(\"a\")"));
            assertEquals("import label from \"./lib/labels\"", error.importLine());
            assertTrue(error.getMessage().contains(error.importLine()));
        }
        var type = rejects("JGL205", REPORT, 1, "Summary", LABELS, LABEL, SUMMARY, SUMMARY_TYPE,
                REPORT, report("import Summary from \"./lib/labels\"\n", " returns Summary", "\"a\""));
        assertEquals("import Summary from \"./types/summary\"", type.importLine());
    }

    /**
     * Verifies that letter-case mismatches in same-resource import paths suggest the exact
     * relative spelling.
     *
     * @param path differently cased import path
     */
    @ParameterizedTest
    @ValueSource(strings = {"./lib/Labels", "./Lib/labels", "resources/Reports/lib/labels"})
    void correctsLetterCase(String path) {
        var error = rejects("JGL205", REPORT, 1, '"' + path + '"', LABELS, LABEL,
                REPORT, report("import label from \"" + path + "\"\n", "", "label(\"a\")"));
        assertTrue(error.getMessage().contains("\"./lib/labels\""), error::getMessage);
    }

    /** Verifies that symbols cannot be re-exported by importing them from an intermediate file. */
    @Test
    void rejectsImportingAnImportedName() {
        var error = rejects("JGL205", REPORT, 1, "label", LABELS, LABEL,
                SERVICE, IMPORT_LABEL + "let greeting as Text be label(\"a\")",
                REPORT, report("import label from \"./service\"\n", "", "label(\"a\")"));
        assertTrue(error.getMessage().contains(LABELS), error::getMessage);
        assertEquals("import label from \"./lib/labels\"", error.importLine());
    }

    /** Verifies that resource definitions themselves cannot be imported as helpers or types. */
    @Test
    void rejectsImportingAResource() {
        var error = rejects("JGL205", LABELS, 1, "Report",
                LABELS, "import Report from \"resources/reports/report\"\n" + LABEL,
                REPORT, report("", "", "\"a\""));
        assertNull(error.importLine());
    }

    /** Verifies that duplicate imports and collisions with local declarations fail with {@code JGL110}. */
    @Test
    void rejectsDuplicateImportsAndLocalCollisions() {
        var duplicate = rejects("JGL110", REPORT, 2, "label", LABELS, LABEL,
                REPORT, report(IMPORT_LABEL + IMPORT_LABEL, "", "label(\"a\")"));
        assertTrue(duplicate.getMessage().contains(REPORT + ":1:8"), duplicate::getMessage);
        var collision = rejects("JGL110", SERVICE, 1, "Summary", SUMMARY, SUMMARY_TYPE,
                SERVICE, "import Summary from \"./types/summary\"\nlet Summary as Text be \"a\"",
                REPORT, report("", "", "\"a\""));
        assertTrue(collision.getMessage().contains(SERVICE + ":2:5"), collision::getMessage);
    }

    /** Verifies that a resource may import a root type that shares the resource's own name. */
    @Test
    void allowsATypeNamedLikeItsResource() {
        var program = check("types/report.jgl", "type Report\n    has label as Text",
                REPORT, report("import Report from \"types/report\"\n", " returns Report", "\"a\""));
        assertEquals(200, program.get("/api/reports").status());
    }

    /** Verifies that {@code import} statements appearing after any declaration or inside a resource fail with {@code JGL001}. */
    @Test
    void rejectsImportsAfterADeclarationOrInsideAResource() {
        String message = "Put imports before the first declaration.";
        assertEquals(message, rejects("JGL001", SERVICE, 2, "import", LABELS, LABEL,
                SERVICE, "let a as Text be \"a\"\n" + IMPORT_LABEL).getMessage());
        assertEquals(message, rejects("JGL001", REPORT, 2, "import", LABELS, LABEL,
                REPORT, "resource Report\n    " + IMPORT_LABEL).getMessage());
        assertEquals(message, rejects("JGL001", REPORT, 5, "import", LABELS, LABEL,
                REPORT, report("", "", "\"a\"") + IMPORT_LABEL).getMessage());
        assertEquals(message, rejects("JGL001", SERVICE, 4, "import", LABELS, LABEL, SERVICE, """
                import java "java.lang.String.valueOf" as text
                    accepts value as Number
                    returns Text
                import label from "./lib/labels"
                """).getMessage());
    }

    /** Verifies that {@code type} files reject all {@code import} statements with {@code JGL001}. */
    @Test
    void rejectsImportsInTypeFiles() {
        for (String source : List.of(IMPORT_LABEL + SUMMARY_TYPE, SUMMARY_TYPE + IMPORT_LABEL)) {
            int line = source.startsWith("import") ? 1 : 3;
            assertEquals("Type files cannot import names.",
                    rejects("JGL001", SUMMARY, line, "import", SUMMARY, source).getMessage());
        }
    }

    /**
     * Verifies that malformed import syntax fails with {@code JGL001} on line 1.
     *
     * @param line invalid import line to test
     */
    @ParameterizedTest
    @ValueSource(strings = {"import label\n", "import label from\n", "import label from ./lib/labels\n",
            "import label, other from \"./lib/labels\"\n", "import label from \"./lib/labels\" as other\n",
            "import from \"./lib/labels\"\n"})
    void rejectsOtherImportSyntax(String line) {
        var error = assertThrows(SourceError.class, () -> check(LABELS, LABEL, REPORT, report(line, "", "\"a\"")));
        assertEquals("JGL001", error.diagnostic().code());
        assertEquals(1, error.diagnostic().line());
    }

    /** Verifies that two helper files can mutually import distinct declarations from each other. */
    @Test
    void allowsFilesToImportFromEachOther() {
        var program = check(
                LABELS, "import prefix from \"resources/reports/service\"\n" + LABEL.replace("\"Report for \"", "prefix"),
                SERVICE, IMPORT_LABEL + "let prefix as Text be \"> \"\nlet greeting as Text be label(\"Ada\")",
                REPORT, report("import greeting from \"./service\"\n", "", "greeting"));
        assertEquals(Map.of("label", "> Ada"), program.get("/api/reports").body());
    }

    /** Verifies that circular shared value initializers across files still fail with {@code JGL111}. */
    @Test
    void stillRejectsCircularValues() {
        rejects("JGL111", SERVICE, 2, "second",
                LABELS, "import first from \"resources/reports/service\"\nlet second as Text be first",
                SERVICE, "import second from \"./lib/labels\"\nlet first as Text be second",
                REPORT, report("", "", "\"a\""));
    }

    /** Verifies that endpoint-local bindings shadow imported names within that endpoint only. */
    @Test
    void letsLocalsShadowImports() {
        var program = check(LABELS, LABEL, REPORT, report(IMPORT_LABEL, "", "label")
                .replace("        return", "        let label as Text be \"local\"\n        return")
                + "    endpoint GET \"/imported\"\n        allow public\n"
                + "        return {\"label\": label(\"Ada\")} with 200\n");
        assertEquals(Map.of("label", "local"), program.get("/api/reports").body());
        assertEquals(Map.of("label", "Report for Ada"), program.get("/api/reports/imported").body());
    }

    /** Verifies that standalone {@link Program#parse} and unreachable single-file sources reject imports with {@code JGL205}. */
    @Test
    void rejectsImportsInStandaloneSource() {
        String helpers = IMPORT_LABEL + "endpoint GET \"/\"\n    allow public\n    return {} with 200";
        for (String source : List.of(report(IMPORT_LABEL, "", "\"a\""), helpers)) {
            for (String file : new String[]{null, "/tmp/draft.jgl", "file:///tmp/draft.jgl", "draft.jgl"}) {
                var error = assertThrows(SourceError.class, () -> {
                    if (file == null) Program.parse(source);
                    else Program.parseFiles(Map.of(file, source));
                });
                assertEquals("JGL205", error.diagnostic().code());
                assertEquals(file, error.file());
                assertEquals(1, error.diagnostic().line());
                assertEquals(19, error.diagnostic().column());
                assertEquals("\"./lib/labels\"".length(), error.diagnostic().length());
                assertNull(error.importLine());
            }
        }
    }

    /** Verifies that named sources passed to {@link Program#parseFiles} enforce the same import rules and hints. */
    @Test
    void appliesTheSameRulesToNamedSources() {
        String endpoint = "endpoint GET \"/\"\n    allow public\n    return {\"value\": suffix} with 200";
        var sources = new LinkedHashMap<>(Map.of("a.jgl", endpoint, "lib/b.jgl", "let suffix as Text be \"!\""));
        var error = assertThrows(SourceError.class, () -> Program.parseFiles(sources));
        assertEquals("JGL108", error.diagnostic().code());
        assertEquals("import suffix from \"./lib/b\"", error.importLine());
        sources.put("a.jgl", error.importLine() + "\n" + endpoint);
        assertEquals(Map.of("value", "!"), Program.parseFiles(sources).get("/api").body());
    }

    /**
     * Asserts that {@link Program#parseFiles} throws a {@link SourceError} for the given map.
     *
     * @param sources map of file names to source text
     * @return the thrown {@link SourceError}
     */
    private static SourceError rejectsSources(Map<String, String> sources) {
        return assertThrows(SourceError.class, () -> Program.parseFiles(sources));
    }

    /** Verifies that source names unreachable by any valid import path produce no import hint. */
    @Test
    void offersNoLineForASourceNameThatNoPathCanReach() {
        String endpoint = "endpoint GET \"/\"\n    allow public\n    return {\"value\": suffix} with 200";
        String suffix = "let suffix as Text be \"!\"";
        for (String name : List.of("b", "values", "/tmp/b.jgl", "file:///tmp/b.jgl", "lib/../b.jgl", "lib\\b.jgl")) {
            var error = rejectsSources(Map.of("a", endpoint, name, suffix));
            assertEquals("JGL108", error.diagnostic().code(), name);
            assertEquals("Unknown name 'suffix'.", error.getMessage());
            assertNull(error.importLine());

            var wrong = rejectsSources(Map.of("a", "import suffix from \"./absent\"\n" + endpoint, name, suffix));
            assertEquals("JGL205", wrong.diagnostic().code(), name);
            assertEquals("There is no absent.jgl in this project.", wrong.getMessage());
            assertNull(wrong.importLine());
        }
    }

    /**
     * Verifies that when a type and a helper share a name, suggestions prefer the
     * declaration nearest to the requested path.
     *
     * @param path wrong import path to resolve
     */
    @ParameterizedTest
    @ValueSource(strings = {"./types/Summary", "./Types/summary", "resources/reports/types/summary", "./types/summary.jgl"})
    void suggestsTheDeclarationNearestToTheRequestedPath(String path) {
        // A type and a helper may share a name, because they are never both visible in one file.
        var type = rejects("JGL205", REPORT, 1, '"' + path + '"', SUMMARY, SUMMARY_TYPE,
                SERVICE, "let Summary as Text be \"a\"",
                REPORT, report("import Summary from \"" + path + "\"\n", " returns Summary", "\"a\""));
        assertEquals("import Summary from \"./types/summary\"", type.importLine());
        var helper = rejects("JGL205", REPORT, 1, "\"./Service\"", SUMMARY, SUMMARY_TYPE,
                SERVICE, "let Summary as Text be \"a\"",
                REPORT, report("import Summary from \"./Service\"\n", "", "Summary"));
        assertEquals("import Summary from \"./service\"", helper.importLine());
    }

    /** Verifies that no import line is suggested when the name is already declared in the importing file. */
    @Test
    void offersNoLineThatCollidesWithTheFilesOwnDeclaration() {
        String shared = "    let Summary as Text be \"a\"\n";
        var type = rejects("JGL203", REPORT, 2, "Summary", SUMMARY, SUMMARY_TYPE,
                REPORT, report("", " returns Summary", "\"a\"") + shared);
        assertEquals("Unknown response type 'Summary'. This file already uses that name for '" + REPORT
                + ":5:9', so the type can't be imported. Rename one of them.", type.getMessage());
        assertNull(type.importLine());
        var wrong = rejects("JGL205", REPORT, 1, "\"./types/Summary\"", SUMMARY, SUMMARY_TYPE,
                REPORT, report("import Summary from \"./types/Summary\"\n", "", "\"a\"") + shared);
        assertFalse(wrong.getMessage().contains("import Summary"), wrong::getMessage);
        assertNull(wrong.importLine());
    }

    /** Verifies that no import line is suggested when the name collides with an existing import in the file. */
    @Test
    void offersNoLineThatCollidesWithAnotherImport() {
        String value = "let Summary as Text be \"a\"";
        String importValue = "import Summary from \"./service\"\n";
        String importType = "import Summary from \"./types/summary\"\n";
        var type = rejects("JGL203", REPORT, 3, "Summary", SUMMARY, SUMMARY_TYPE, SERVICE, value,
                REPORT, report(importValue, " returns Summary", "Summary"));
        assertEquals("Unknown response type 'Summary'. This file already uses that name for '" + SERVICE
                + ":1:5', so the type can't be imported. Rename one of them.", type.getMessage());
        assertNull(type.importLine());
        var helper = rejects("JGL108", REPORT, 5, "Summary", SUMMARY, SUMMARY_TYPE, SERVICE, value,
                REPORT, report(importType, "", "Summary"));
        assertEquals("Unknown name 'Summary'. This file already uses that name for '" + SUMMARY
                + ":1:6', so the helper can't be imported. Rename one of them.", helper.getMessage());
        assertNull(helper.importLine());
        // The second import is enough to collide, even though the first is the one reported.
        var wrong = rejects("JGL205", REPORT, 1, "\"./Service\"", SUMMARY, SUMMARY_TYPE, SERVICE, value,
                REPORT, report("import Summary from \"./Service\"\n" + importType, " returns Summary", "\"a\""));
        assertNull(wrong.importLine());
    }

    /** Verifies that a private helper in another resource never claims a name conflict or blocks importing a type. */
    @Test
    void neverSaysThatAnotherResourcesHelperIsBlocked() {
        String value = "let Summary as Text be \"a\"";
        String source = report("import Summary from \"./types/summary\"\n", "", "Summary");
        var absent = rejects("JGL108", REPORT, 5, "Summary", ORDER, ORDERS, SUMMARY, SUMMARY_TYPE, REPORT, source);
        var present = rejects("JGL108", REPORT, 5, "Summary", ORDER, ORDERS, SUMMARY, SUMMARY_TYPE, SECRETS, value,
                REPORT, source);
        assertEquals("Unknown name 'Summary'.", absent.getMessage());
        assertEquals(absent.diagnostic(), present.diagnostic());
        assertEquals(absent.candidates(), present.candidates());

        // A name that only collides with a private helper doesn't block a type.
        var type = rejects("JGL203", REPORT, 2, "Summary", ORDER, ORDERS, SUMMARY, SUMMARY_TYPE, SECRETS, value,
                REPORT, report("", " returns Summary", "\"a\""));
        assertEquals("import Summary from \"./types/summary\"", type.importLine());
    }

    /** Verifies that typo candidates for an unknown imported name include only importable, unused symbols from that file. */
    @Test
    void listsOnlyNamesTheFileCanImportFromTheRequestedFile() {
        String tiers = "let tier as Text be \"a\"\nlet gold as Text be \"b\"";
        String file = "resources/reports/lib/tiers.jgl";
        var name = rejects("JGL205", REPORT, 1, "teir", file, tiers, LABELS, LABEL,
                REPORT, report("import teir from \"./lib/tiers\"\n", "", "\"a\""));
        assertEquals("No type or helper named 'teir' is declared in " + file + ".", name.getMessage());
        assertEquals(List.of("gold", "tier"), name.candidates());
        assertNull(name.importLine());
        // A name the file already uses can't be imported.
        var taken = rejects("JGL205", REPORT, 1, "teir", file, tiers,
                REPORT, report("import teir from \"./lib/tiers\"\nimport tier from \"./lib/tiers\"\n", "", "tier"));
        assertEquals(List.of("gold"), taken.candidates());
        var type = rejects("JGL205", REPORT, 1, "Totla", ORDER, ORDERS, TOTAL, "type Total\n    has label as Text",
                REPORT, report("import Totla from \"resources/orders/types/total\"\n", " returns Totla", "\"a\""));
        assertEquals(List.of("Total"), type.candidates());
        var helper = rejects("JGL205", SERVICE, 1, "Sumary", SUMMARY, SUMMARY_TYPE,
                SERVICE, "import Sumary from \"./types/summary\"", REPORT, report("", "", "\"a\""));
        assertEquals(List.of(), helper.candidates(), "A type has no use in a helper file");
    }

    /** Verifies clear {@code JGL001} diagnostics for multi-name imports, aliases, and missing {@code from}. */
    @Test
    void explainsImportsOfSeveralNamesAndAliases() {
        String message = "Import one name per line, without an alias.";
        assertEquals(message, rejects("JGL001", REPORT, 1, ",", LABELS, LABEL,
                REPORT, report("import label, gold from \"./lib/labels\"\n", "", "\"a\"")).getMessage());
        assertEquals(message, rejects("JGL001", REPORT, 1, "as", LABELS, LABEL,
                REPORT, report("import label as l from \"./lib/labels\"\n", "", "\"a\"")).getMessage());
        for (String rest : List.of("", " \"./lib/labels\"", " other from \"./lib/labels\"")) {
            var error = assertThrows(SourceError.class, () -> check(LABELS, LABEL,
                    REPORT, report("import label" + rest + "\n", "", "\"a\"")));
            assertEquals("Expected 'from'.", error.getMessage());
        }
    }

    /**
     * Asserts that {@code error} is an unused-import ({@code JGL206}) diagnostic pointing
     * precisely at {@code name} in {@code file:line}.
     *
     * @param name  imported identifier expected to be unused
     * @param file  expected file path
     * @param line  expected 1-based line number
     * @param error the diagnostic error to assert against
     */
    private static void isUnused(String name, String file, int line, SourceError error) {
        assertEquals("JGL206", error.diagnostic().code(), error::getMessage);
        assertEquals("Unused import '" + name + "'.", error.getMessage());
        assertEquals(file, error.file());
        assertEquals(line, error.diagnostic().line());
        assertEquals("import ".length() + 1, error.diagnostic().column());
        assertEquals(name.length(), error.diagnostic().length());
        assertNull(error.importLine());
    }

    /** Verifies that unused imports are reported with {@code JGL206} in source order across helpers and resources. */
    @Test
    void reportsUnusedImports() {
        var one = rejects("JGL206", REPORT, 1, "label", LABELS, LABEL, REPORT, report(IMPORT_LABEL, "", "\"a\""));
        assertEquals(1, one.failures().size());
        isUnused("label", REPORT, 1, one);

        // Source order within each file, types and helpers alike, including a file that only declares helpers.
        var failures = assertThrows(SourceError.class, () -> check(LABELS, LABEL, SUMMARY, SUMMARY_TYPE,
                SERVICE, IMPORT_LABEL + "let suffix as Text be \"!\"",
                REPORT, report("import suffix from \"./service\"\nimport Summary from \"./types/summary\"\n" + IMPORT_LABEL,
                        "", "label(\"a\")"))).failures();
        assertEquals(3, failures.size());
        isUnused("label", SERVICE, 1, failures.get(0));
        isUnused("suffix", REPORT, 1, failures.get(1));
        isUnused("Summary", REPORT, 2, failures.get(2));
    }

    /** Verifies that references inside unused helpers and {@code match} expressions count as import uses. */
    @Test
    void countsUsesInUnusedHelpersAndInMatches() {
        // JGL301 reports the unused helper itself. Its import still has a use.
        check(LABELS, LABEL, SERVICE, IMPORT_LABEL + "let greeting as Text be label(\"a\")", REPORT, report("", "", "\"a\""));
        check("resources/reports/lib/java.jgl", """
                import java "java.lang.Long.parseLong" as parse
                    accepts value as Text
                    returns Number
                    fails with Invalid on "java.lang.NumberFormatException"
                """, REPORT, """
                import parse from "./lib/java"
                resource Report
                    endpoint GET "/"
                        allow public
                        match parse("1")
                            on success value
                                return {"value": value} with 200
                            on Invalid
                                return {} with 400
                """);
    }

    /** Verifies that an imported name shadowed by an endpoint input is still reported as unused. */
    @Test
    void reportsAnImportShadowedByAnInput() {
        var error = rejects("JGL206", REPORT, 1, "label", LABELS, LABEL, REPORT, report(IMPORT_LABEL, "", "label")
                .replace("allow public\n", "allow public\n        accepts label as Text from query\n"));
        assertEquals(1, error.failures().size());
        isUnused("label", REPORT, 1, error);
    }

    /** Verifies that endpoint resolution errors are ordered ahead of unused-import diagnostics. */
    @Test
    void keepsEndpointFailuresAheadOfUnusedImports() {
        var failures = assertThrows(SourceError.class, () -> check(LABELS, LABEL, TOTAL, "type Total\n    has label as Text",
                ORDER, "import Total from \"./types/total\"\n" + ORDERS,
                REPORT, report(IMPORT_LABEL, "", "missing"))).failures();
        assertEquals(2, failures.size());
        assertEquals("JGL108", failures.getFirst().diagnostic().code());
        assertEquals(REPORT, failures.getFirst().file());
        isUnused("Total", ORDER, 1, failures.getLast());
    }

    /** Verifies that the linked {@link SemanticModel} remains available for navigation when only {@code JGL206} or type errors occur. */
    @Test
    void keepsNavigationForUnusedImports() {
        String[] unused = {LABELS, LABEL, SUMMARY, SUMMARY_TYPE, REPORT,
                report("import Summary from \"./types/summary\"\n" + IMPORT_LABEL, " returns Summary", "\"a\"")};
        var alone = assertThrows(SourceError.class, () -> check(unused));
        assertEquals(List.of("JGL206"), alone.failures().stream().map(f -> f.diagnostic().code()).toList());
        assertNotNull(alone.linkedModel());

        unused[5] = unused[5].replace("\"a\"", "42");
        var mixed = assertThrows(SourceError.class, () -> check(unused));
        assertEquals(List.of("JGL204", "JGL206"), mixed.failures().stream().map(f -> f.diagnostic().code()).toList());
        assertNotNull(mixed.linkedModel());
        var imported = mixed.linkedModel().references().stream()
                .filter(r -> r.relation() == SemanticModel.Relation.IMPORT).toList();
        assertEquals(2, imported.size(), "Navigation covers used and unused imports");

        unused[5] = unused[5].replace("42", "missing");
        assertNull(assertThrows(SourceError.class, () -> check(unused)).linkedModel());
    }

    /** Verifies that {@code JGL206} is also reported for unused imports in named sources passed to {@link Program#parseFiles}. */
    @Test
    void reportsUnusedImportsInNamedSources() {
        String endpoint = "endpoint GET \"/\"\n    allow public\n    return {} with 200";
        var error = rejectsSources(Map.of("a.jgl", "import suffix from \"./b\"\n" + endpoint,
                "b.jgl", "let suffix as Text be \"!\""));
        isUnused("suffix", "a.jgl", 1, error);
        assertNotNull(error.linkedModel());
    }

    /** Verifies that re-checking a {@link ResourceChecker} preserves import usage tracking across runs. */
    @Test
    void remembersUsesWhenCheckingAgain() {
        var checker = new ResourceChecker();
        var scope = checker.newScope();
        scope.helper(LABELS, LABEL);
        scope.helper(SERVICE, IMPORT_LABEL + "let greeting as Text be label(\"Ada\")");
        scope.definition(REPORT, report("import greeting from \"./service\"\n", "", "greeting"));
        checker.check();
        assertEquals(Map.of("label", "Report for Ada"), checker.check().get("/api/reports").body());
    }
}
