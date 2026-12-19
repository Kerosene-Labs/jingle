package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class JavaLibraryIT {
    @TempDir Path temp;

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

    private String run(Path jar, String grants, int status, String... arguments) throws Exception {
        var command = new ProcessBuilder("../jingle");
        command.command().addAll(List.of(arguments));
        command.environment().put("FIXTURE_COMMAND", arguments[0]);
        command.environment().put("JAVA_HOME", System.getProperty("java.home"));
        command.environment().put("JINGLE_JAVA_CLASSPATH", jar.toString());
        command.environment().put("JINGLE_JAVA_ALLOW", grants);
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

    @Test
    void loadsOnlyGrantedMethodsAndRequiresTimeoutHandling() throws Exception {
        Path example = CliIT.EXAMPLES.resolve("java-library");
        Path jar = compile(example.resolve("Names.java"));
        String source = example.toString();
        String grants = "example.Names.uppercase(List of Text):List of Text;"
                + "example.Names.lookup(Text):Text!java.util.concurrent.TimeoutException";
        assertTrue(run(jar, "", 1, "check", source).contains("JGL114"));
        assertEquals("OK " + source, run(jar, grants, 0, "check", source));
        assertEquals("{\"status\":200,\"body\":{\"names\":[\"ADA\",\"LIN\"]}}",
                run(jar, grants, 0, "eval", source, "/api/names/Ada"));
        assertEquals("{\"status\":400,\"body\":{\"error\":\"Lookup timed out\"}}",
                run(jar, grants, 0, "eval", source, "/api/names/slow"));
        String text = Files.readString(example.resolve("resources/names/name.jgl"));
        Path missing = temp.resolve("missing.jgl");
        Files.writeString(missing, text.substring(0, text.indexOf("on Timeout")) + "end\nend\nend\n");
        String diagnostic = run(jar, grants, 1, "check", missing.toString());
        assertTrue(diagnostic.contains("JGL115") && diagnostic.contains("Timeout"), diagnostic);
        Files.writeString(missing, text.replace("List of Text", "List of Boolean"));
        assertTrue(run(jar, grants.replace("List of Text", "List of Boolean"), 1, "check", missing.toString())
                .contains("JGL114"));
    }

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
                end
                endpoint GET "/{name}"
                    allow public
                    accepts name as Text from path
                    return {"value": convert(name)} with 200
                end
                end
                """;
        Files.writeString(file, source);
        String grant = "example.Fixture.convert(Text):Text";
        assertEquals("OK " + file, run(jar, grant, 0, "check", file.toString()));
        assertEquals("{\"status\":200,\"body\":{\"value\":\"Ada1\"}}",
                run(jar, grant, 0, "eval", project.toString(), "/api/names/Ada"));
        String sanitized = "{\"status\":500,\"body\":{\"code\":\"java_failure\"}}";
        for (String target : List.of("/api/names/bad", "/api/names/null", "/api/names/invalid")) {
            assertEquals(sanitized, run(jar, grant, 0, "eval", project.toString(), target));
        }
        Files.writeString(file, source.replace("Fixture.convert", "Fixture.malformed").replace("returns Text", "returns List of Text"));
        assertEquals(sanitized, run(jar, "example.Fixture.malformed(Text):List of Text", 0, "eval", project.toString(), "/api/names/Ada"));
        assertEquals(sanitized, run(jar, "example.Fixture.malformed(Text):List of Text", 0, "eval", project.toString(), "/api/names/lazy"));
        Files.writeString(file, source.replace("returns Text", "returns Integer"));
        assertTrue(run(jar, "example.Fixture.convert(Text):Integer", 1, "check", file.toString()).contains("JGL114"));
        for (String method : List.of("hidden", "instance", "missing")) {
            Files.writeString(file, source.replace("Fixture.convert", "Fixture." + method));
            assertTrue(run(jar, grant.replace("convert", method), 1, "check", file.toString()).contains("JGL114"));
        }
    }
}
