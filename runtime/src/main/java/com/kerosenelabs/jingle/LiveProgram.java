package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.ui.WebUi;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Watches a project directory's {@code .jgl} files and atomically swaps in a freshly checked
 * {@link Program} and {@link WebUi} whenever sources change. Invalid edits are reported and
 * rejected without taking down the last good running version.
 */
final class LiveProgram implements Closeable {
    /** Callback used to recompile and load a {@link Program} from project sources. */
    @FunctionalInterface
    interface Loader {
        /**
         * Compiles and returns the updated {@link Program}.
         *
         * @return newly loaded program
         * @throws IOException if loading or checking fails
         */
        Program load() throws IOException;
    }

    /**
     * Immutable pair holding the active checked {@link Program} and its matching {@link WebUi}.
     *
     * @param program checked Jingle program
     * @param webUi   web console built from {@code program}
     */
    private record Snapshot(Program program, WebUi webUi) {}

    private final Path project;
    private final Loader loader;
    private final Function<Program, WebUi> uiFactory;
    private final ServerLog log;
    private final AtomicReference<Snapshot> current;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread watcher;
    private volatile Map<Path, String> lastState;

    /**
     * Creates a live-reloading program holder for {@code project}.
     *
     * @param project   project root directory
     * @param initial   initial checked program
     * @param initialUi initial web UI built from {@code initial}
     * @param loader    loader invoked on detected source changes
     * @param uiFactory factory creating a new {@link WebUi} on successful reload
     * @param log       structured server logger
     */
    LiveProgram(Path project, Program initial, WebUi initialUi, Loader loader,
                Function<Program, WebUi> uiFactory, ServerLog log) {
        this.project = project.toAbsolutePath().normalize();
        this.loader = loader;
        this.uiFactory = uiFactory;
        this.log = log;
        this.current = new AtomicReference<>(new Snapshot(initial, initialUi));
        this.lastState = scan(this.project);
    }

    /**
     * Evaluates an API input against the currently active {@link Program} snapshot.
     *
     * @param input request input
     * @return evaluation outcome
     */
    Program.Outcome evaluate(Program.Input input) {
        return current.get().program().evaluate(input);
    }

    /**
     * Returns the currently active {@link WebUi} snapshot.
     *
     * @return active web UI
     */
    WebUi webUi() {
        return current.get().webUi();
    }

    /**
     * Returns the currently active {@link Program} snapshot.
     *
     * @return active program
     */
    Program program() {
        return current.get().program();
    }

    /**
     * Starts the virtual-thread file polling loop if not already running.
     *
     * @param pollMillis interval between filesystem scans in milliseconds
     */
    void start(long pollMillis) {
        if (!running.compareAndSet(false, true)) return;
        watcher = Thread.ofVirtual().name("jingle-watch").start(() -> {
            while (running.get()) {
                try {
                    Thread.sleep(pollMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (!running.get()) break;
                pollOnce();
            }
        });
    }

    /**
     * Checks for file changes once and reloads atomically if needed. Invalid edits are logged and
     * ignored so the last valid {@link Snapshot} remains active.
     *
     * @return {@code true} if a reload succeeded, {@code false} if unchanged or failed
     */
    boolean pollOnce() {
        Map<Path, String> state = scan(project);
        if (state.equals(lastState)) return false;
        lastState = state;
        long started = System.nanoTime();
        try {
            Program reloaded = loader.load();
            WebUi reloadedUi = uiFactory.apply(reloaded);
            current.set(new Snapshot(reloaded, reloadedUi));
            log.reloaded(state.size(), System.nanoTime() - started);
            return true;
        } catch (SourceError e) {
            var first = e.failures().isEmpty() ? null : e.failures().getFirst();
            String code = first == null ? "source_error" : first.diagnostic().code();
            String location = first == null ? "unknown"
                    : first.file() + ":" + first.diagnostic().line() + ":" + first.diagnostic().column();
            log.reloadFailed(code, location);
            return false;
        } catch (Exception e) {
            log.reloadFailed(e.getClass().getSimpleName(), "project");
            return false;
        }
    }

    /** Stops the background file watcher thread. */
    @Override
    public void close() {
        running.set(false);
        Thread thread = watcher;
        if (thread != null) thread.interrupt();
    }

    /**
     * Scans {@code resources/} and {@code types/} under {@code root} for {@code .jgl} files without following symlinks.
     *
     * @param root project root directory
     * @return sorted map of file path to {@code mtime:size} fingerprint
     */
    static Map<Path, String> scan(Path root) {
        var result = new TreeMap<Path, String>();
        Path normalizedRoot = root.toAbsolutePath().normalize();
        for (String dir : new String[]{"resources", "types"}) {
            Path folder = normalizedRoot.resolve(dir);
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) continue;
            try (Stream<Path> paths = Files.walk(folder)) {
                paths.filter(p -> p.toString().endsWith(".jgl") && isSafeFile(normalizedRoot, p))
                        .forEach(p -> {
                            try {
                                var mtime = Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toMillis();
                                var size = Files.size(p);
                                result.put(p, mtime + ":" + size);
                            } catch (IOException ignored) {
                                // Skip files disappearing during an editor's atomic save.
                            }
                        });
            } catch (IOException ignored) {
                // Keep previous snapshot on transient filesystem errors.
            }
        }
        return result;
    }

    /**
     * Verifies that {@code candidate} is a regular file strictly inside {@code root} with no
     * symbolic link anywhere along the relative path from {@code root}.
     *
     * @param root      normalized project root directory
     * @param candidate candidate source file path
     * @return {@code true} if safe to inspect and read
     */
    private static boolean isSafeFile(Path root, Path candidate) {
        Path normalized = candidate.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) return false;
        if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) return false;
        for (Path current = normalized; current != null && !current.equals(root); current = current.getParent()) {
            if (Files.isSymbolicLink(current)) return false;
        }
        return true;
    }

    /**
     * Discovers all {@code .jgl} source files for a single file or project directory without
     * following symbolic links.
     *
     * @param target single {@code .jgl} file or project root directory
     * @return sorted list of discovered source file paths
     * @throws IOException if {@code target} is a symlink or neither a regular file nor directory
     */
    static java.util.List<Path> sourceFiles(Path target) throws IOException {
        if (Files.isSymbolicLink(target)) {
            throw new IOException("Refusing to follow symbolic link: " + target + ".");
        }
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) return java.util.List.of(target);
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a .jgl file or project directory, not " + target + ".");
        }
        return scan(target.toAbsolutePath().normalize()).keySet().stream().sorted().toList();
    }
}
