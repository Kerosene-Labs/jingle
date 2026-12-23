package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.project.Sources;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Tests {@link StaticAnalysis}, {@link AnalysisReport}, {@link SemanticTools}, and {@link Rename} across valid and invalid Jingle projects. */
class StaticAnalysisTest {
    private static final Path EXAMPLES = Path.of("../docs/examples");

    /**
     * Finds the first symbol in {@code analysis} matching {@code name}.
     *
     * @param analysis the completed static analysis to query
     * @param name exact symbol name to look up
     * @return the first matching {@link Symbol}
     */
    private static Symbol symbol(StaticAnalysis analysis, String name) {
        return analysis.model().symbols().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    /** Verifies partial-link models index only resolved field uses during response-field mismatches and return no linked model when unrelated errors are mixed in. */
    @Test
    void indexesOnlyResolvedUsesDuringAFieldChangeAndRejectsIncompleteLinks() {
        var project = Path.of("../fixtures/invalid/response-fields");
        var mismatch = assertThrows(SourceError.class, () -> Sources.load(project));
        assertEquals(4, mismatch.failures().size());
        assertNotNull(mismatch.linkedModel());
        var analysis = new StaticAnalysis(mismatch.linkedModel());
        var tools = new SemanticTools(analysis);
        var label = symbol(analysis, "label");
        assertEquals(2, analysis.references(label).size());
        assertEquals(2, analysis.responsesFor(label).size());
        String report = "resources/reports/report.jgl";
        assertTrue(tools.at(report, new Position(5, 34)).isEmpty(), "An extra key has no field declaration");
        assertTrue(analysis.model().symbols().stream().noneMatch(s -> s.name().equals("extra")));
        var active = analysis.model().symbols().stream()
                .filter(s -> s.kind() == Kind.FIELD && s.name().equals("active")).findFirst().orElseThrow();
        assertTrue(analysis.references(active).isEmpty());
        assertTrue(analysis.affectedBy(active).contains(symbol(analysis, "GET /reports")));

        var mixed = assertThrows(SourceError.class, () -> Sources.loadProject(project, Map.of(
                "resources/orders/order.jgl", """
                        resource Order
                            endpoint GET "/"
                                allow public
                                return {"name": missing} with 200
                        """)));
        assertTrue(mixed.failures().stream().anyMatch(f -> f.field() != null));
        assertTrue(mixed.failures().stream().anyMatch(f -> f.diagnostic().code().equals("JGL108")));
        assertNull(mixed.linkedModel());
    }

    /**
     * Verifies static analysis distinguishes call sites from reads, classifies effects and execution tiers, and traces indirect impact through initializers.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void separatesCallsFromReadsAndTracesIndirectImpactThroughInitializers() throws Exception {
        var analysis = StaticAnalysis.check(EXAMPLES.resolve("analysis"));
        var greet = symbol(analysis, "greet");
        var prefix = symbol(analysis, "prefix");
        var endpoint = symbol(analysis, "GET /greetings/{name}");
        assertEquals(List.of(prefix), analysis.summary(greet).captures());
        assertEquals(StaticAnalysis.Execution.REQUIRES_CONSTANTS, analysis.summary(greet).execution());
        assertEquals(List.of(Effect.READ_PATH, Effect.RESPOND), analysis.summary(endpoint).effects());
        assertEquals(StaticAnalysis.Execution.LOCAL_ONLY, analysis.summary(endpoint).execution());
        assertEquals(List.of("welcome", "greet", "GET /greetings/{name}", "message"),
                analysis.affectedBy(prefix).stream().map(Symbol::name).toList());
        assertEquals(greet.at(), analysis.outgoingCalls(endpoint).getFirst().call().target());
        assertEquals(endpoint.at(), analysis.caller(analysis.incomingCalls(greet).getFirst().call()));
        assertEquals(Relation.READ, analysis.references(prefix).getFirst().relation());
        assertEquals(Relation.CALL, analysis.references(greet).getFirst().relation());
        assertTrue(analysis.warnings().isEmpty());
    }

    /**
     * Verifies guard dependencies are separated from independent call arguments and joined results in the call hierarchy and impact report.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void separatesGuardDependenciesFromIndependentInputsAndJoinsResults() throws Exception {
        var program = Sources.load(EXAMPLES.resolve("tags"));
        var analysis = new StaticAnalysis(program);
        var report = new AnalysisReport(analysis);
        var calls = report.impact(symbol(analysis, "GET /tags")).calls();
        assertEquals(List.of("valid", "decorate", "decorate", "combine"),
                calls.stream().map(c -> c.target().name()).toList());
        assertTrue(calls.getFirst().guards().isEmpty());
        for (int i = 1; i < calls.size(); i++) {
            var guard = calls.get(i).guards().getFirst();
            assertTrue(guard.expected());
            assertEquals("left", guard.reads().getFirst().name());
            assertEquals(List.of(calls.getFirst().source()), guard.requiredCalls());
        }
        var incoming = report.hierarchy(symbol(analysis, "decorate")).incoming();
        assertEquals(calls.subList(1, 3), incoming);
        for (int i = 0; i < 2; i++) {
            var arg = incoming.get(i).arguments().getFirst();
            assertEquals(i == 0 ? "left" : "right", arg.reads().getFirst().name());
            assertEquals("value", arg.parameter().name());
            assertTrue(arg.requiredCalls().isEmpty());
            var join = calls.getLast().arguments().get(i);
            assertEquals(i == 0 ? "first" : "second", join.parameter().name());
            assertEquals(List.of(incoming.get(i).source()), join.requiredCalls());
        }
        assertEquals(Map.of("tags", "[one] [two]"), program.get("/api/tags?left=one&right=two").body());
        assertEquals(400, program.get("/api/tags?left=&right=two").status());
    }

    /** Verifies prerequisite tracking follows aliased constants and nested calls inside an {@code else} branch with negated guard expectation. */
    @Test
    void followsAliasedConstantsAndNestedCallsInTheElseBranch() {
        var program = Program.parse("""
                function tag returns Text
                    accepts value as Text
                    return value
                let prefix as Text be tag("hello")
                endpoint GET "/"
                    allow public
                    accepts enabled as Boolean from query
                    if enabled
                        return {"text": "yes"} with 200
                    else
                        let alias as Text be prefix
                        return {"text": tag(tag(alias))} with 200
                """);
        var report = new AnalysisReport(new StaticAnalysis(program));
        var calls = report.inventory().calls();
        assertEquals(3, calls.size());
        assertFalse(calls.getLast().guards().getFirst().expected());
        assertEquals("enabled", calls.getLast().guards().getFirst().reads().getFirst().name());
        assertEquals(List.of(calls.getFirst().source()), calls.getLast().arguments().getFirst().requiredCalls());
        assertEquals(List.of(calls.getLast().source(), calls.getFirst().source()),
                calls.get(1).arguments().getFirst().requiredCalls());
    }

    /** Verifies function parameters remain distinct from endpoint path inputs and unused helpers/bindings produce diagnostics. */
    @Test
    void keepsFunctionParametersSeparateFromEndpointInputsAndHighlightsDeadHelpers() {
        var program = Program.parse("""
                function dead returns Text
                    accepts name as Text
                    return other()
                function other returns Text
                    return "unused"
                endpoint GET "/{name}"
                    allow public
                    accepts name as Text from path
                    let unused as Text be "!"
                    return {"name": name} with 200
                """);
        var analysis = new StaticAnalysis(program);
        assertEquals(4, analysis.warnings().size());
        var tools = new SemanticTools(analysis);
        var input = tools.at("", new Position(5, 16)).orElseThrow().declaration();
        assertEquals(Kind.INPUT, input.kind());
        assertEquals(List.of(Relation.PLACEHOLDER, Relation.READ),
                analysis.references(input).stream().map(Reference::relation).toList());
        assertEquals(Kind.PARAMETER, tools.at("", new Position(1, 12)).orElseThrow().declaration().kind());
        assertEquals(input, tools.at("", new Position(9, 21)).orElseThrow().declaration());
        assertTrue(tools.at("", new Position(9, 25)).isEmpty());
    }

    /** Verifies completions and renames stay scoped to a single conditional branch even when sibling branches reuse the same identifier spelling. */
    @Test
    void scopesCompletionsAndRenamesToOneBranchEvenWithSameSpelling() {
        var snapshot = Sources.Snapshot.standalone(Map.of("file", """
                endpoint GET "/"
                    allow public
                    accepts enabled as Boolean from query
                    if enabled
                        let label as Text be "yes"
                        let suffix as Text be "!"
                        return {"label": label + suffix} with 200
                    else
                        let label as Text be "no"
                        return {"label": label} with 200
                """));
        var analysis = new StaticAnalysis(snapshot.program());
        var tools = new SemanticTools(analysis);
        var yes = tools.at("file", new Position(6, 26)).orElseThrow().declaration();
        var no = tools.at("file", new Position(9, 26)).orElseThrow().declaration();
        assertNotEquals(yes.at(), no.at());
        assertEquals(2, Rename.preview(snapshot, tools, yes, "answer").size());
        assertEquals(List.of("enabled", "label"), tools.complete("file", new Position(9, 26), false)
                .stream().map(SemanticTools.Completion::name).toList());
        assertEquals(List.of("enabled"), tools.complete("file", new Position(4, 14), false)
                .stream().map(SemanticTools.Completion::name).toList());
        assertThrows(IllegalArgumentException.class, () -> Rename.preview(snapshot, tools, yes, "suffix"));
    }

    /** Verifies renaming a path parameter edits only the raw parameter span inside Unicode-escaped path templates without corrupting surrounding escapes. */
    @Test
    void renamesOnlyTheRawParameterSpanInsideEscapedPathTemplates() {
        String path = "\"\\/api/\\u007bna\\u006de\\u007d/{id}\"";
        var snapshot = Sources.Snapshot.standalone(Map.of("route", """
                endpoint GET %s
                    allow public
                    accepts name as Text from path
                    accepts id as Number from path
                    return {"name": name, "id": id} with 200
                """.formatted(path)));
        var analysis = new StaticAnalysis(snapshot.program());
        var tools = new SemanticTools(analysis);
        var input = symbol(analysis, "name");
        var escaped = analysis.references(input).getFirst().at();
        assertEquals(9, escaped.end().character() - escaped.start().character());
        assertEquals(input, tools.at("route", escaped.start()).orElseThrow().declaration());
        var edits = Rename.preview(snapshot, tools, input, "person");
        assertEquals(3, edits.size());
        var text = Rename.apply(snapshot.texts().get("route"), edits);
        assertTrue(text.contains("\\u007bperson\\u007d/{id}"));
        assertEquals("Ada", Program.parse(text).get("/api/api/Ada/1").body().get("name"));
    }

    /** Verifies renaming rejects silent variable capture and reserved keywords even when the resulting program would still type-check. */
    @Test
    void rejectsSilentCaptureEvenWhenTheNewProgramTypeChecks() {
        var snapshot = Sources.Snapshot.standalone(Map.of("file", """
                let prefix as Text be "a"
                function greet returns Text
                    accepts name as Text
                    return prefix + name
                endpoint GET "/"
                    allow public
                    return {"v": greet("b")} with 200
                """));
        var analysis = new StaticAnalysis(snapshot.program());
        var tools = new SemanticTools(analysis);
        var prefix = symbol(analysis, "prefix");
        var collision = assertThrows(IllegalArgumentException.class, () -> Rename.preview(snapshot, tools, prefix, "name"));
        assertTrue(collision.getMessage().contains("resolves"));
        for (String word : List.of("return", "function", "resource", "type", "has", "returns")) {
            assertThrows(IllegalArgumentException.class, () -> Rename.preview(snapshot, tools, prefix, word));
        }
        assertEquals(2, Rename.preview(snapshot, tools, prefix, "start").size());
    }

    /**
     * Verifies typed response keys resolve to their field declarations for hover, completion, and rename, while unrelated error payloads are skipped.
     *
     * @throws Exception if loading the catalog example project fails
     */
    @Test
    void resolvesTypedKeysButSkipsUnrelatedErrorPayloads() throws Exception {
        Path catalog = EXAMPLES.resolve("catalog");
        String report = "resources/reports/report.jgl";
        var snapshot = Sources.loadProject(catalog, Map.of(report, """
                import label from "./lib/labels"
                import Summary from "./types/summary"
                resource Report
                    endpoint GET "/" returns Summary
                        allow public
                        if true
                            return {"label": label("hi")} with 200
                        else
                            return {"label": "unrelated"} with 404
                """));
        var analysis = new StaticAnalysis(snapshot.program());
        var tools = new SemanticTools(analysis);
        var field = tools.at(report, new Position(6, 21)).orElseThrow().declaration();
        assertEquals(Kind.FIELD, field.kind());
        assertEquals(1, analysis.references(field).size());
        assertTrue(tools.at(report, new Position(8, 21)).isEmpty());
        assertEquals(2, Rename.preview(snapshot, tools, field, "message").size());
        assertEquals(3, Rename.preview(snapshot, tools, symbol(analysis, "Summary"), "ReportSummary").size());
        assertEquals(List.of("label"), tools.complete(report, new Position(6, 30), false).stream()
                .map(SemanticTools.Completion::name).toList());
        assertTrue(tools.complete("resources/health/health.jgl", new Position(5, 5), false).isEmpty());
    }

    /**
     * Verifies response impact traces connect helpers and guard inputs only to the specific response fields and branches they feed.
     *
     * @throws Exception if loading the catalog example project fails
     */
    @Test
    void tracesOnlyTheFieldsFedByAHelperAndTheBranchesSelectedByAnInput() throws Exception {
        String report = "resources/reports/report.jgl";
        var snapshot = Sources.loadProject(EXAMPLES.resolve("catalog"), Map.of(
                "resources/reports/types/summary.jgl", """
                        type Summary
                            has label as Text
                            has visible as Boolean
                        """, report, """
                        import label from "./lib/labels"
                        import Summary from "./types/summary"
                        resource Report
                            endpoint GET "/" returns Summary
                                allow public
                                accepts enabled as Boolean from query
                                if enabled
                                    let title as Text be label("yes")
                                    return {"label": title, "visible": true} with 200
                                else
                                    return {"label": "hidden", "visible": false} with 200
                        """));
        var analysis = new StaticAnalysis(snapshot.program());
        var reportView = new AnalysisReport(analysis);
        var helper = symbol(analysis, "label");
        var helperImpact = reportView.impact(helper).responses();
        assertEquals(1, helperImpact.size());
        var produced = helperImpact.getFirst();
        assertEquals("GET /reports", produced.endpoint().name());
        assertEquals("label", produced.field().name());
        assertEquals("title", produced.reads().getFirst().name());
        assertEquals("label", produced.calls().getFirst().target().name());
        assertEquals(8, produced.calls().getFirst().source().line());
        var field = analysis.model().symbols().stream().filter(s -> s.kind() == Kind.FIELD && s.name().equals("label"))
                .findFirst().orElseThrow();
        assertEquals(2, analysis.responsesFor(field).size());
        assertTrue(new SemanticTools(analysis).hover(field).contains("Returned by GET /reports"));
        var guarded = analysis.responsesFor(symbol(analysis, "enabled"));
        assertEquals(List.of(true, true, false, false), guarded.stream().map(v -> v.guards().getFirst().expected()).toList());
        assertEquals(4, analysis.responsesFor(symbol(analysis, "Summary")).size());
    }

    /** Verifies typo suggestions handle unique single-character edits and case changes while omitting distant unrelated names. */
    @Test
    void handlesUniqueSingleEditsAndRejectsDistantOrTiedRepairs() {
        for (var typo : List.of("nmae", "nam", "namee", "namo", "Name", "other")) {
            var problem = assertThrows(SourceError.class, () -> Program.parse("""
                    endpoint GET "/"
                        allow public
                        accepts name as Text from query
                        return {"v": %s} with 200
                    """.formatted(typo)));
            assertEquals(typo.equals("other") ? null : "name", StaticAnalysis.suggestion(problem));
        }
    }

    private static final String REPORT = "resources/reports/report.jgl";
    private static final String LABELS = "resources/reports/lib/labels.jgl";
    private static final String UNUSED = "resources/reports/lib/unused.jgl";

    /**
     * Loads the catalog example project with the supplied file overrides.
     *
     * @param changes project-relative file overrides to overlay
     * @return the loaded project snapshot
     * @throws Exception if loading the project fails
     */
    private static Sources.Snapshot catalog(Map<String, String> changes) throws Exception {
        return Sources.loadProject(EXAMPLES.resolve("catalog"), changes);
    }

    /**
     * Asserts that loading the catalog project with {@code changes} throws a {@link SourceError}.
     *
     * @param changes project-relative file overrides expected to fail
     * @return the thrown {@link SourceError}
     */
    private static SourceError rejects(Map<String, String> changes) {
        return assertThrows(SourceError.class, () -> catalog(changes));
    }

    /** Verifies a missing import takes precedence over a nearby local spelling typo when reporting a single actionable repair. */
    @Test
    void offersOneRepairWhenANameOnlyNeedsItsImport() {
        // The local 'labels' is one edit away, but 'label' exists and only lacks its import.
        var error = rejects(Map.of(REPORT, """
                web resource Report
                    endpoint GET "/{labels}"
                        allow public
                        accepts labels as Text from path
                        return {"label": label(labels)} with 200
                """));
        assertTrue(error.candidates().contains("labels"));
        assertNull(StaticAnalysis.suggestion(error));
        assertEquals("Unknown name 'label'. Add 'import label from \"./lib/labels\"'.", StaticAnalysis.message(error));
        var json = (Map<?, ?>) AnalysisReport.failure(error).get("error");
        assertFalse(json.containsKey("suggestion"));
        assertEquals("import label from \"./lib/labels\"", json.get("import"));
    }

    /**
     * Builds an override map placing a single import line at the top of the report resource.
     *
     * @param line the import statement to test
     * @return file override map for {@link #REPORT}
     */
    private static Map<String, String> imports(String line) {
        return Map.of(REPORT, line + "\n" + """
                web resource Report
                    endpoint GET "/"
                        allow public
                        return {} with 200
                """);
    }

    /** Verifies misspelled imported names suggest the closest declared name in the target file while wrong paths stand alone as import fixes. */
    @Test
    void suggestsTheNearestNameInAnImportedFile() {
        var error = rejects(imports("import lable from \"./lib/labels\""));
        assertEquals("No type or helper named 'lable' is declared in " + LABELS + ". Did you mean 'label'?",
                StaticAnalysis.message(error));
        var json = (Map<?, ?>) AnalysisReport.failure(error).get("error");
        assertEquals("label", json.get("suggestion"));
        assertFalse(json.containsKey("import"));
        assertEquals("Status", StaticAnalysis.suggestion(rejects(imports("import Staus from \"types/status\""))));
        assertNull(StaticAnalysis.suggestion(rejects(imports("import other from \"./lib/labels\""))));
        // The name is right and only the path is wrong, so the correction stands alone.
        var path = rejects(imports("import label from \"./lib/label\""));
        assertEquals("import label from \"./lib/labels\"", path.importLine());
        assertNull(StaticAnalysis.suggestion(path));
    }

    /** Verifies error payloads do not leak the existence of private helpers belonging to another resource. */
    @Test
    void answersTheSameAboutAnotherResourcesPrivateNames() {
        String secrets = "resources/health/lib/secrets.jgl";
        String secret = "let secret as Text be \"x\"\nlet Summary as Text be \"x\"";
        for (String line : List.of("import secret from \"resources/health/lib/secrets\"",
                "import secert from \"resources/health/lib/secrets\"", "import Health from \"resources/health/health\"",
                "import secert from \"./lib/labels\"", "import secert from \"types/status\"",
                "import secert from \"./lib/secrets\"")) {
            var changes = new java.util.HashMap<>(imports(line));
            var absent = AnalysisReport.failure(rejects(changes));
            changes.put(secrets, secret);
            assertEquals(absent, AnalysisReport.failure(rejects(changes)), line);
        }
        var changes = new java.util.HashMap<>(Map.of(REPORT, """
                import Summary from "./types/summary"
                web resource Report
                    endpoint GET "/"
                        allow public
                        return {"label": Summary} with 200
                """));
        var absent = AnalysisReport.failure(rejects(changes));
        changes.put(secrets, secret);
        assertEquals(absent, AnalysisReport.failure(rejects(changes)));
    }

    /**
     * Verifies imports are recorded as {@link Relation#IMPORT} references without creating false dependency edges or counting unused imports as used.
     *
     * @throws Exception if loading the catalog example project fails
     */
    @Test
    void tracksImportsWithoutCountingThemAsUses() throws Exception {
        var analysis = new StaticAnalysis(catalog(Map.of()).program());
        var tools = new SemanticTools(analysis);
        var label = symbol(analysis, "label");
        var resource = symbol(analysis, "Report");
        var endpoint = symbol(analysis, "GET /reports/{name}");
        var references = analysis.references(label);
        assertEquals(List.of(Relation.IMPORT, Relation.CALL), references.stream().map(Reference::relation).toList());
        var imported = references.getFirst();
        assertEquals(new Span(REPORT, new Position(0, 7), new Position(0, 12)), imported.at());
        assertEquals(resource.at(), imported.from());
        assertEquals(label, tools.at(REPORT, new Position(0, 8)).orElseThrow().declaration());
        assertEquals(List.of(references.getLast()),
                analysis.incomingCalls(label).stream().map(CallSite::call).toList());
        assertEquals(List.of(endpoint), analysis.affectedBy(label), "An import alone doesn't depend on its target");
        assertTrue(analysis.prerequisites(imported.at()).reads().isEmpty());
        assertTrue(analysis.prerequisites(imported.at()).requiredCalls().isEmpty());

        // Every endpoint belongs to the importing resource, but only one uses the alias.
        var effects = new StaticAnalysis(catalog(Map.of("resources/reports/lib/java.jgl", """
                import java "java.lang.Long.toString" as digits
                    accepts value as Number
                    returns Text
                """, REPORT, """
                import digits from "./lib/java"
                resource Report
                    endpoint GET "/digits"
                        allow public
                        return {"value": digits(1)} with 200
                    endpoint GET "/plain"
                        allow public
                        return {"value": "1"} with 200
                """)).program());
        var digits = symbol(effects, "digits");
        assertEquals(List.of("GET /reports/digits"), effects.affectedBy(digits).stream().map(Symbol::name).toList());
        assertEquals(List.of(Effect.RESPOND, Effect.JAVA),
                effects.summary(symbol(effects, "GET /reports/digits")).effects());
        assertEquals(List.of(Effect.RESPOND), effects.summary(symbol(effects, "GET /reports/plain")).effects());

        var dead = new StaticAnalysis(catalog(Map.of(
                "resources/reports/lib/suffix.jgl", "let suffix as Text be \"!\"",
                UNUSED, "import suffix from \"./suffix\"\nlet ending as Text be suffix")).program());
        assertEquals(List.of("Unused declaration 'suffix'.", "Unused declaration 'ending'."),
                dead.warnings().stream().map(StaticAnalysis.Warning::message).toList());
        assertTrue(dead.warnings().stream().allMatch(w -> w.code().equals("JGL301")));
    }

    /** Verifies imports in embedded multi-file sources without a surrounding resource report a {@code null} owner reference. */
    @Test
    void reportsImportsWithoutAResourceInEmbeddedSources() {
        var program = Program.parseFiles(Map.of("b.jgl", "let suffix as Text be \"!\"", "a.jgl", """
                import suffix from "./b"
                endpoint GET "/"
                    allow public
                    return {"value": suffix} with 200
                """));
        var report = new AnalysisReport(new StaticAnalysis(program));
        var imported = report.inventory().references().getFirst();
        assertEquals(Relation.IMPORT, imported.relation());
        assertNull(imported.from());
        assertEquals("suffix", imported.target().name());
    }

    /**
     * Applies only the edits targeting {@code file} to its original text in {@code snapshot}.
     *
     * @param snapshot source snapshot containing the original file text
     * @param file project-relative file path to update
     * @param edits full edit list returned by {@link Rename#preview}
     * @return the updated contents of {@code file}
     */
    private static String renamed(Sources.Snapshot snapshot, String file, List<Rename.Edit> edits) {
        return Rename.apply(snapshot.texts().get(file), edits.stream().filter(e -> e.at().file().equals(file)).toList());
    }

    /**
     * Asserts that renaming symbol {@code from} to {@code to} is rejected with {@link IllegalArgumentException}.
     *
     * @param snapshot project snapshot to analyze
     * @param from existing symbol name to rename
     * @param to conflicting target identifier
     */
    private static void refuses(Sources.Snapshot snapshot, String from, String to) {
        var analysis = new StaticAnalysis(snapshot.program());
        assertThrows(IllegalArgumentException.class,
                () -> Rename.preview(snapshot, new SemanticTools(analysis), symbol(analysis, from), to), to);
    }

    /**
     * Verifies renaming an exported helper updates its declaration, import line, and call site consistently across files.
     *
     * @throws Exception if loading the catalog example project fails
     */
    @Test
    void renamesImports() throws Exception {
        var snapshot = catalog(Map.of());
        var analysis = new StaticAnalysis(snapshot.program());
        var edits = Rename.preview(snapshot, new SemanticTools(analysis), symbol(analysis, "label"), "labels");
        assertEquals(3, edits.size());
        assertTrue(renamed(snapshot, LABELS, edits).startsWith("function labels returns Text"));
        var report = renamed(snapshot, REPORT, edits);
        assertTrue(report.startsWith("import labels from \"./lib/labels\"\n"), report);
        assertTrue(report.contains("{\"label\": labels(name)}"), report);
    }

    /**
     * Verifies renaming rejects collisions with siblings, imports, types, inputs, and locals in any affected file while permitting unrelated endpoint locals.
     *
     * @throws Exception if loading the catalog example project fails
     */
    @Test
    void refusesRenamesThatCollideInAnyAffectedFile() throws Exception {
        String service = "resources/reports/service.jgl";
        var snapshot = catalog(Map.of(
                LABELS, """
                        let prefix as Text be "Report for "
                        function label returns Text
                            accepts name as Text
                            return prefix + name
                        """,
                service, "let ending as Text be \"!\"", REPORT, """
                        import label from "./lib/labels"
                        import ending from "./service"
                        import Summary from "./types/summary"
                        resource Report
                            endpoint GET "/{name}" returns Summary
                                allow public
                                accepts name as Text from path
                                let title as Text be label(name)
                                return {"label": title + ending} with 200
                            endpoint GET "/other/{unrelated}"
                                allow public
                                accepts unrelated as Text from path
                                return {"value": unrelated} with 200
                            endpoint GET "/plain/ending"
                                allow public
                                return {"value": ending} with 200
                        """));
        refuses(snapshot, "label", "prefix");   // Declared beside it.
        refuses(snapshot, "label", "ending");   // Imported by the same file.
        refuses(snapshot, "label", "Summary");  // An imported type, which is a separate table.
        refuses(snapshot, "Summary", "ending"); // The same collision from the type.
        refuses(snapshot, "label", "name");     // An input at the call.
        refuses(snapshot, "ending", "title");   // A local at one of two reads, which would rebind silently.
        refuses(snapshot, "ending", "name");    // An input at the read.
        refuses(snapshot, "title", "ending");   // A local that would capture an import.
        var analysis = new StaticAnalysis(snapshot.program());
        // A local in another endpoint is not visible where the import is used.
        assertEquals(4, Rename.preview(snapshot, new SemanticTools(analysis), symbol(analysis, "ending"), "unrelated").size());
    }

    /**
     * Verifies value and type completion return only names visible at the queried file and position.
     *
     * @throws Exception if loading the catalog example project fails
     */
    @Test
    void completesOnlyVisibleNames() throws Exception {
        var tools = new SemanticTools(new StaticAnalysis(catalog(Map.of(
                "resources/reports/lib/suffix.jgl", "let suffix as Text be \"!\"",
                UNUSED, "import suffix from \"./suffix\"\nlet ending as Text be suffix")).program()));
        assertEquals(List.of("label", "name"), names(tools, REPORT, new Position(7, 25), false));
        assertEquals(List.of("ending", "suffix"), names(tools, UNUSED, new Position(1, 22), false));
        assertEquals(List.of("label"), names(tools, LABELS, new Position(0, 0), false));
        assertEquals(List.of("Summary"), names(tools, REPORT, new Position(4, 36), true));
        assertEquals(List.of("Status"), names(tools, "resources/health/health.jgl", new Position(3, 30), true));
        assertEquals(List.of(), names(tools, LABELS, new Position(0, 0), true));
    }

    /**
     * Returns sorted completion names at the requested position.
     *
     * @param tools semantic tools instance to query
     * @param file project-relative file path
     * @param position cursor position inside {@code file}
     * @param types {@code true} to request type completions, {@code false} for value completions
     * @return sorted list of completion names
     */
    private static List<String> names(SemanticTools tools, String file, Position position, boolean types) {
        return tools.complete(file, position, types).stream().map(SemanticTools.Completion::name).sorted().toList();
    }

    /** Verifies error JSON includes the {@code import} repair field only when an importable file provides the missing name. */
    @Test
    void includesTheImportLineOnlyWhenThereIsOne() {
        for (boolean importable : List.of(true, false)) {
            var sources = Map.of("a.jgl", "endpoint GET \"/\"\n    allow public\n    return {\"v\": suffix} with 200",
                    importable ? "b.jgl" : "b", "let suffix as Text be \"!\"");
            var failure = AnalysisReport.failure(assertThrows(SourceError.class, () -> Program.parseFiles(sources)));
            var detail = (Map<?, ?>) failure.get("error");
            assertEquals(importable ? "import suffix from \"./b\"" : null, detail.get("import"));
            assertEquals(importable, detail.containsKey("import"));
        }
    }
}
