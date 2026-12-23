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

/**
 * Manages Java Maven dependencies for a single Jingle resource project.
 *
 * <p>Coordinates {@code jingle.toml} (declared direct dependencies, project name, and database
 * settings), {@code jingle.lock} (ordered transitive JAR pins with SHA-256 hashes), a local
 * content-addressed library cache under {@code <home>/lib/<sha256>.jar}, and a per-project approval
 * receipt under {@code <home>/projects/<sha256(projectRoot)>}. Only explicit installation calls
 * ({@link #install()}, {@link #install(String)}, or {@link #remove(String)}) can approve a lock;
 * {@link #classLoader()} operates strictly offline and refuses missing, unapproved, or tampered
 * artifacts.</p>
 */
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

    /**
     * Functional callback representing a single mutation to the parsed {@link Manifest}.
     */
    @FunctionalInterface
    private interface Edit {
        /**
         * Applies a dependency edit to {@code dependencies}.
         *
         * @param dependencies parsed manifest to mutate in memory
         * @throws IOException if the edit is invalid (for example, malformed coordinate or absent key)
         */
        void apply(Manifest dependencies) throws IOException;
    }

    /**
     * Executes an install, add, remove, or restore transaction against {@code jingle.toml},
     * {@code jingle.lock}, the content-addressed library cache, and the local approval receipt.
     *
     * <p>When {@code change} is {@code null} and an existing lockfile matches the current direct
     * dependency fingerprint ({@link DependencyLock#inputs(List)}), resolution runs in locked restore
     * mode using the exact pinned coordinates without POM traversal. All downloaded JARs are hashed
     * and staged before any project metadata is updated.</p>
     *
     * @param change optional manifest mutation, or {@code null} for plain install/restore
     * @return number of resolved JAR artifacts
     * @throws IOException if manifest/lock consistency checks fail, a SHA-256 mismatch occurs,
     *                     resolution fails, or metadata cannot be published
     */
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

    /**
     * Atomically publishes updated {@code jingle.toml}, {@code jingle.lock}, and approval receipt
     * files after all artifacts have been staged.
     *
     * <p>Detects concurrent modifications to either metadata file before writing and rolls back
     * {@code jingle.lock} and/or {@code jingle.toml} to their previous contents if a later write
     * fails.</p>
     *
     * @param original previous {@code jingle.toml} content, or {@code null} if absent
     * @param updated  new {@code jingle.toml} content to write
     * @param previous previous {@code jingle.lock} content, or {@code null} if absent
     * @param resolved new {@code jingle.lock} content to write
     * @throws IOException if the files changed concurrently or writing fails
     */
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

    /**
     * Database connection settings declared under {@code [database]} in {@code jingle.toml}.
     *
     * @param url      JDBC connection URL beginning with {@code jdbc:}
     * @param username optional database username, or {@code null} when omitted
     * @param password optional database password, or {@code null} when omitted
     */
    public record Database(String url, String username, String password) {}

    /**
     * Returns the project display name declared in {@code jingle.toml}, if present.
     *
     * @return optional project name
     * @throws IOException if {@code jingle.toml} cannot be read or fails validation
     */
    public Optional<String> projectName() throws IOException {
        String text = read(manifest);
        return text == null ? Optional.empty() : Optional.ofNullable(new Manifest(text).name());
    }

    /**
     * Returns the {@code [database]} settings declared in {@code jingle.toml}, if present.
     *
     * @return optional database connection settings
     * @throws IOException if {@code jingle.toml} cannot be read or fails validation
     */
    public Optional<Database> database() throws IOException {
        String text = read(manifest);
        return text == null ? Optional.empty() : Optional.ofNullable(new Manifest(text).database());
    }

    /**
     * Returns an offline {@link ClassLoader} backed by the verified dependency JARs pinned in
     * {@code jingle.lock} and optionally prefixed with entries from {@code JINGLE_JAVA_CLASSPATH}.
     *
     * <p>When no dependencies are declared and no lockfile exists, returns this class's loader.
     * Otherwise verifies that the lockfile matches the current {@code jingle.toml} input digest,
     * matches the local approval receipt written during installation, and that every cached JAR
     * matches its recorded SHA-256 hash. Cached {@link URLClassLoader} instances are reused by
     * host-entry path/mtime and JAR content hash, parented to the platform class loader so
     * project dependencies remain isolated from the CLI runtime.</p>
     *
     * @return verified dependency class loader
     * @throws IOException if the manifest, lockfile, approval receipt, or cached JARs are missing,
     *                     modified, or stale
     */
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

    /**
     * Creates a standard exception instructing the user to review metadata and re-run installation.
     *
     * @return new {@link IOException} describing missing, modified, or stale dependencies
     */
    private IOException missing() {
        return new IOException("Missing, modified or stale dependencies. Review jingle.toml and jingle.lock, then run jingle install.");
    }

    /**
     * Resolves the content-addressed cache location for a JAR with the given SHA-256 digest.
     *
     * @param hash lowercase 64-character hexadecimal SHA-256 digest
     * @return path {@code <home>/lib/<hash>.jar}
     */
    private Path library(String hash) {
        return home.resolve("lib").resolve(hash + ".jar");
    }

    /**
     * Copies a resolved JAR into the content-addressed cache under {@code hash}, verifying both
     * its digest and the absence of embedded {@code Class-Path} manifest attributes or
     * {@code META-INF/INDEX.LIST} entries before atomically moving it into place.
     *
     * <p>Skips copying if a regular file with the matching digest already exists at the target
     * path.</p>
     *
     * @param source resolved artifact path in the local Maven repository
     * @param hash   expected lowercase 64-character hexadecimal SHA-256 digest
     * @throws IOException if the file changes during copy, embeds a classpath/index, or cannot be stored
     */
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

    /**
     * Reads a regular file (without following symbolic links) as a UTF-8 string.
     *
     * @param file path to read
     * @return file contents, or {@code null} if {@code file} does not exist
     * @throws IOException if {@code file} is not a regular file (e.g., symlink or directory) or reading fails
     */
    private static String read(Path file) throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("Expected a regular file: " + file);
        return Files.readString(file);
    }

    /**
     * Atomically writes {@code content} to {@code file} via a sibling temporary file, or deletes
     * {@code file} when {@code content} is {@code null}.
     *
     * @param file    target file path
     * @param content text to write, or {@code null} to delete {@code file}
     * @throws IOException if directory creation, writing, moving, or deletion fails
     */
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
