package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Integration tests for Java library imports, classpath loading, timeout enforcement, and runtime failure containment. */
class JavaLibraryIT {
    @TempDir Path temp;

    /**
     * Compiles a Java source file with {@code --release 21} and packages the compiled classes into a JAR inside {@link #temp}.
     *
     * @param source Java source file to compile
     * @return path to the built JAR archive
     * @throws Exception if {@code javac} or {@code jar} fails
     */
    private Path compile(Path source) throws Exception {
        Path classes = Files.createDirectories(temp.resolve("library classes"));
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        var compiler = new ProcessBuilder(bin.resolve("javac").toString(), "--release", "21", "-d",
                classes.toString(), source.toString()).inheritIO().start();
        assertTrue(compiler.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, compiler.exitValue());
        Path jar = temp.resolve("library example.jar");
        var pack = new ProcessBuilder(bin.resolve("jar").toString(), "--create", "--file", jar.toString(),
                "-C", classes.toString(), ".").inheritIO().start();
        assertTrue(pack.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, pack.exitValue());
        return jar;
    }

    /**
     * Runs the {@code ../jingle} wrapper script with {@code JINGLE_JAVA_CLASSPATH} set to {@code jar} and asserts its exit code.
     *
     * @param jar JAR path to expose on {@code JINGLE_JAVA_CLASSPATH}
     * @param status expected process exit code
     * @param arguments CLI arguments to forward
     * @return trimmed combined stdout/stderr output
     * @throws Exception if running the wrapper fails
     */
    private String run(Path jar, int status, String... arguments) throws Exception {
        var command = new ProcessBuilder("../jingle");
        command.command().addAll(List.of(arguments));
        command.environment().put("FIXTURE_COMMAND", arguments[0]);
        command.environment().put("JAVA_HOME", System.getProperty("java.home"));
        command.environment().put("JINGLE_JAVA_CLASSPATH", jar.toString());
        Path output = temp.resolve("output");
        var process = command.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            String text = Files.readString(output).strip();
            assertEquals(status, process.exitValue(), text);
            return text;
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies missing JAR diagnostics, successful execution, timeout handling, and mandatory {@code on Timeout} / signature checks ({@code JGL114}, {@code JGL115}).
     *
     * @throws Exception if compiling the example or running the CLI fails
     */
    @Test
    void loadsAnImportedLibraryAndRequiresTimeoutHandling() throws Exception {
        Path example = CliIT.EXAMPLES.resolve("java-library");
        Path jar = compile(example.resolve("Names.java"));
        String source = example.toString();
        String absent = run(temp.resolve("absent.jar"), 1, "check", source);
        assertTrue(absent.contains("JGL114") && absent.contains("JINGLE_JAVA_CLASSPATH"), absent);
        assertEquals("OK " + source, run(jar, 0, "check", source));
        assertEquals("{\"status\":200,\"body\":{\"names\":[\"ADA\",\"LIN\"]}}",
                run(jar, 0, "eval", source, "/api/names/Ada"));
        assertEquals("{\"status\":400,\"body\":{\"error\":\"Lookup timed out\"}}",
                run(jar, 0, "eval", source, "/api/names/slow"));
        String text = Files.readString(example.resolve("resources/names/name.jgl"));
        Path missing = temp.resolve("missing.jgl");
        Files.writeString(missing, text.substring(0, text.indexOf("on Timeout")));
        String diagnostic = run(jar, 1, "check", missing.toString());
        assertTrue(diagnostic.contains("JGL115") && diagnostic.contains("Timeout"), diagnostic);
        Files.writeString(missing, text.replace("List of Text", "List of Boolean"));
        assertTrue(run(jar, 1, "check", missing.toString()).contains("JGL114"));
    }

    /**
     * Verifies {@code check} does not trigger static initializers and runtime sanitizes exceptions, nulls, invalid surrogates, lazy lists, and invalid signatures.
     *
     * @throws Exception if compiling the fixture or running the CLI fails
     */
    @Test
    void checksWithoutInitializationAndContainsInvalidReturnsAndExceptions() throws Exception {
        Path fixture = temp.resolve("Fixture.java");
        Files.writeString(fixture, """
                package example;
                import java.util.List;
                public class Fixture {
                    static {
                        if ("check".equals(System.getenv("FIXTURE_COMMAND")))
                            throw new AssertionError("must not initialize on check");
                    }
                    private static long calls;
                    public static String convert(String name) {
                        if (name.equals("null")) return null;
                        if (name.equals("bad")) throw new IllegalStateException("sentinel-" + name);
                        if (name.equals("invalid")) return String.valueOf((char) 0xd800);
                        return name + ++calls;
                    }
                    public static String convert(long number) { return "wrong overload"; }
                    public static List<String> malformed(String name) {
                        if (name.equals("lazy")) return new java.util.AbstractList<String>() {
                            public int size() { return 1; }
                            public String get(int index) { throw new AssertionError("sentinel-lazy"); }
                        };
                        return java.util.Collections.singletonList(null);
                    }
                    public static String hidden(String name) throws java.io.IOException { return name; }
                    public String instance(String name) { return name; }
                }
                """);
        Path jar = compile(fixture);
        Path project = temp.resolve("demo");
        Path file = Files.createDirectories(project.resolve("resources/names")).resolve("name.jgl");
        String source = """
                resource Name
                    import java "example.Fixture.convert" as convert
                        accepts name as Text
                        returns Text

                    endpoint GET "/{name}"
                        allow public
                        accepts name as Text from path
                        return {"value": convert(name)} with 200
                """;
        Files.writeString(file, source);
        assertEquals("OK " + file, run(jar, 0, "check", file.toString()));
        assertEquals("{\"status\":200,\"body\":{\"value\":\"Ada1\"}}",
                run(jar, 0, "eval", project.toString(), "/api/names/Ada"));
        String sanitized = "{\"status\":500,\"body\":{\"code\":\"java_failure\"}}";
        for (String target : List.of("/api/names/bad", "/api/names/null", "/api/names/invalid")) {
            assertEquals(sanitized, run(jar, 0, "eval", project.toString(), target));
        }
        Files.writeString(file, source.replace("Fixture.convert", "Fixture.malformed").replace("returns Text", "returns List of Text"));
        assertEquals(sanitized, run(jar, 0, "eval", project.toString(), "/api/names/Ada"));
        assertEquals(sanitized, run(jar, 0, "eval", project.toString(), "/api/names/lazy"));
        Files.writeString(file, source.replace("returns Text", "returns Number"));
        assertTrue(run(jar, 1, "check", file.toString()).contains("JGL114"));
        for (String method : List.of("hidden", "instance", "missing")) {
            Files.writeString(file, source.replace("Fixture.convert", "Fixture." + method));
            assertTrue(run(jar, 1, "check", file.toString()).contains("JGL114"));
        }
    }
}
