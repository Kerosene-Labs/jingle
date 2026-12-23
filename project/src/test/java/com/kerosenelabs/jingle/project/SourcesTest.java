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

/** Tests project discovery, scaffolding, overlay buffers, symlink containment, and import validation in {@link Sources}. */
class SourcesTest {
    @TempDir Path project;

    /**
     * Writes {@code text} to a path relative to {@link #project}, creating parent directories as needed.
     *
     * @param name project-relative file path
     * @param text file contents to write
     * @return the created file path
     * @throws IOException if writing fails
     */
    private Path write(String name, String text) throws IOException {
        Path file = project.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    /**
     * Asserts that loading {@link #project} fails with a {@link SourceError} carrying diagnostic {@code code}.
     *
     * @param code expected diagnostic code
     * @return the thrown {@link SourceError}
     */
    private SourceError fails(String code) {
        var problem = assertThrows(SourceError.class, () -> Sources.load(project));
        assertEquals(code, problem.diagnostic().code(), problem::getMessage);
        return problem;
    }

    /**
     * Verifies {@link Sources#addResource} scaffolds an indented Jingle resource file.
     *
     * @throws Exception if scaffolding or reading fails
     */
    @Test
    void scaffoldsIndentedResources() throws Exception {
        assertEquals("""
                resource Customer
                    endpoint GET "/"
                        return {} with 200
                """, Files.readString(Sources.addResource(project, "Customer")));
    }

    /**
     * Verifies unsaved buffers overlay new and modified files in memory while rejecting path traversal and symlink escapes.
     *
     * @param other external temporary directory used as a symlink target
     * @throws Exception if fixture setup fails
     */
    @Test
    void overlaysNewAndChangedFilesButNeverFollowsLinksOrEscapesTheRoot(@TempDir Path other) throws Exception {
        Path original = Sources.addResource(project, "Customer");
        String text = Files.readString(original);
        String route = "resources/customers/customer.jgl";
        String helper = "resources/customers/lib/new/helper.jgl";
        var buffers = Map.of(route, "import label from \"./lib/new/helper\"\n\n"
                + text.replace("{}", "{\"name\": label}"), helper, "let label as Text be \"new\"");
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

    /**
     * Verifies resources can import helpers supplied only via in-memory buffers and that buffer edits override saved files.
     *
     * @throws Exception if fixture setup fails
     */
    @Test
    void importsUnsavedHelpersFromBuffers() throws Exception {
        Path original = Sources.addResource(project, "Customer");
        String imported = "import label from \"./lib/labels\"\n\n"
                + Files.readString(original).replace("{}", "{\"name\": label}");
        Files.writeString(original, imported);
        var missing = fails("JGL205");
        assertEquals("resources/customers/customer.jgl", missing.file());
        String helper = "resources/customers/lib/labels.jgl";
        var snapshot = Sources.loadProject(project, Map.of(helper, "let label as Text be \"unsaved\""));
        assertEquals(Map.of("name", "unsaved"), snapshot.program().get("/api/customers").body());
        write(helper, "let label as Text be \"saved\"");
        // A buffer that drops the declaration wins over the saved file.
        var dropped = assertThrows(SourceError.class,
                () -> Sources.loadProject(project, Map.of(helper, "let other as Text be \"unsaved\"")));
        assertEquals("JGL205", dropped.diagnostic().code());
        assertEquals(Map.of("name", "saved"), Sources.load(project).get("/api/customers").body());
    }

    /**
     * Verifies {@link Sources#texts} reads valid UTF-8 project files overlaid with buffers without running checks, skipping invalid UTF-8, stray files, and symlinks.
     *
     * @param other external temporary directory used as a symlink target
     * @throws Exception if fixture setup fails
     */
    @Test
    void readsTextsWithBuffersWithoutCheckingThem(@TempDir Path other) throws Exception {
        assertEquals(Map.of(), Sources.texts(project, Map.of()));
        write("resources/reports/report.jgl", "resource");
        write("resources/reports/lib/labels.jgl", "saved");
        write("resources/reports/lib/notes.txt", "notes");
        write("types/status.jgl", "type");
        write("stray.jgl", "stray");
        Files.write(project.resolve("types/binary.jgl"), new byte[]{(byte) 0xff});
        Files.writeString(other.resolve("outside.jgl"), "outside");
        Files.createSymbolicLink(project.resolve("types/linked.jgl"), other.resolve("outside.jgl"));
        Files.createSymbolicLink(project.resolve("resources/linked"), other);
        assertEquals(Map.of("resources/reports/report.jgl", "resource", "resources/reports/lib/labels.jgl", "saved",
                "types/status.jgl", "type"), Sources.texts(project, Map.of()));

        assertEquals(Map.of("resources/reports/report.jgl", "resource", "resources/reports/lib/labels.jgl", "unsaved",
                        "resources/reports/lib/new/file.jgl", "new", "types/status.jgl", "type"),
                Sources.texts(project, Map.of("resources/reports/lib/labels.jgl", "unsaved",
                        "resources/reports/lib/new/file.jgl", "new", "stray.jgl", "unsaved",
                        "types/linked.jgl", "unsaved", "resources/linked/outside.jgl", "unsaved")));
        assertFalse(Files.exists(project.resolve("resources/reports/lib/new")));
        assertThrows(IllegalArgumentException.class, () -> Sources.texts(project, Map.of("../outside.jgl", "bad")));
    }

    /**
     * Verifies symlinked helper files are rejected with {@code JGL202} both from disk and when overlaid by a buffer.
     *
     * @param other external temporary directory used as a symlink target
     * @throws Exception if fixture setup fails
     */
    @Test
    void neverImportsThroughASymlink(@TempDir Path other) throws Exception {
        Path original = Sources.addResource(project, "Customer");
        Files.writeString(original, "import label from \"./lib/labels\"\n\n"
                + Files.readString(original).replace("{}", "{\"name\": label}"));
        Path target = Files.writeString(other.resolve("labels.jgl"), "let label as Text be \"outside\"");
        String helper = "resources/customers/lib/labels.jgl";
        Path link = project.resolve(helper);
        Files.createDirectories(link.getParent());
        Files.createSymbolicLink(link, target);
        assertEquals(helper, fails("JGL202").file());
        var buffered = assertThrows(SourceError.class,
                () -> Sources.loadProject(project, Map.of(helper, "let label as Text be \"unsaved\"")));
        assertEquals("JGL202", buffered.diagnostic().code());
    }

    /**
     * Verifies standalone files outside a project layout cannot resolve relative imports.
     *
     * @throws Exception if writing fixture files fails
     */
    @Test
    void rejectsImportsInAFileOutsideAProject() throws Exception {
        Path alone = write("drafts/draft.jgl", "import label from \"./labels\"\nendpoint GET \"/\"\n"
                + "    allow public\n    return {\"label\": label} with 200");
        write("drafts/labels.jgl", "let label as Text be \"never read\"");
        var error = assertThrows(SourceError.class, () -> Sources.check(alone));
        assertEquals("JGL205", error.diagnostic().code());
    }

    /**
     * Verifies unexpected files under a project root are rejected with {@code JGL202} by both {@link Sources#load} and {@link Sources#inspect}.
     *
     * @param path unexpected project-relative path to create
     * @throws Exception if fixture setup fails
     */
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

    /**
     * Verifies a resource definition whose name disagrees with its file path fails with {@code JGL202}.
     *
     * @throws Exception if fixture setup fails
     */
    @Test
    void rejectsADefinitionThatDisagreesWithItsPath() throws Exception {
        Path file = Sources.addResource(project, "Customer");
        Files.writeString(file, Files.readString(file).replace("Customer", "Report"));
        assertEquals("resources/customers/customer.jgl", fails("JGL202").file());
    }

    /**
     * Verifies types are shareable across resources, helpers remain private to their owning resource, and duplicate type names fail with {@code JGL203}.
     *
     * @throws Exception if fixture setup fails
     */
    @Test
    void sharesTypesButKeepsHelpersPrivate() throws Exception {
        write("resources/reports/types/summary.jgl", "type Summary\n    has label as Text");
        write("resources/reports/service.jgl", "let label as Text be \"local\"");
        String endpoint = """
                    endpoint GET "/" returns Summary
                        allow public
                        return {"label": label} with 200
                """;
        write("resources/reports/report.jgl", """
                import Summary from "./types/summary"
                import label from "./service"
                resource Report
                """ + endpoint);
        String account = "import Summary from \"resources/reports/types/summary\"\nresource Account\n" + endpoint;
        write("resources/accounts/account.jgl", account);
        assertEquals("resources/accounts/account.jgl", fails("JGL108").file());
        write("resources/accounts/lib/labels.jgl", "let label as Text be \"account\"");
        write("resources/accounts/account.jgl", "import label from \"./lib/labels\"\n" + account);
        var program = Sources.load(project);
        assertEquals(Map.of("label", "account"), program.get("/api/accounts").body());
        assertEquals(Map.of("label", "local"), program.get("/api/reports").body());
        write("types/conflict.jgl", "type Summary\n    has label as Text");
        assertTrue(fails("JGL203").getMessage().contains("types/conflict.jgl"));
    }

    /**
     * Verifies type files permit only one type declaration ({@code JGL203}) and every success branch is checked against the declared return type ({@code JGL204}).
     *
     * @throws Exception if fixture setup fails
     */
    @Test
    void checksEverySuccessBranchAndEnforcesOneTypePerFile() throws Exception {
        String type = "type Status\n    has ready as Boolean\n";
        write("types/status.jgl", type + type);
        write("resources/health/health.jgl", """
                import Status from "types/status"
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
        assertEquals(8, fails("JGL204").diagnostic().line());
    }

    /**
     * Verifies misplaced helper, policy, and endpoint files outside their designated directories fail with {@code JGL202}.
     *
     * @throws Exception if fixture setup fails
     */
    @Test
    void rejectsMisplacedCodeAndNeverSilentlyAcceptsPolicies() throws Exception {
        var file = write("resources/reports/other.jgl", "let a as Number be 1");
        assertTrue(fails("JGL202").getMessage().contains("lib/"));
        Files.delete(file);
        fails("JGL202");
        write("resources/reports/policy.jgl", "allow public");
        fails("JGL202");
        Files.delete(file.resolveSibling("policy.jgl"));
        write("resources/reports/lib/test.jgl", "endpoint GET \"/\"\n    allow public\n    return {} with 200");
        fails("JGL202");
    }

    /**
     * Verifies {@link Sources#load} and {@link Sources#inspect} require project directories while {@link Sources#check} accepts both in-project and standalone files.
     *
     * @throws Exception if fixture setup fails
     */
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
