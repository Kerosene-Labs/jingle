package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CliIT {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Path EXAMPLES = Path.of("../docs/examples");
    @TempDir Path directory;

    static ProcessBuilder command(String... args) {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", Path.of("target/jingle.jar").toAbsolutePath().toString()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command);
    }

    private String invoke(int status, String... args) throws IOException, InterruptedException {
        return invoke(status, command(args));
    }

    private String invoke(int status, ProcessBuilder command) throws IOException, InterruptedException {
        Path stdout = directory.resolve("out");
        Path stderr = directory.resolve("err");
        var process = command.redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            String out = Files.readString(stdout);
            String err = Files.readString(stderr);
            assertEquals(status, process.exitValue(), () -> String.join(" ", command.command()) + "\n" + err);
            assertTrue(out.isEmpty() || err.isEmpty(), "CLI output must use one stream");
            if (status == 0) {
                assertEquals("", err);
            }
            return (out.isEmpty() ? err : out).strip();
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void interpretsEditsWithOnlyJavaBaseAndLeavesTheSourceDirectoryUntouched() throws Exception {
        Path project = Files.createDirectory(directory.resolve("standalone app"));
        Path file = project.resolve("app.jgl");
        String source = Files.readString(EXAMPLES.resolve("health.jgl"));
        Files.writeString(file, source);
        var eval = command("eval", "app.jgl", "/health").directory(project.toFile());
        eval.command().add(1, "--limit-modules=java.base");
        eval.environment().put("PATH", "");
        assertEquals("{\"status\":200,\"body\":{\"ready\":true}}", invoke(0, eval));
        Files.writeString(file, source.replace("true", "false"));
        assertEquals("{\"status\":200,\"body\":{\"ready\":false}}", invoke(0, eval));
        try (var files = Files.list(project)) {
            assertEquals(List.of(file), files.toList());
        }
    }

    @Test
    void createsChecksAndRunsTheDocumentedExample() throws Exception {
        Path source = directory.resolve("my example.jgl");
        assertEquals("Created " + source, invoke(0, "new", source.toString()));
        assertEquals(Files.readString(EXAMPLES.resolve("greeting.jgl")), Files.readString(source));
        assertEquals("OK " + source, invoke(0, "check", source.toString()));
        var result = JSON.readTree(invoke(0, "eval", source.toString(), "/hello/Ada?visits=2"));
        assertEquals(200, result.path("status").asInt());
        assertEquals("Hello, Ada", result.path("body").path("message").asText());
        assertEquals(2, result.path("body").path("visits").asInt());
        assertTrue(JSON.readTree(invoke(0, "check", "--json", source.toString())).path("ok").asBoolean());
        Files.writeString(source, "keep this");
        assertTrue(invoke(2, "new", source.toString()).contains("already exists"));
        assertEquals("keep this", Files.readString(source));
    }

    @Test
    void distinguishesSourceFailuresFromInvocationFailures() throws Exception {
        String bad = "../fixtures/invalid/unknown-name.jgl";
        var diagnostic = JSON.readTree(invoke(1, "check", "--json", bad)).path("error");
        assertEquals("JGL108", diagnostic.path("code").asText());
        assertEquals(4, diagnostic.path("line").asInt());
        assertEquals(22, diagnostic.path("column").asInt());
        assertTrue(invoke(1, "run", bad).contains(":4:22 [JGL108]"));
        assertTrue(invoke(2, "check", directory.resolve("absent.jgl").toString()).contains("absent.jgl"));
        assertTrue(invoke(2, "run", bad, "--port", "65536").contains("Port"));
        assertTrue(invoke(2, "compile", bad).contains("jingle run"));
        assertEquals("jingle 0.1.0", invoke(0, "--version"));
    }

    @Test
    void helpAndInputBindingFollowTheRegisteredCommands() throws Exception {
        String help = invoke(0, "--help");
        assertEquals("Jingle — Write less. Get some REST.", help.lines().findFirst().orElseThrow());
        assertEquals(help, invoke(0));
        assertTrue(help.contains("jingle run FILE [--port N]"));
        assertTrue(help.contains("jingle check FILE [--json]"));
        assertTrue(help.contains("jingle lsp"));
        Path file = directory.resolve("--starter.jgl");
        invoke(0, "new", file.toString());
        var check = JSON.readTree(invoke(0, "check", file.toString(), "--json"));
        assertTrue(check.path("ok").asBoolean());
        assertEquals(file.toString(), check.path("file").asText());
        assertEquals("OK --starter.jgl", invoke(0, command("check", "--", "--starter.jgl")
                .directory(directory.toFile())));
        var reply = JSON.readTree(invoke(0, "eval", file.toString(), "/hello/A--B?visits=2"));
        assertEquals("Hello, A--B", reply.path("body").path("message").asText());
    }

    @Test
    void invalidArgumentsHaveNoSideEffectsOrProtocolOutput() throws Exception {
        Path file = directory.resolve("must-not-exist.jgl");
        for (String[] args : List.of(new String[]{"new", file.toString(), "extra"},
                new String[]{"check", "--json", "--json", "missing.jgl"},
                new String[]{"eval", "missing.jgl"},
                new String[]{"run", "missing.jgl", "--port"},
                new String[]{"run", "--port", "0", "missing.jgl", "--port", "0"},
                new String[]{"lsp", "--json"}, new String[]{"--version", "extra"})) {
            String message = invoke(2, args);
            assertTrue(message.contains("jingle --help"), message);
            assertEquals("", Files.readString(directory.resolve("out")));
        }
        assertFalse(Files.exists(file));
    }

    @Test
    void createsAStandaloneProjectAndNeverOverwritesAnExistingDirectory() throws Exception {
        Path project = directory.resolve("sample app");
        assertEquals("Created " + project, invoke(0, "new", "--project", project.toString()));
        assertEquals("OK .", invoke(0, command("check", ".").directory(project.toFile())));
        var helper = project.resolve("src/shared.jgl");
        assertEquals(Files.readString(EXAMPLES.resolve("directory/src/shared.jgl")), Files.readString(helper));
        Files.writeString(helper, Files.readString(helper).replace("Hello,", "Welcome,"));
        assertTrue(invoke(2, "new", "--project", project.toString()).contains("already exists"));
        String reply = invoke(0, command("eval", ".", "/hello/Ada?visits=1").directory(project.toFile()));
        assertEquals("Welcome, Ada", JSON.readTree(reply).path("body").path("message").asText());
    }

    @Test
    void loadsTheProjectOrExplicitSourceTreeAndKeepsSingleFilesIndependent() throws Exception {
        Path project = EXAMPLES.resolve("directory");
        for (Path root : List.of(project, project.resolve("src"))) {
            assertEquals("OK " + root, invoke(0, "check", root.toString()));
            var reply = JSON.readTree(invoke(0, "eval", root.toString(), "/hello/Ada?visits=2"));
            assertEquals("Hello, Ada", reply.path("body").path("message").asText());
            assertEquals(200, reply.path("status").asInt());
        }
        String route = project.resolve("src/routes/greeting.jgl").toString();
        assertTrue(invoke(1, "check", route).contains("JGL108"));
    }

    @Test
    void reportsTheActualSourceAndNeverCombinesUnfinishedFiles() throws Exception {
        Path project = Files.createDirectory(directory.resolve("my service"));
        Path src = Files.createDirectories(project.resolve("src/nested"));
        Files.writeString(project.resolve("ignored.jgl"), "broken");
        Files.writeString(src.resolve("ignored.txt"), "broken");
        assertTrue(invoke(2, "check", project.toString()).contains("No .jgl files"));
        Path first = src.resolve("a.jgl");
        Path second = src.resolve("b.jgl");
        Files.writeString(first, "endpoint GET \"/\"\nallow public\nreturn {} with 200");
        Files.writeString(second, "end");
        var result = JSON.readTree(invoke(1, "check", "--json", project.toString()));
        assertEquals(first.toString().replace('\\', '/'), result.path("file").asText());
        assertEquals(3, result.path("error").path("line").asInt());
        assertTrue(invoke(1, "run", project.toString()).contains("a.jgl:3:"));
        Files.writeString(first, Files.readString(EXAMPLES.resolve("health.jgl")));
        Files.write(second, new byte[]{(byte) 0xff});
        assertTrue(invoke(2, "check", project.toString()).contains("b.jgl must be UTF-8"));
        Files.writeString(second, "# nothing yet");
        assertEquals("OK " + project, invoke(0, "check", project.toString()));
    }

    @Test
    void reportsInvalidUtf8WithTheSourcePath() throws Exception {
        Path file = directory.resolve("invalid encoding.jgl");
        Files.write(file, new byte[]{(byte) 0xc3, 0x28});
        assertEquals("jingle: " + file + " must be UTF-8.", invoke(2, "check", file.toString()));
    }

    @Test
    void reportsAnOccupiedPortWithoutAnnouncingReadiness() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            String port = Integer.toString(listener.getLocalPort());
            String message = invoke(2, "run", EXAMPLES.resolve("health.jgl").toString(), "--port", port);
            assertEquals("jingle: Cannot bind 127.0.0.1:" + port + ". Try --port 0.", message);
        }
    }
}
