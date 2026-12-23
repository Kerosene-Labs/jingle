package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link Console} ANSI color detection, banner rendering, and colorized text
 * versus plain JSON output in {@link ServerLog}.
 */
class ConsoleTest {
    /** Shared Jackson mapper used to construct {@link ServerLog} and parse JSON log lines. */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Verifies that {@link Console#enabled} honors {@code NO_COLOR}, {@code CLICOLOR_FORCE},
     * {@code TERM=dumb}, and interactive TTY state.
     */
    @Test
    void colorDetectionHonorsStandardEnvironmentVariables() {
        assertTrue(Console.enabled(null, null, "xterm-256color", true));
        assertFalse(Console.enabled(null, null, "xterm-256color", false));
        assertFalse(Console.enabled("1", "1", "xterm-256color", true));
        assertTrue(Console.enabled("", "1", "xterm-256color", false));
        assertFalse(Console.enabled(null, "0", "xterm-256color", false));
        assertFalse(Console.enabled(null, null, "dumb", true));
    }

    /**
     * Verifies that logo lines stay free of ANSI escapes when color is disabled and that
     * the startup banner emits Jingle gold/purple ANSI codes and version metadata when enabled.
     */
    @Test
    void logoAndBannerEmitAnsiOnlyWhenEnabled() {
        var plain = new Console(false);
        assertEquals(9, plain.logoLines().size());
        assertFalse(String.join("\n", plain.logoLines()).contains("\u001b["));

        var colored = new Console(true);
        var out = new ByteArrayOutputStream();
        colored.printBanner(new PrintStream(out, true, StandardCharsets.UTF_8), "0.1.0", "Write less. Get some REST.");
        String banner = out.toString(StandardCharsets.UTF_8);
        assertTrue(banner.contains("\u001b[38;5;214m"), "expected Jingle gold ANSI code");
        assertTrue(banner.contains("\u001b[48;5;54m"), "expected Jingle purple ANSI background");
        assertTrue(banner.contains("JINGLE"));
        assertTrue(banner.contains("v0.1.0"));
        assertTrue(banner.contains("Write less. Get some REST."));
    }

    /**
     * Verifies that {@link ServerLog} applies ANSI colors to {@link ServerLog.Format#TEXT}
     * output while keeping {@link ServerLog.Format#JSON} strictly escape-free and omitting
     * exception message text.
     *
     * @throws Exception if parsing the emitted JSON log line fails
     */
    @Test
    void serverLogColorsTextFormatWithoutAffectingJson() throws Exception {
        var textOut = new ByteArrayOutputStream();
        var textLog = new ServerLog(new PrintStream(textOut, true, StandardCharsets.UTF_8),
                ServerLog.Format.TEXT, JSON, new Console(true));
        textLog.started("127.0.0.1:8443");
        textLog.webRequest("req-1", "GET", "/web", 200, 1_500_000L);
        textLog.webRequest("req-2", "POST", "/web", 400, 2_000_000L);
        textLog.workerFailed("req-3", new IllegalStateException("sentinel"));

        var lines = textOut.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(4, lines.size());
        assertTrue(lines.get(0).contains("\u001b[32mserver_started\u001b[0m"), lines.get(0));
        assertTrue(lines.get(1).contains("\u001b[32m200\u001b[0m"), lines.get(1));
        assertTrue(lines.get(2).contains("\u001b[1m\u001b[33m400\u001b[0m\u001b[0m"), lines.get(2));
        assertTrue(lines.get(3).contains("\u001b[1m\u001b[31mERROR\u001b[0m\u001b[0m"), lines.get(3));
        assertFalse(textOut.toString(StandardCharsets.UTF_8).contains("sentinel"));

        var jsonOut = new ByteArrayOutputStream();
        var jsonLog = new ServerLog(new PrintStream(jsonOut, true, StandardCharsets.UTF_8),
                ServerLog.Format.JSON, JSON, new Console(true));
        jsonLog.webRequest("req-4", "GET", "/web", 200, 500_000L);
        String rawJson = jsonOut.toString(StandardCharsets.UTF_8);
        assertFalse(rawJson.contains("\u001b["), rawJson);
        assertEquals(200, JSON.readTree(rawJson).path("status").asInt());
    }
}
