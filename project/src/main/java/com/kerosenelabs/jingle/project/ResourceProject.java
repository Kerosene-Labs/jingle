package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceChecker;
import com.kerosenelabs.jingle.ResourceNames;
import com.kerosenelabs.jingle.SourceError;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class ResourceProject {
    private final Path root;
    private final ResourceChecker checker = new ResourceChecker();

    ResourceProject(Path root) {
        this.root = root;
    }

    static void validateRoot(Path root) throws IOException {
        try (var paths = Files.list(root)) {
            for (Path path : paths.sorted().toList()) {
                String name = path.getFileName().toString();
                if (name.equals("src") || name.equals("application") || name.equals("endpoints")
                        || name.endsWith(".jgl")) {
                    throw SourceError.layout(name,
                            "Cannot combine " + name + " with resources/. Put endpoints in a resource definition.");
                }
            }
        }
    }

    Program load() throws IOException {
        validateRoot(root);
        types(root.resolve("types"));
        Path resources = root.resolve("resources");
        for (Path folder : children(resources)) resource(folder);
        return checker.check();
    }

    private void resource(Path folder) throws IOException {
        String directory = folder.getFileName().toString();
        var scope = checker.newScope();
        Path definition = null;
        for (Path file : children(folder)) {
            String name = file.getFileName().toString();
            if (name.equals("types")) {
                types(file);
            } else if (name.equals("lib")) {
                helpers(file, scope);
            } else if (name.endsWith(".jgl") && Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                String stem = name.substring(0, name.length() - 4);
                if (ResourceNames.directory(stem).equals(directory)) {
                    if (definition != null) throw layout(file, "Multiple definitions for " + directory + ".");
                    definition = file;
                } else if (ResourceNames.SUPPORT.contains(stem)) {
                    if (stem.equals("service")) scope.helper(relative(file), Sources.read(file));
                    else checker.reserved(relative(file), Sources.read(file));
                } else {
                    throw layout(file, "Unrecognized file. Put helpers in lib/" + name + ".");
                }
            } else {
                throw layout(file, "Expected a resource definition, recognized supporting file, types/ or lib/.");
            }
        }
        if (definition == null) throw layout(folder, "Missing singular resource definition in " + directory + ".");
        scope.definition(relative(definition), Sources.read(definition));
    }

    private void helpers(Path folder, ResourceChecker.Scope scope) throws IOException {
        for (Path file : children(folder)) {
            if (Files.isDirectory(file, NOFOLLOW_LINKS)) helpers(file, scope);
            else scope.helper(relative(file), source(file));
        }
    }

    private void types(Path folder) throws IOException {
        if (!Files.exists(folder, NOFOLLOW_LINKS)) return;
        for (Path file : children(folder)) checker.type(relative(file), source(file));
    }

    private String source(Path file) throws IOException {
        if (!file.toString().endsWith(".jgl") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw layout(file, "Expected a regular .jgl file.");
        }
        return Sources.read(file);
    }

    private String relative(Path file) {
        return Sources.name(root.relativize(file));
    }

    private List<Path> children(Path folder) throws IOException {
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) throw layout(folder, "Expected a directory without symlinks.");
        try (var stream = Files.list(folder)) {
            return stream.sorted().toList();
        }
    }

    private SourceError layout(Path file, String message) {
        return SourceError.layout(relative(file), message);
    }
}
