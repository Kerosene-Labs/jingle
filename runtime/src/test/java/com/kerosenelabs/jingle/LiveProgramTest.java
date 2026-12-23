package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.project.Sources;
import com.kerosenelabs.jingle.ui.WebUi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link LiveProgram} hot-reloading of project source files and last-known-good
 * fallback behavior when edits fail to parse or type-check.
 */
class LiveProgramTest {
    /** Shared Jackson mapper passed to {@link ServerLog}. */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Verifies that {@link LiveProgram#pollOnce()} ignores unchanged files, keeps serving
     * the previous valid program and logs {@code reload_failed} on invalid edits, and
     * atomically swaps in the new program once fixed.
     *
     * @param dir temporary project root containing the resource source file
     * @throws Exception if writing or loading project files fails
     */
    @Test
    void reloadsValidChangesAndKeepsLastGoodVersionOnErrors(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("resources/greetings/greeting.jgl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                resource Greeting
                    endpoint GET "/"
                        allow public
                        return {"version": 1} with 200
                """);

        var logOut = new ByteArrayOutputStream();
        var log = new ServerLog(new PrintStream(logOut, true, StandardCharsets.UTF_8), ServerLog.Format.TEXT, JSON);
        Program initial = Sources.load(dir);
        try (var live = new LiveProgram(dir, initial, new WebUi(initial, "test"),
                () -> Sources.load(dir), p -> new WebUi(p, "test"), log)) {

            assertEquals(1L, live.evaluate(new Program.Input(Program.Method.GET, "/api/greetings", null, null)).response().body().get("version"));
            assertFalse(live.pollOnce());

            // Write an invalid change and bump mtime.
            Files.writeString(file, "resource Greeting\n    endpoint GET \"/\"\n        allow public\n        return 123\n");
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(5)));
            assertFalse(live.pollOnce());
            // Last good version is still served!
            assertEquals(1L, live.evaluate(new Program.Input(Program.Method.GET, "/api/greetings", null, null)).response().body().get("version"));
            assertTrue(logOut.toString(StandardCharsets.UTF_8).contains("reload_failed"), logOut.toString());

            // Fix the file and bump mtime further.
            Files.writeString(file, """
                    resource Greeting
                        endpoint GET "/"
                            allow public
                            return {"version": 2} with 200
                    """);
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(10)));
            assertTrue(live.pollOnce());
            assertEquals(2L, live.evaluate(new Program.Input(Program.Method.GET, "/api/greetings", null, null)).response().body().get("version"));
            assertTrue(logOut.toString(StandardCharsets.UTF_8).contains("reloaded"), logOut.toString());
        }
    }
}
