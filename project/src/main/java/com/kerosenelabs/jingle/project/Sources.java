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

/** Use the same discovery rules for execution and inspection. Keep inspection paths project-relative. */
public final class Sources {
    private Sources() {}

    /** Load a project directory for execution or inspection. */
    public static Program load(Path project) throws IOException {
        if (!Files.isDirectory(project)) {
            throw new IOException("Expected a project directory, not " + project + "."
                    + (Files.exists(project) ? " To validate one file, use jingle check." : ""));
        }
        return new ResourceProject(project, Map.of()).load();
    }

    public static Inspection inspect(Path project) throws IOException {
        return Inspection.of(load(project));
    }

    /** Validate a project or one file. A file inside a project is checked with the types and helpers it uses. */
    public static Program check(Path input) throws IOException {
        if (Files.isDirectory(input)) return load(input);
        var project = enclosingProject(input.toAbsolutePath().normalize());
        return project.isPresent() ? load(project.get()) : Program.parseFiles(Map.of(name(input), read(input)));
    }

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

    public record Snapshot(Path root, Program program, Map<String, String> texts) {
        public Snapshot {
            texts = Map.copyOf(texts);
        }

        public static Snapshot standalone(Map<String, String> buffers) {
            return new Snapshot(null, Program.parseFiles(buffers), buffers);
        }

        public Program recheck(Map<String, String> updated) throws IOException {
            return root == null ? Program.parseFiles(updated) : loadProject(root, updated).program();
        }
    }

    /** Read the same project as the CLI with unsaved, project-relative document contents overlaid. */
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

    private static Map<Path, String> buffers(Path base, Map<String, String> documents) {
        var buffers = new HashMap<Path, String>();
        documents.forEach((name, source) -> {
            if (!relativeSource(name)) throw new IllegalArgumentException("Expected a project-relative .jgl file.");
            buffers.put(base.resolve(name), source);
        });
        return buffers;
    }

    /**
     * Sources under resources/ and types/ with unsaved contents overlaid, whether or not the project is valid.
     * Skips symlinks and files that cannot be read.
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

    private static boolean throughLink(Path base, Path file) {
        for (Path path = file; !path.equals(base); path = path.getParent()) {
            if (Files.isSymbolicLink(path)) return true;
        }
        return false;
    }

    /** Source keys use canonical forward slashes and never leave the project. */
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

    /** Find the enclosing project inside a client-provided workspace without traversing directory links. */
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
                        allow public
                        return {} with 200
                """.formatted(name), java.nio.file.StandardOpenOption.CREATE_NEW);
        return file;
    }

    static String name(Path file) {
        return file.toString().replace(java.io.File.separatorChar, '/');
    }

    static String read(Path file) throws IOException {
        try {
            return Files.readString(file);
        } catch (MalformedInputException e) {
            throw new IOException(file + " must be UTF-8.", e);
        }
    }
}
