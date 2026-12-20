package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.project.Sources;
import com.kerosenelabs.jingle.ui.WebUi;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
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
    @FunctionalInterface
    interface Loader {
        Program load() throws IOException;
    }

    private record Snapshot(Program program, WebUi webUi) {}

    private final Path project;
    private final Loader loader;
    private final Function<Program, WebUi> uiFactory;
    private final ServerLog log;
    private final AtomicReference<Snapshot> current;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread watcher;
    private volatile Map<Path, String> lastState;

    LiveProgram(Path project, Program initial, WebUi initialUi, Loader loader,
                Function<Program, WebUi> uiFactory, ServerLog log) {
        this.project = project.toAbsolutePath().normalize();
        this.loader = loader;
        this.uiFactory = uiFactory;
        this.log = log;
        this.current = new AtomicReference<>(new Snapshot(initial, initialUi));
        this.lastState = scan(this.project);
    }

    Program.Outcome evaluate(Program.Input input) {
        return current.get().program().evaluate(input);
    }

    WebUi webUi() {
        return current.get().webUi();
    }

    Program program() {
        return current.get().program();
    }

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

    /** Checks for file changes once and reloads if needed. Returns true if a reload succeeded. */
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

    @Override
    public void close() {
        running.set(false);
        Thread thread = watcher;
        if (thread != null) thread.interrupt();
    }

    static Map<Path, String> scan(Path root) {
        var result = new TreeMap<Path, String>();
        for (String dir : new String[]{"resources", "types"}) {
            Path folder = root.resolve(dir);
            if (!Files.isDirectory(folder)) continue;
            try (Stream<Path> paths = Files.walk(folder)) {
                paths.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".jgl"))
                        .forEach(p -> {
                            try {
                                var mtime = Files.getLastModifiedTime(p).toMillis();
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

    /** Convenience check so callers can discover all .jgl files in a project. */
    static java.util.List<Path> sourceFiles(Path target) throws IOException {
        if (Files.isRegularFile(target)) return java.util.List.of(target);
        if (!Files.isDirectory(target)) {
            throw new IOException("Expected a .jgl file or project directory, not " + target + ".");
        }
        return scan(target.toAbsolutePath().normalize()).keySet().stream().sorted().toList();
    }
}
