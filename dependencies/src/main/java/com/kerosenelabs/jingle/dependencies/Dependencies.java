package com.kerosenelabs.jingle.dependencies;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

import static com.kerosenelabs.jingle.dependencies.DependencyLock.digest;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Installs one resource project's Java dependencies. Only explicit installation can approve a lock. */
public final class Dependencies {
    private static final ConcurrentHashMap<List<String>, URLClassLoader> CLASS_LOADERS = new ConcurrentHashMap<>();
    private final Path manifest;
    private final Path lock;
    private final Path home;
    private final Path receipt;

    /**
     * Opens dependency management for {@code project} using the default {@code ~/.jingle} cache.
     *
     * @param project path to the Jingle project root containing {@code resources/}
     * @throws IOException if {@code project} is not a valid Jingle project directory
     */
    public Dependencies(Path project) throws IOException {
        this(project, Path.of(System.getProperty("user.home"), ".jingle"));
    }

    /**
     * Opens dependency management for {@code project} using an explicit Jingle home cache directory.
     *
     * @param project path to the Jingle project root containing {@code resources/}
     * @param home    local cache and receipt directory
     * @throws IOException if {@code project} is not a valid Jingle project directory
     */
    Dependencies(Path project, Path home) throws IOException {
        Path root = project.toRealPath();
        if (!Files.isDirectory(root.resolve("resources"), NOFOLLOW_LINKS)) {
            throw new IOException("Run this command in a Jingle project containing resources/.");
        }
        this.home = home;
        manifest = root.resolve("jingle.toml");
        lock = root.resolve("jingle.lock");
        receipt = home.resolve("projects").resolve(digest(root.toString()));
    }

    /**
     * Resolves and caches dependencies from {@code jingle.toml} and {@code jingle.lock},
     * writing or refreshing the project lockfile and local approval receipt.
     *
     * @return number of resolved JAR artifacts
     * @throws IOException if manifest or lock validation fails or artifacts cannot be resolved
     */
    public int install() throws IOException {
        return apply(null);
    }

    /**
     * Adds or updates a direct Maven dependency in {@code jingle.toml}, resolves transitive
     * runtime JARs, and updates {@code jingle.lock}.
     *
     * @param coordinate Maven coordinate in {@code group:artifact:version} form
     * @return number of resolved JAR artifacts
     * @throws IOException if the coordinate is invalid, resolution fails, or metadata cannot be written
     */
    public int install(String coordinate) throws IOException {
        return apply(dependencies -> dependencies.add(coordinate));
    }

    /**
     * Removes a direct dependency from {@code jingle.toml} and re-resolves remaining artifacts.
     *
     * @param key dependency key in {@code group:artifact} form
     * @return number of resolved JAR artifacts remaining
     * @throws IOException if the dependency is absent or re-resolution fails
     */
    public int remove(String key) throws IOException {
        return apply(dependencies -> dependencies.remove(key));
    }

    @FunctionalInterface
    private interface Edit {
        void apply(Manifest dependencies) throws IOException;
    }

    private int apply(Edit change) throws IOException {
        String original = read(manifest);
        String previous = read(lock);
        if (original == null && previous != null) throw new IOException("Restore jingle.toml before installing.");
        var dependencies = new Manifest(original == null ? "[dependencies]\n" : original);
        if (change != null) change.apply(dependencies);
        else if (original == null) return 0;

        var direct = dependencies.coordinates();
        if (change == null && previous == null && direct.isEmpty()) return 0;
        String inputs = DependencyLock.inputs(direct);
        var pinned = previous == null ? null : DependencyLock.parse(previous);
        boolean restore = pinned != null && pinned.inputs().equals(inputs);
        List<String> requested = restore ? List.copyOf(pinned.jars().keySet()) : direct;
        var jars = new LinkedHashMap<String, String>();
        for (var artifact : MavenResolver.resolve(home.resolve("repository"), requested, restore)) {
            String coordinate = artifact.toString();
            Manifest.validateLocked(coordinate);
            Path source = artifact.getPath();
            String hash = digest(source);
            if (pinned != null && (restore || pinned.jars().containsKey(coordinate))
                    && !hash.equals(pinned.jars().get(coordinate))) {
                throw new IOException("SHA-256 mismatch for " + coordinate + ". Check the cache and jingle.lock.");
            }
            store(source, hash);
            jars.put(coordinate, hash);
        }
        if (jars.isEmpty() != direct.isEmpty()) throw new IOException("Inconsistent jingle.lock.");
        String resolved = new DependencyLock(inputs, jars).render();
        publish(original, change == null ? original : dependencies.render(), previous, resolved);
        return jars.size();
    }

