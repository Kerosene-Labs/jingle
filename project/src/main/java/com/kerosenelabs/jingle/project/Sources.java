package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceNames;
import com.kerosenelabs.jingle.SourceError;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/** Use the same discovery rules for execution and inspection. Keep inspection paths project-relative. */
public final class Sources {
    private Sources() {}

    public static Program load(Path input) throws IOException {
        return load(input, false);
    }

    public static Inspection inspect(Path input) throws IOException {
        return Inspection.of(load(input, true));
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
        var buffers = new HashMap<Path, String>();
        documents.forEach((name, source) -> {
            if (!relativeSource(name)) throw new IllegalArgumentException("Expected a project-relative .jgl file.");
            buffers.put(base.resolve(name), source);
        });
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
                    end
                end
                """.formatted(name), java.nio.file.StandardOpenOption.CREATE_NEW);
        return file;
    }

    private static Program load(Path input, boolean relative) throws IOException {
        if (!Files.isDirectory(input)) {
            return Program.parseFiles(Map.of(name(relative ? input.getFileName() : input), read(input)));
        }

        return new ResourceProject(input, Map.of()).load();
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
