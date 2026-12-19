package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.SourceError;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    void scaffoldsIndentedResources() throws Exception {
        assertEquals("""
                resource Customer
                    endpoint GET "/"
                        allow public
                        return {} with 200
                """, Files.readString(Sources.addResource(project, "Customer")));
    }

    @Test
    void overlaysNewAndChangedFilesButNeverFollowsLinksOrEscapesTheRoot(@TempDir Path other) throws Exception {
        Path original = Sources.addResource(project, "Customer");
        String text = Files.readString(original);
        String route = "resources/customers/customer.jgl";
        String helper = "resources/customers/lib/new/helper.jgl";
        var buffers = Map.of(route, text.replace("{}", "{\"name\": label}"), helper, "let label as Text be \"new\"");
        var snapshot = Sources.loadProject(project, buffers);
        assertEquals(Map.of("name", "new"), snapshot.program().get("/api/customers").body());
        assertEquals(buffers, snapshot.texts());
        assertFalse(Files.exists(project.resolve(helper)));
        assertEquals(text, Files.readString(original));
        for (String path : java.util.List.of("../outside.jgl", "types/../file.jgl", original.toString())) {
            assertThrows(IllegalArgumentException.class, () -> Sources.loadProject(project, Map.of(path, "bad")));
        }
        String nested = route + "/unreachable.jgl";
        var blocked = assertThrows(SourceError.class, () -> Sources.loadProject(project, Map.of(nested, "invalid")));
        assertEquals("JGL202", blocked.diagnostic().code());
        assertEquals(nested, blocked.file());
        Files.createSymbolicLink(project.resolve("resources/customers/lib"), other);
        assertThrows(SourceError.class, () -> Sources.loadProject(project, buffers));
        assertTrue(Sources.projectRoot(project, project.resolve(helper)).isEmpty());
        assertTrue(Sources.projectRoot(project, other.resolve("file.jgl")).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"stray.jgl", "routes/extra.jgl", "resouces/users/user.jgl", "lib/nested/helper.jgl",
            "resources/extra.jgl", "resources/customers/foo.jgl", "resources/customers/lib/notes.txt",
            "resources/customers/types/notes.txt", "types/notes.txt"})
    void rejectsUnexpectedFilesEvenWhenTheServiceIsValid(String path) throws Exception {
        Sources.addResource(project, "Customer");
        write("README.md", "Notes");
        write(".zed/settings.json", "{}");
        assertEquals(200, Sources.load(project).get("/api/customers").status());
        write(path, "# misplaced");
        assertEquals(path, fails("JGL202").file());
        assertEquals(path, assertThrows(SourceError.class, () -> Sources.inspect(project)).file());
    }

    @Test
    void rejectsADefinitionThatDisagreesWithItsPath() throws Exception {
        Path file = Sources.addResource(project, "Customer");
        Files.writeString(file, Files.readString(file).replace("Customer", "Report"));
        assertEquals("resources/customers/customer.jgl", fails("JGL202").file());
    }

    @Test
    void sharesTypesButKeepsHelpersPrivate() throws Exception {
        write("resources/reports/types/summary.jgl", "type Summary\n    has label as Text");
        write("resources/reports/service.jgl", "let label as Text be \"local\"");
        String endpoint = """
                    endpoint GET "/" returns Summary
                        allow public
                        return {"label": label} with 200
                """;
        write("resources/reports/report.jgl", "resource Report\n" + endpoint);
        write("resources/accounts/account.jgl", "resource Account\n" + endpoint);
        assertEquals("resources/accounts/account.jgl", fails("JGL108").file());
        write("resources/accounts/lib/labels.jgl", "let label as Text be \"account\"");
        var program = Sources.load(project);
        assertEquals(Map.of("label", "account"), program.get("/api/accounts").body());
        assertEquals(Map.of("label", "local"), program.get("/api/reports").body());
        write("types/conflict.jgl", "type Summary\n    has label as Text");
        assertTrue(fails("JGL203").getMessage().contains("types/conflict.jgl"));
    }

    @Test
    void checksEverySuccessBranchAndEnforcesOneTypePerFile() throws Exception {
        String type = "type Status\n    has ready as Boolean\n";
        write("types/status.jgl", type + type);
        write("resources/health/health.jgl", """
                resource Health
                    endpoint GET "/" returns Status
                        allow public
                        if true
                            return {"ready": true} with 200
                        else
                            return {"ready": "no"} with 200
                """);
        assertEquals(3, fails("JGL203").diagnostic().line());
        write("types/status.jgl", type);
        assertEquals(7, fails("JGL204").diagnostic().line());
    }

    @Test
    void rejectsMisplacedCodeAndNeverSilentlyAcceptsPolicies() throws Exception {
        var file = write("resources/reports/other.jgl", "let a as Integer be 1");
        assertTrue(fails("JGL202").getMessage().contains("lib/"));
        Files.delete(file);
        fails("JGL202");
        write("resources/reports/policy.jgl", "allow public");
        fails("JGL202");
        Files.delete(file.resolveSibling("policy.jgl"));
        write("resources/reports/lib/test.jgl", "endpoint GET \"/\"\n    allow public\n    return {} with 200");
        fails("JGL202");
    }

    @Test
    void runsOnlyProjectsAndChecksSingleFiles() throws Exception {
        Path examples = Path.of("../docs/examples");
        Path item = examples.resolve("store/resources/items/item.jgl");
        assertTrue(assertThrows(java.io.IOException.class, () -> Sources.load(item)).getMessage().contains("jingle check"));
        assertThrows(java.io.IOException.class, () -> Sources.inspect(item));
        assertThrows(java.io.IOException.class, () -> Sources.load(examples.resolve("absent")));
        // The definition uses a type and a helper from its project.
        assertNotNull(Sources.check(examples.resolve("catalog/resources/reports/report.jgl")));
        assertNotNull(Sources.check(examples.resolve("catalog/types/status.jgl")));
        // Outside a project, a definition stands alone and its file name does not matter.
        Path alone = write("drafts/any name.jgl", Files.readString(item));
        assertNotNull(Sources.check(alone));
        Files.writeString(alone, Files.readString(item).replace("title as Text", "title as Missing"));
        assertThrows(SourceError.class, () -> Sources.check(alone));
    }
}
