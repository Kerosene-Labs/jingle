package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.dependencies.Dependencies;
import com.kerosenelabs.jingle.ResourceChecker;
import com.kerosenelabs.jingle.ResourceNames;
import com.kerosenelabs.jingle.SourceError;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Discovers, validates, and loads Jingle project directories containing {@code resources/} and
 * {@code types/}, supporting in-memory editor overlays without following symbolic links.
 */
final class ResourceProject {
    private final Path root;
    private ResourceChecker checker;

    private final Map<Path, String> buffers;
    private final Map<String, String> texts = new HashMap<>();

    /**
     * Creates a project loader for {@code root} with optional unsaved editor buffer overrides.
     *
     * @param root    project root directory
     * @param buffers in-memory file contents keyed by absolute path
     */
    ResourceProject(Path root, Map<Path, String> buffers) {
        this.root = root;
        this.buffers = Map.copyOf(buffers);
    }

    /**
     * Validates that the project root contains no misplaced {@code .jgl} files or legacy source folders.
     *
     * @throws IOException if layout validation fails or entries cannot be listed
     */
    void validateRoot() throws IOException {
        for (Path path : entries(root)) {
            String name = path.getFileName().toString();
            if (name.equals("resources") || name.equals("types")) continue;
            if (name.equalsIgnoreCase("resources") || name.equalsIgnoreCase("types")) {
                throw SourceError.layout(name, "Use lowercase resources/ and types/ directories.");
            }
            if (name.equals("src") || name.equals("application") || name.equals("endpoints")) {
                throw SourceError.layout(name,
                        "Move endpoints from " + name + " into resources/<plural>/<singular>.jgl.");
            }
            rejectMisplacedSources(path);
        }
    }

    private void rejectMisplacedSources(Path path) throws IOException {
        String name = path.getFileName().toString();
        if (name.toLowerCase(Locale.ROOT).endsWith(".jgl")) {
            throw SourceError.layout(relative(path),
                    "Place Jingle sources under resources/ or shared types under types/.");
        }
        if (!directory(path) || name.equals(".git")) return;
        for (Path child : entries(path)) rejectMisplacedSources(child);
    }

    /**
     * Discovers, parses, and type-checks all resources, helpers, and types in the project.
     *
     * @return checked {@link Program}
     * @throws IOException if files cannot be read or layout/semantic checking fails
     */
    Program load() throws IOException {
        Path resources = root.resolve("resources");
        if (!directory(resources)) {
            throw layout(resources, "Expected a resources/ directory without symlinks. "
                    + "Use jingle new PROJECT to create one.");
        }
        validateRoot();
        checker = new ResourceChecker(new Dependencies(root).classLoader());
        types(root.resolve("types"));
        for (Path folder : children(resources)) resource(folder, null);
        return checker.check();
    }

    private void resource(Path folder, String section) throws IOException {
        String directory = folder.getFileName().toString();
        // Check if this folder is a section container (has subdirectories and no singular <dir>.jgl).
        boolean hasDefinition = false;
        boolean hasSubfolders = false;
        for (Path child : children(folder)) {
            String name = child.getFileName().toString();
            if (name.endsWith(".jgl") && regularFile(child)
                    && ResourceNames.directory(name.substring(0, name.length() - 4)).equals(directory)) {
                hasDefinition = true;
            } else if (directory(child) && !name.equals("types") && !name.equals("lib")) {
                hasSubfolders = true;
            }
        }
        if (!hasDefinition && hasSubfolders) {
            String nestedSection = section == null ? directory : section + "/" + directory;
            for (Path child : children(folder)) {
                if (directory(child)) {
                    String name = child.getFileName().toString();
                    if (name.equals("types")) types(child);
                    else resource(child, nestedSection);
                } else {
                    throw layout(child, "Expected a resource subdirectory or types/ inside section " + directory + "/.");
                }
            }
            return;
        }
        var scope = checker.newScope().section(section);
        Path definition = null;
        for (Path file : children(folder)) {
            String name = file.getFileName().toString();
            if (name.equals("types")) {
                types(file);
            } else if (name.equals("lib")) {
                helpers(file, scope);
            } else if (name.endsWith(".jgl") && regularFile(file)) {
                String stem = name.substring(0, name.length() - 4);
                if (ResourceNames.directory(stem).equals(directory)) {
                    if (definition != null) throw layout(file, "Multiple definitions for " + directory + ".");
                    definition = file;
                } else if (ResourceNames.SUPPORT.contains(stem)) {
                    if (stem.equals("service")) scope.helper(relative(file), read(file));
                    else checker.reserved(relative(file), read(file));
                } else {
                    throw layout(file, "Unrecognized file. Put helpers in lib/" + name + ".");
                }
            } else {
                throw layout(file, "Expected a resource definition, recognized supporting file, types/ or lib/.");
            }
        }
        if (definition == null) throw layout(folder, "Missing singular resource definition in " + directory + ".");
        scope.definition(relative(definition), read(definition));
    }

    private void helpers(Path folder, ResourceChecker.Scope scope) throws IOException {
        for (Path file : children(folder)) {
            if (directory(file)) helpers(file, scope);
            else scope.helper(relative(file), source(file));
        }
    }

    private void types(Path folder) throws IOException {
        if (!Files.exists(folder, NOFOLLOW_LINKS) && !directory(folder)) return;
        for (Path file : children(folder)) checker.type(relative(file), source(file));
    }

    private String source(Path file) throws IOException {
        if (!file.toString().endsWith(".jgl") || !regularFile(file)) {
            throw layout(file, "Expected a regular .jgl file.");
        }
        return read(file);
    }

    private String relative(Path file) {
        return Sources.name(root.relativize(file));
    }

    private List<Path> children(Path folder) throws IOException {
        if (!directory(folder)) throw layout(folder, "Expected a directory without symlinks.");
        return entries(folder);
    }

    // An unsaved document may introduce a file or directory, never replace a symlink or special file.
    private boolean regularFile(Path file) {
        return Files.isRegularFile(file, NOFOLLOW_LINKS)
                || buffers.containsKey(file) && Files.notExists(file, NOFOLLOW_LINKS);
    }

    private boolean directory(Path folder) {
        if (Files.isDirectory(folder, NOFOLLOW_LINKS)) return true;
        return Files.notExists(folder, NOFOLLOW_LINKS)
                && buffers.keySet().stream().anyMatch(file -> !file.equals(folder) && file.startsWith(folder));
    }

    private String read(Path file) throws IOException {
        String buffer = buffers.get(file);
        String text = buffer != null ? buffer : Sources.read(file);
        texts.put(relative(file), text);
        return text;
    }

    /**
     * Returns an immutable copy of all source texts read during loading, keyed by project-relative path.
     *
     * @return project-relative path to source text mapping
     */
    Map<String, String> texts() {
        return Map.copyOf(texts);
    }

    private List<Path> entries(Path folder) throws IOException {
        var paths = new TreeSet<Path>();
        if (Files.isDirectory(folder, NOFOLLOW_LINKS)) {
            try (var stream = Files.list(folder)) {
                stream.forEach(paths::add);
            }
        }
        for (Path file : buffers.keySet()) {
            if (!file.equals(folder) && file.startsWith(folder)) {
                paths.add(folder.resolve(folder.relativize(file).getName(0)));
            }
        }
        return List.copyOf(paths);
    }

    private SourceError layout(Path file, String message) {
        return SourceError.layout(relative(file), message);
    }
}
