package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.project.Sources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Integration tests for {@code jingle add resource} naming rules, plural scaffolding, and layout guards. */
class ResourceIT {
    @TempDir Path project;

    /**
     * Writes {@code text} to a path relative to {@link #project}, creating parent directories as needed.
     *
     * @param name project-relative file path
     * @param text file contents
     * @return written file path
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
     * @return thrown {@link SourceError}
     */
    private SourceError fails(String code) {
        var problem = assertThrows(SourceError.class, () -> Sources.load(project));
        assertEquals(code, problem.diagnostic().code(), problem::getMessage);
        return problem;
    }

    /**
     * Runs {@code jingle add resource <name>} inside {@link #project} and returns its exit code.
     *
     * @param name resource name to scaffold
     * @return process exit code
     * @throws Exception if running the CLI fails
     */
    private int add(String name) throws Exception {
        var process = CliIT.command("add", "resource", name).directory(project.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            return process.exitValue();
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies reserved support, HTTP verb, and type names are rejected before creating any files and fail with {@code JGL201} when handwritten.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void reservesSupportNamesBeforeCreatingAnythingAndOnHandwrittenDefinitions() throws Exception {
        for (String name : List.of("Service", "Policy", "Validation", "Error", "Event", "Errors", "Events", "Test",
                "Tests", "GET", "Text", "Number", "Boolean")) {
            assertEquals(1, add(name), name);
            assertFalse(Files.exists(project.resolve("resources")));
        }
        write("resources/services/service.jgl",
                "resource Service\n    endpoint GET \"/\"\n        allow public\n        return {} with 200\n");
        assertEquals("resources/services/service.jgl", fails("JGL201").file());
    }

    /**
     * Verifies irregular and multi-word resource names scaffold pluralized routes and re-running {@code add} preserves existing files.
     *
     * @throws Exception if running the CLI or loading the project fails
     */
    @Test
    void scaffoldsPluralResourcesAndPreservesExistingDefinitions() throws Exception {
        assertEquals(0, add("Person"));
        assertEquals(0, add("OrderItem"));
        Path file = project.resolve("resources/people/person.jgl");
        Files.writeString(file, Files.readString(file) + "# keep\n");
        assertEquals(2, add("Person"));
        assertTrue(Files.readString(file).contains("# keep"));
        var program = Sources.load(project);
        assertEquals(200, program.get("/api/people").status());
        assertEquals(200, program.get("/api/order_items").status());
        assertEquals(404, program.get("/api").status());
        assertEquals(404, program.get("/").status());
    }

    /**
     * Verifies {@code add resource} refuses legacy {@code src/} layouts and symlinked {@code resources/} directories without writing outside the project.
     *
     * @param other external temporary directory used as a symlink target
     * @throws Exception if fixture setup or running the CLI fails
     */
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
}
