package com.kerosenelabs.jingle.dependencies;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Tests dependency resolution, lockfile verification, manifest editing, and rollback behavior in {@link Dependencies}. */
class DependenciesTest {
    @TempDir Path temp;
    private Path project;
    private Path home;
    private Dependencies dependencies;

    /**
     * Creates an isolated project directory and Jingle home directory before each test.
     *
     * @throws IOException if directory creation fails
     */
    @BeforeEach
    void prepare() throws IOException {
        project = temp.resolve("test project");
        Files.createDirectories(project.resolve("resources"));
        home = temp.resolve("home");
        dependencies = new Dependencies(project, home);
    }

    /**
     * Verifies malformed coordinates, duplicate manifest entries, and traversal lockfile entries are rejected before writing any files.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void validatesBeforeWriting() throws IOException {
        assertEquals(0, dependencies.install());
        for (String invalid : List.of("x", "x:y", "x:y:1-SNAPSHOT", "x:y:RELEASE", "x:y:[1,2)",
                "x:y:1/../../other", "x:y:jar:1", "x:y:1\n")) {
            assertThrows(IOException.class, () -> dependencies.install(invalid), invalid);
        }
        assertFalse(Files.exists(project.resolve("jingle.toml")));
        assertFalse(Files.exists(home));
        assertThrows(IOException.class, () -> new Manifest("[dependencies]\n\"x:y\"=\"1\"\n\"x:y\"=\"2\""));
        assertThrows(IOException.class, () -> DependencyLock.parse("jingle-v1 " + "0".repeat(64)
                + "\n../../bad:a:jar:1 " + "1".repeat(64)));
    }

    /**
     * Verifies only runtime dependencies are resolved, lockfile installs succeed without POMs, parent classloading stays isolated, and tampered checksums fail.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void resolvesRuntimeOnlyAndRestoresWithoutPoms() throws IOException {
        seed("child", "", false);
        seed("parent", dependency("child", "runtime") + dependency("ignored", "test")
                + dependency("provided", "provided"), false);
        assertEquals(2, dependencies.install("example:parent:1"));
        Path lock = project.resolve("jingle.lock");
        String original = Files.readString(lock);
        assertEquals(List.of("example:parent:jar:1", "example:child:jar:1"),
                List.copyOf(DependencyLock.parse(original).jars().keySet()));
        Files.delete(home.resolve("repository/example/parent/1/parent-1.pom"));
        assertEquals(2, dependencies.install());
        assertEquals(original, Files.readString(lock));
        assertSame(ClassLoader.getPlatformClassLoader(), dependencies.classLoader().getParent());
        Path other = temp.resolve("other");
        Files.createDirectories(other.resolve("resources"));
        Files.copy(project.resolve("jingle.toml"), other.resolve("jingle.toml"));
        Files.copy(lock, other.resolve("jingle.lock"));
        assertThrows(IOException.class, () -> new Dependencies(other, home).classLoader());
        Files.writeString(lock, original.replaceFirst("1 [a-f0-9]{64}\\nexample:child", "1 " + "0".repeat(64) + "\nexample:child"));
        assertThrows(IOException.class, dependencies::classLoader);
        assertTrue(assertThrows(IOException.class, dependencies::install).getMessage().contains("SHA-256"));
        Files.writeString(lock, original);
        assertEquals(0, dependencies.remove("example:parent"));
    }

    /**
     * Verifies JARs declaring a manifest {@code Class-Path} are rejected without corrupting an existing working installation.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void rejectsHiddenClasspathWithoutChangingWorkingInstallation() throws IOException {
        seed("valid", "", false);
        seed("invalid", "", true);
        dependencies.install("example:valid:1");
        String before = Files.readString(project.resolve("jingle.toml"));
        assertThrows(IOException.class, () -> dependencies.install("example:invalid:1"));
        assertEquals(before, Files.readString(project.resolve("jingle.toml")));
        assertNotNull(dependencies.classLoader());
        Files.writeString(project.resolve("jingle.toml"), before.replace("\"1\"", "\"2\""));
        assertThrows(IOException.class, dependencies::classLoader);
    }

    /**
     * Verifies dependency updates preserve manifest formatting/comments and re-running install repairs a corrupted cached JAR.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void updatesInPlaceAndRepairsACorruptInstalledCopy() throws IOException {
        seed("valid", "", false);
        Path manifest = project.resolve("jingle.toml");
        Files.writeString(manifest, "[dependencies]\n  \"example:valid\" = \"0\" # keep\n");
        dependencies.install("example:valid:1");
        assertEquals("[dependencies]\n  \"example:valid\" = \"1\" # keep\n", Files.readString(manifest));
        var lock = DependencyLock.parse(Files.readString(project.resolve("jingle.lock")));
        Path copy = home.resolve("lib/" + lock.jars().get("example:valid:jar:1") + ".jar");
        Files.writeString(copy, "corrupt");
        assertThrows(IOException.class, dependencies::classLoader);
        dependencies.install();
        assertNotNull(dependencies.classLoader());
    }

    /**
     * Verifies manifest and lockfile changes are rolled back if recording the install under the Jingle home directory fails.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void rollsBackMetadataWhenTheHostCannotRecordTheInstall() throws IOException {
        seed("valid", "", false);
        Files.createFile(home.resolve("projects"));
        assertThrows(IOException.class, () -> dependencies.install("example:valid:1"));
        assertFalse(Files.exists(project.resolve("jingle.toml")));
        assertFalse(Files.exists(project.resolve("jingle.lock")));
    }

    /**
     * Formats a Maven POM {@code <dependency>} XML fragment for {@code example:<name>:1} in the given scope.
     *
     * @param name artifact identifier
     * @param scope Maven dependency scope
     * @return XML element string
     */
    private String dependency(String name, String scope) {
        return "<dependency><groupId>example</groupId><artifactId>" + name
                + "</artifactId><version>1</version><scope>" + scope + "</scope></dependency>";
    }

