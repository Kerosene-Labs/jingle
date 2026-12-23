package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceNames;
import com.kerosenelabs.jingle.SourceError;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Project discovery, loading, checking, and scaffolding utilities shared by the CLI and tooling.
 *
 * <p>Uses the same discovery rules for execution and inspection while keeping all inspection and
 * diagnostic paths project-relative with forward slashes.</p>
 */
public final class Sources {
    /** Prevents instantiation of this static utility class. */
    private Sources() {}

    /**
     * Loads and type-checks a Jingle project directory for execution or inspection.
     *
     * @param project path to the project root directory
     * @return checked {@link Program}
     * @throws IOException if {@code project} is not a directory, layout validation fails, or files
     *                     cannot be read
     */
    public static Program load(Path project) throws IOException {
        if (!Files.isDirectory(project)) {
            throw new IOException("Expected a project directory, not " + project + "."
                    + (Files.exists(project) ? " To validate one file, use jingle check." : ""));
        }
        return new ResourceProject(project, Map.of()).load();
    }

    /**
     * Loads and inspects a Jingle project directory, returning its resources, types, and routes.
     *
     * @param project path to the project directory
     * @return structured project inspection summary
     * @throws IOException if the project cannot be read or checked
     */
    public static Inspection inspect(Path project) throws IOException {
        return Inspection.of(load(project));
    }

    /**
     * Validates a project directory or a single {@code .jgl} file.
     *
     * <p>When {@code input} lies inside a {@code resources/} or {@code types/} directory of an
     * enclosing project, the entire enclosing project is loaded so cross-file types and helpers are
     * verified together; otherwise the file is parsed standalone.</p>
     *
     * @param input project directory or single {@code .jgl} file
     * @return checked {@link Program}
     * @throws IOException if files cannot be read or layout/semantic checking fails
     */
    public static Program check(Path input) throws IOException {
        if (Files.isDirectory(input)) return load(input);
        var project = enclosingProject(input.toAbsolutePath().normalize());
        return project.isPresent() ? load(project.get()) : Program.parseFiles(Map.of(name(input), read(input)));
    }

    /**
     * Walks upward from a normalized file path to locate an enclosing Jingle project root whose
     * {@code resources/} directory exists without symbolic links.
     *
     * @param file normalized absolute path to a {@code .jgl} file
     * @return enclosing project root, or empty if {@code file} is standalone
     */
    private static Optional<Path> enclosingProject(Path file) {
        for (Path root = file.getParent(); root != null; root = root.getParent()) {
            String first = root.relativize(file).getName(0).toString();
            if ((first.equals("resources") || first.equals("types"))
                    && Files.isDirectory(root.resolve("resources"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return Optional.of(root);
            }
        }
        return Optional.empty();
    }

    /**
     * Checked snapshot of a project or standalone set of Jingle buffers.
     *
     * @param root    project root directory, or {@code null} for standalone buffers
     * @param program checked program
     * @param texts   immutable map of project-relative source texts
     */
    public record Snapshot(Path root, Program program, Map<String, String> texts) {
        /**
         * Defensively copies {@code texts} to ensure the snapshot remains immutable.
         */
        public Snapshot {
            texts = Map.copyOf(texts);
        }

        /**
         * Parses and checks standalone in-memory {@code .jgl} buffers without a project root.
         *
         * @param buffers map of file keys to source text
         * @return checked standalone snapshot
         */
        public static Snapshot standalone(Map<String, String> buffers) {
            return new Snapshot(null, Program.parseFiles(buffers), buffers);
        }

        /**
         * Rechecks the project or standalone buffers with updated file contents.
         *
         * @param updated complete updated source map
         * @return newly checked {@link Program}
         * @throws IOException if project files cannot be read
         */
        public Program recheck(Map<String, String> updated) throws IOException {
            return root == null ? Program.parseFiles(updated) : loadProject(root, updated).program();
        }
    }

    /**
     * Loads and checks the project at {@code root} with unsaved, project-relative document contents
     * overlaid on top of disk files.
     *
     * @param root      project root directory
     * @param documents map of validated project-relative {@code .jgl} paths to unsaved source text
     * @return checked {@link Snapshot} containing the loaded {@link Program} and source texts
     * @throws IOException              if loading fails or an overlaid document could not be visited
     * @throws IllegalArgumentException if any document key fails {@link #relativeSource(String)}
     */
    public static Snapshot loadProject(Path root, Map<String, String> documents) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        var buffers = buffers(base, documents);
        var project = new ResourceProject(base, buffers);
        var program = project.load();
        var texts = project.texts();
        for (String key : new TreeSet<>(documents.keySet())) {
            if (!texts.containsKey(key)) {
                throw SourceError.layout(key, "The proposed file could not be checked. Each parent must be a directory.");
            }
        }
        return new Snapshot(base, program, texts);
    }

    /**
     * Validates project-relative source keys and resolves them to absolute paths under {@code base}.
     *
     * @param base      normalized project root directory
     * @param documents map of project-relative {@code .jgl} keys to source text
     * @return mutable map of resolved absolute paths to source text
     * @throws IllegalArgumentException if any key is not a valid canonical relative {@code .jgl} path
     */
    private static Map<Path, String> buffers(Path base, Map<String, String> documents) {
        var buffers = new HashMap<Path, String>();
        documents.forEach((name, source) -> {
            if (!relativeSource(name)) throw new IllegalArgumentException("Expected a project-relative .jgl file.");
            buffers.put(base.resolve(name), source);
        });
        return buffers;
    }

    /**
     * Collects all {@code .jgl} source texts under {@code resources/} and {@code types/} with
     * unsaved document contents overlaid, regardless of whether the project currently compiles.
     *
     * <p>Skips symbolic links and unreadable files so callers such as language servers can still
     * inspect partial or broken workspaces.</p>
     *
     * @param root      project root directory
     * @param documents map of validated project-relative {@code .jgl} keys to unsaved source text
     * @return immutable map of project-relative source keys to text
     * @throws IOException              if walking the directory tree fails unexpectedly
     * @throws IllegalArgumentException if any document key fails {@link #relativeSource(String)}
     */
    public static Map<String, String> texts(Path root, Map<String, String> documents) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        var texts = new HashMap<String, String>();
        var buffers = buffers(base, documents);
        for (String folder : List.of("resources", "types")) {
            Path start = base.resolve(folder);
            Files.walkFileTree(start, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (!attributes.isRegularFile() || !file.toString().endsWith(".jgl")) return FileVisitResult.CONTINUE;
                    try {
                        texts.put(name(base.relativize(file)), read(file));
                    } catch (IOException unreadable) {
                        // Checking the project reports this file.
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFileFailed(Path file, IOException unreadable) {
                    return FileVisitResult.CONTINUE;
                }
            });
            buffers.forEach((file, source) -> {
                if (file.startsWith(start) && !throughLink(base, file)) texts.put(name(base.relativize(file)), source);
            });
        }
        return Map.copyOf(texts);
    }

