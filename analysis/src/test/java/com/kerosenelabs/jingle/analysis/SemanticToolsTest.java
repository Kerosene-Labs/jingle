package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.project.Sources;
import com.kerosenelabs.jingle.analysis.SemanticTools;
import com.kerosenelabs.jingle.analysis.StaticAnalysis;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises {@link SemanticTools} and {@link Importables} over example projects and synthetic resources. */
class SemanticToolsTest {

    /**
     * Verifies symbol selection, hover text, signature formatting, references, and completion at positions in the analysis example.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void selectsHoveresAndCompletes() throws Exception {
        var analysis = new StaticAnalysis(Sources.load(Path.of("../docs/examples/analysis")));
        var tools = new SemanticTools(analysis);
        var file = "resources/greetings/greeting.jgl";

        var selection = tools.at(file, new Position(0, 14));
        assertNotNull(selection);
        assertNotNull(selection.get().declaration());
        assertNotNull(selection.get().site());

        assertNotNull(tools.hover(selection.get().declaration()));
        assertNotNull(tools.signature(selection.get().declaration()));
        assertNotNull(tools.references(selection.get().declaration(), true));
        tools.complete(file, new Position(14, 10), false);
    }

    /**
     * Verifies signature help is returned with label and parameter labels at call sites in the analysis example.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void signatureHelpAtACallSite() throws Exception {
        var analysis = new StaticAnalysis(Sources.load(Path.of("../docs/examples/analysis")));
        var tools = new SemanticTools(analysis);
        var file = "resources/greetings/greeting.jgl";
        assertNotNull(tools.signatureAt(file, new Position(4, 30)));
        var help = tools.signatureAt(file, new Position(9, 24));
        assertTrue(help.isPresent());
        assertNotNull(help.get().label());
        assertNotNull(help.get().labels());
    }

    /** Verifies scheduled jobs avoid {@code JGL301}, access rules appear in hover text, payload variants format signatures, and {@code choice}/{@code type} files are importable. */
    @Test
    void tracksScheduledJobsAccessRulesPayloadVariantsAndNestedChoices() {
        var checker = new com.kerosenelabs.jingle.ResourceChecker();
        checker.newScope().definition("resources/tasks/task.jgl", """
                persistent resource Task
                    has title as Text
                    access
                        role "admin" has delete

                    function sweep returns Number
                        return 1

                    function maybeVal returns Optional of Number
                        return present(1)

                    function tryVal returns Result of Number or Text
                        return failure("err")

                    every 5 minutes
                        run sweep

                    endpoint GET "/check"
                        match maybeVal()
                            on present v
                                return {"v": v} with 200
                            on absent
                                match tryVal()
                                    on success ok
                                        return {"v": ok} with 200
                                    on failure why
                                        return {"err": why} with 400
                """);
        var program = checker.check();
        var analysis = new StaticAnalysis(program);
        assertEquals(java.util.List.of(), analysis.warnings(), "Scheduled job target must not trigger JGL301");

        var tools = new SemanticTools(analysis);
        for (var sym : analysis.model().symbols()) {
            if (sym.kind() == Kind.ENDPOINT && sym.name().contains("/check")) {
                assertTrue(tools.hover(sym).contains("Authenticated access"), tools.hover(sym));
            }
            if (sym.kind() == Kind.ENDPOINT && sym.name().startsWith("DELETE")) {
                assertTrue(tools.hover(sym).contains("Role 'admin' access"), tools.hover(sym));
            }
            if (sym.kind() == Kind.PAYLOAD && sym.name().equals("v")) {
                assertEquals("on present v (Number)", tools.signature(sym));
            }
            if (sym.kind() == Kind.PAYLOAD && sym.name().equals("why")) {
                assertEquals("on failure why (Text)", tools.signature(sym));
            }
            if (sym.kind() == Kind.FUNCTION && sym.name().equals("sweep")) {
                assertEquals(1, tools.references(sym, false).size());
            }
        }

        var texts = java.util.Map.of(
                "types/priority.jgl", "choice Priority\n    \"low\"\n    \"high\"\n",
                "resources/ops/playbooks/types/sla.jgl", "type Sla\n    has hours as Number\n",
                "resources/ops/playbooks/lib/types/secret.jgl", "let secret as Text be \"x\"\n",
                "resources/sales/deals/deal.jgl", "resource Deal\n"
        );
        var candidates = Importables.of(texts, "resources/sales/deals/deal.jgl");
        assertEquals(java.util.List.of(
                new Importables.Candidate("Sla", "resources/ops/playbooks/types/sla"),
                new Importables.Candidate("Priority", "types/priority")
        ), candidates);
    }
}