    /**
     * Verifies optional project {@code name} parsing, validation errors, and preservation when adding dependencies to {@code jingle.toml}.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void readsTheNameWithoutRequiringDependenciesAndKeepsItWhenAddingOne() throws IOException {
        Path manifest = project.resolve("jingle.toml");
        assertTrue(dependencies.projectName().isEmpty());
        Files.writeString(manifest, "# Shown to people\nname = \"Corner store & café\" # yes\n");
        assertEquals("Corner store & café", dependencies.projectName().orElseThrow());
        assertNotNull(dependencies.classLoader());
        assertEquals(0, dependencies.install());
        assertFalse(Files.exists(project.resolve("jingle.lock")));
        for (String invalid : new String[]{"name = \"\"", "name = Store", "name = \"a\"\nname = \"b\"", "title = \"a\"",
                "[dependencies]\nname = \"late\"", "name = \"a\\nb\""}) {
            Files.writeString(manifest, invalid + "\n");
            assertThrows(IOException.class, dependencies::projectName, invalid);
        }
        var edited = new Manifest("name = \"Store\"\n");
        edited.add("org.example:library:1");
        var reread = new Manifest(edited.render());
        assertEquals("Store", reread.name());
        assertEquals(java.util.List.of("org.example:library:1"), reread.coordinates());
    }

    /**
     * Verifies optional {@code [database]} section parsing, validation errors, and preservation when adding dependencies.
     *
     * @throws IOException if an unexpected I/O error occurs
     */
    @Test
    void parsesOptionalDatabaseSectionAndPreservesItWhenAddingDependency() throws IOException {
        Path manifest = project.resolve("jingle.toml");
        assertTrue(dependencies.database().isEmpty());
        Files.writeString(manifest, """
                name = "Store"

                [database]
                url = "jdbc:postgresql://localhost:5432/store"
                username = "app"
                password = "secret"
                """);
        var db = dependencies.database().orElseThrow();
        assertEquals("jdbc:postgresql://localhost:5432/store", db.url());
        assertEquals("app", db.username());
        assertEquals("secret", db.password());
        assertEquals("Store", dependencies.projectName().orElseThrow());

        var edited = new Manifest(Files.readString(manifest));
        edited.add("org.postgresql:postgresql:42.7.5");
        var reread = new Manifest(edited.render());
        assertEquals("jdbc:postgresql://localhost:5432/store", reread.database().url());
        assertEquals(java.util.List.of("org.postgresql:postgresql:42.7.5"), reread.coordinates());

        for (String invalid : new String[]{
                "[database]\nusername = \"app\"\n",
                "[database]\nurl = \"postgres://localhost/db\"\n",
                "[database]\nurl = \"jdbc:sqlite:a\"\nhost = \"localhost\"\n",
                "[database]\nurl = \"jdbc:sqlite:a\"\nurl = \"jdbc:sqlite:b\"\n",
                "[database]\nurl = \"jdbc:sqlite:a\"\n[database]\nurl = \"jdbc:sqlite:b\"\n"}) {
            Files.writeString(manifest, invalid);
            assertThrows(IOException.class, dependencies::database, invalid);
        }
    }

    /**
     * Seeds a synthetic Maven artifact POM and JAR into the test local repository under {@link #home}.
     *
     * @param name artifact identifier
     * @param children raw XML dependency elements to embed in the POM
     * @param hiddenClasspath whether to add a manifest {@code Class-Path} header
     * @throws IOException if writing the POM or JAR fails
     */
    private void seed(String name, String children, boolean hiddenClasspath) throws IOException {
        Path directory = Files.createDirectories(home.resolve("repository/example/" + name + "/1"));
        Files.writeString(directory.resolve(name + "-1.pom"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>example</groupId>
                <artifactId>%s</artifactId><version>1</version><dependencies>%s</dependencies></project>
                """.formatted(name, children));
        var metadata = new java.util.jar.Manifest();
        metadata.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (hiddenClasspath) metadata.getMainAttributes().put(Attributes.Name.CLASS_PATH, "other.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(directory.resolve(name + "-1.jar")), metadata)) {
            out.setComment(name);
        }
    }
}
