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
        for (String name : List.of("Service", "Policy", "Validation", "Error", "Event", "Errors", "Events", "Test",
                "Tests", "GET", "Text", "Integer", "Boolean")) {
            assertEquals(1, add(name), name);
            assertFalse(Files.exists(project.resolve("resources")));
        }
        write("resources/services/service.jgl",
                "resource Service\n    endpoint GET \"/\"\n        allow public\n        return {} with 200\n");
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
        assertEquals(200, program.get("/api/people").status());
        assertEquals(200, program.get("/api/order_items").status());
        assertEquals(404, program.get("/api").status());
        assertEquals(404, program.get("/").status());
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
}
