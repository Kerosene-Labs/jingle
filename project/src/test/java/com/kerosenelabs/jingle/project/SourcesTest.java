package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.SourceError;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SourcesTest {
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
    void rejectsMisplacedCodeAndNeverSilentlyAcceptsPolicies() throws Exception {
        var file = write("resources/reports/other.jgl", "let a be 1");
        assertTrue(fails("JGL202").getMessage().contains("lib/"));
        Files.delete(file);
        fails("JGL202");
        write("resources/reports/policy.jgl", "allow public");
        fails("JGL202");
        Files.delete(file.resolveSibling("policy.jgl"));
        write("resources/reports/lib/test.jgl", Files.readString(Path.of("../docs/examples/health.jgl")));
        fails("JGL202");
    }
}