    // Stage all downloads before touching the project. Roll back metadata on a failed write.
    private void publish(String original, String updated, String previous, String resolved) throws IOException {
        if (!java.util.Objects.equals(original, read(manifest)) || !java.util.Objects.equals(previous, read(lock))) {
            throw new IOException("Dependencies changed during installation. Run jingle install again.");
        }
        boolean edit = !updated.equals(original);
        boolean relock = !resolved.equals(previous);
        if (edit) write(manifest, updated);
        try {
            if (relock) write(lock, resolved);
            try {
                write(receipt, digest(resolved));
            } catch (IOException failure) {
                if (relock) write(lock, previous);
                throw failure;
            }
        } catch (IOException failure) {
            if (edit) write(manifest, original);
            throw failure;
        }
    }

    /** Database connection settings declared under {@code [database]} in {@code jingle.toml}. */
    public record Database(String url, String username, String password) {}

    /** The name declared in jingle.toml, if any. */
    public Optional<String> projectName() throws IOException {
        String text = read(manifest);
        return text == null ? Optional.empty() : Optional.ofNullable(new Manifest(text).name());
    }

    /** The {@code [database]} settings declared in {@code jingle.toml}, if any. */
    public Optional<Database> database() throws IOException {
        String text = read(manifest);
        return text == null ? Optional.empty() : Optional.ofNullable(new Manifest(text).database());
    }

    /** Offline. Do not let an untrusted checkout supply executable bytes or select another project's lock. */
    public ClassLoader classLoader() throws IOException {
        String text = read(manifest);
        String saved = read(lock);
        if (text == null && saved == null) return Dependencies.class.getClassLoader();
        if (text == null) throw missing();
        var dependencies = new Manifest(text);
        if (saved == null && dependencies.coordinates().isEmpty()) return Dependencies.class.getClassLoader();
        if (saved == null) throw missing();
        var pinned = DependencyLock.parse(saved);
        if (!pinned.inputs().equals(DependencyLock.inputs(dependencies.coordinates()))
                || !digest(pinned.render()).equals(read(receipt))) throw missing();
        if (pinned.jars().isEmpty()) return Dependencies.class.getClassLoader();

        var urls = new ArrayList<URL>();
        var cacheKey = new ArrayList<String>();
        String host = System.getenv("JINGLE_JAVA_CLASSPATH");
        if (host != null) {
            for (String entry : host.split(java.io.File.pathSeparator)) {
                if (!entry.isEmpty()) {
                    Path hostPath = Path.of(entry).toAbsolutePath().normalize();
                    long mtime = Files.exists(hostPath) ? Files.getLastModifiedTime(hostPath).toMillis() : 0L;
                    cacheKey.add("host:" + hostPath + ":" + mtime);
                    urls.add(hostPath.toUri().toURL());
                }
            }
        }
        for (String hash : pinned.jars().values()) {
            Path jar = library(hash);
            if (!Files.isRegularFile(jar, NOFOLLOW_LINKS) || !hash.equals(digest(jar))) throw missing();
            cacheKey.add("jar:" + hash);
            urls.add(jar.toUri().toURL());
        }
        URL[] resolvedUrls = urls.toArray(URL[]::new);
        return CLASS_LOADERS.computeIfAbsent(List.copyOf(cacheKey),
                ignored -> new URLClassLoader(resolvedUrls, ClassLoader.getPlatformClassLoader()));
    }

    private IOException missing() {
        return new IOException("Missing, modified or stale dependencies. Review jingle.toml and jingle.lock, then run jingle install.");
    }

    private Path library(String hash) {
        return home.resolve("lib").resolve(hash + ".jar");
    }

    private void store(Path source, String hash) throws IOException {
        Path target = library(hash);
        if (Files.isRegularFile(target, NOFOLLOW_LINKS) && hash.equals(digest(target))) return;
        Files.createDirectories(target.getParent());
        Path staged = Files.createTempFile(target.getParent(), "library", ".tmp");
        try {
            Files.copy(source, staged, REPLACE_EXISTING);
            if (!hash.equals(digest(staged))) throw new IOException("Artifact changed during installation.");
            try (var jar = new JarFile(staged.toFile())) {
                var metadata = jar.getManifest();
                if ((metadata != null && metadata.getMainAttributes().containsKey(Attributes.Name.CLASS_PATH))
                        || jar.getEntry("META-INF/INDEX.LIST") != null) {
                    throw new IOException("Unsupported embedded JAR classpath or index in " + source.getFileName());
                }
            }
            Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static String read(Path file) throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("Expected a regular file: " + file);
        return Files.readString(file);
    }

    private static void write(Path file, String content) throws IOException {
        if (content == null) {
            Files.deleteIfExists(file);
            return;
        }
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "jingle", ".tmp");
        try {
            Files.writeString(temporary, content);
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