    /**
     * Reports whether any path segment strictly below {@code base} up to and including {@code file}
     * is a symbolic link.
     *
     * @param base ancestor directory at which traversal stops
     * @param file descendant path to test
     * @return {@code true} if any checked segment is a symbolic link
     */
    private static boolean throughLink(Path base, Path file) {
        for (Path path = file; !path.equals(base); path = path.getParent()) {
            if (Files.isSymbolicLink(path)) return true;
        }
        return false;
    }

    /**
     * Checks that {@code name} is a canonical, relative, forward-slash {@code .jgl} path that does
     * not escape the project root.
     *
     * @param name candidate source key
     * @return {@code true} if {@code name} ends with {@code .jgl}, uses only {@code '/'} separators,
     *         is normalized and relative, and does not start with {@code ".."}
     */
    public static boolean relativeSource(String name) {
        if (!name.endsWith(".jgl") || name.contains("\\")) return false;
        try {
            Path path = Path.of(name);
            return !path.isAbsolute() && path.getRoot() == null && !path.startsWith("..")
                    && name(path.normalize()).equals(name);
        } catch (InvalidPathException invalid) {
            return false;
        }
    }

    /**
     * Finds the enclosing Jingle project root for {@code document} inside a client-provided
     * {@code workspace} without traversing directory symbolic links.
     *
     * @param workspace workspace root directory
     * @param document  document path inside {@code workspace}
     * @return enclosing project root, or empty if {@code document} is outside {@code workspace} or
     *         no project root is found before a symlink
     */
    public static Optional<Path> projectRoot(Path workspace, Path document) {
        if (!document.startsWith(workspace) || document.equals(workspace)) return Optional.empty();
        Path folder = workspace;
        Path project = null;
        for (Path segment : workspace.relativize(document)) {
            if (Files.isSymbolicLink(folder)) return Optional.empty();
            if (project == null && (Files.exists(folder.resolve("resources"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || segment.toString().equals("resources") || segment.toString().equals("types"))) {
                project = folder;
            }
            folder = folder.resolve(segment);
        }
        return Optional.ofNullable(project);
    }

    /**
     * Scaffolds a new resource directory and starter {@code .jgl} file under {@code resources/}.
     *
     * @param project path to the Jingle project root
     * @param name    singular PascalCase resource name
     * @return path to the newly created resource definition file
     * @throws IOException if the project layout is invalid or the resource already exists
     */
    public static Path addResource(Path project, String name) throws IOException {
        String stem = ResourceNames.checkedStem(name);
        Path root = project.resolve("resources");
        new ResourceProject(project, Map.of()).validateRoot();
        if (Files.isSymbolicLink(root)) throw new IOException("Expected a local resources directory.");
        Files.createDirectories(root);
        Path folder = Files.createDirectory(root.resolve(ResourceNames.directory(stem)));
        Path file = folder.resolve(stem + ".jgl");
        Files.writeString(file, """
                resource %s
                    endpoint GET "/"
                        return {} with 200
                """.formatted(name), java.nio.file.StandardOpenOption.CREATE_NEW);
        return file;
    }

    /**
     * Normalizes a path to use forward-slash separators.
     *
     * @param file path to normalize
     * @return slash-normalized path string
     */
    static String name(Path file) {
        return file.toString().replace(java.io.File.separatorChar, '/');
    }

    /**
     * Reads a UTF-8 file into a string, reporting non-UTF-8 files with a clear error message.
     *
     * @param file file path to read
     * @return file contents
     * @throws IOException if reading fails or the file is not valid UTF-8
     */
    static String read(Path file) throws IOException {
        try {
            return Files.readString(file);
        } catch (MalformedInputException e) {
            throw new IOException(file + " must be UTF-8.", e);
        }
    }
}
