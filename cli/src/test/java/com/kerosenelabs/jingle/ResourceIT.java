package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ResourceIT {
    @TempDir Path project;

    private Path write(String name, String text) throws IOException {
        Path file = project.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private SourceError fails(String code) {
        var problem = assertThrows(SourceError.class, () -> Sources.load(project));
        assertEquals(code, problem.diagnostic().code(), problem::getMessage);
        return problem;
    }

    private int add(String name) throws Exception {
        var process = CliIT.command("add", "resource", name).directory(project.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            return process.exitValue();
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void reservesSupportNamesBeforeCreatingAnythingAndOnHandwrittenDefinitions() throws Exception {
        for (String name : List.of("Service", "Policy", "Validation", "Error", "Event", "Errors", "Events", "Tests")) {
            assertEquals(1, add(name), name);
            assertFalse(Files.exists(project.resolve("resources")));
        }
        write("resources/services/service.jgl", "resource Service\nend");
        assertEquals("resources/services/service.jgl", fails("JGL201").file());
    }

    @Test
    void scaffoldsPluralResourcesAndPreservesExistingDefinitions() throws Exception {
        assertEquals(0, add("Person"));
        assertEquals(0, add("OrderItem"));
        Path file = project.resolve("resources/people/person.jgl");
        Files.writeString(file, Files.readString(file) + "# keep\n");
        assertEquals(2, add("Person"));
        assertTrue(Files.readString(file).contains("# keep"));
        var program = Sources.load(project);
        assertEquals(200, program.get("/people").status());
        assertEquals(200, program.get("/order_items").status());
        assertEquals(404, program.get("/").status());
    }

    @Test
    void sharesTypesButKeepsHelpersPrivate() throws Exception {
        write("resources/reports/types/summary.jgl", "type Summary\nhas label as Text\nend");
        write("resources/reports/service.jgl", "let label be \"local\"");
        String endpoint = """
                endpoint GET "/" returns Summary
                    allow public
                    return {"label": label} with 200
                end
                end
                """;
        write("resources/reports/report.jgl", "resource Report\n" + endpoint);
        write("resources/accounts/account.jgl", "resource Account\n" + endpoint);
        assertEquals("resources/accounts/account.jgl", fails("JGL108").file());
        write("resources/accounts/lib/labels.jgl", "let label be \"account\"");
        var program = Sources.load(project);
        assertEquals(Map.of("label", "account"), program.get("/accounts").body());
        assertEquals(Map.of("label", "local"), program.get("/reports").body());
        write("types/conflict.jgl", "type Summary\nhas label as Text\nend");
        assertTrue(fails("JGL203").getMessage().contains("types/conflict.jgl"));
    }

    @Test
    void checksEverySuccessBranchAndEnforcesOneTypePerFile() throws Exception {
        String type = "type Status\nhas ready as Boolean\nend\n";
        write("types/status.jgl", type + type);
        write("resources/health/health.jgl", """
                resource Health
                    endpoint GET "/" returns Status
                        allow public
                        if true
                            return {"ready": true} with 200
                        else
                            return {"ready": "no"} with 200
                        end
                    end
                end
                """);
        assertEquals(4, fails("JGL203").diagnostic().line());
        write("types/status.jgl", type);
        assertEquals(7, fails("JGL204").diagnostic().line());
    }

    @Test
    void refusesMixedLayoutsAndSymlinks(@TempDir Path other) throws Exception {
        Path legacy = write("src/main.jgl", "broken");
        assertEquals(1, add("Customer"));
        assertFalse(Files.exists(project.resolve("resources")));
        Files.delete(legacy);
        Files.delete(legacy.getParent());
        Files.createSymbolicLink(project.resolve("resources"), other);
        fails("JGL202");
        assertEquals(2, add("Customer"));
        assertFalse(Files.exists(other.resolve("customers")));
    }

    @Test
    void rejectsMisplacedCodeAndNeverSilentlyAcceptsPolicies() throws Exception {
        var file = write("resources/reports/other.jgl", "let a be 1");
        assertTrue(fails("JGL202").getMessage().contains("lib/"));
        Files.delete(file);
        fails("JGL202");
        write("resources/reports/policy.jgl", "allow public");
        fails("JGL202");
        Files.delete(file.resolveSibling("policy.jgl"));
        write("resources/reports/lib/test.jgl", Files.readString(CliIT.EXAMPLES.resolve("health.jgl")));
        fails("JGL202");
    }
}
