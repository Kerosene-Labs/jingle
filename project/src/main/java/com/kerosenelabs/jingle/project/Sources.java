package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceNames;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Use the same discovery rules for execution and inspection. Keep inspection paths project-relative. */
public final class Sources {
    private Sources() {}

    public static Program load(Path input) throws IOException {
        return load(input, false);
    }

    public static Inspection inspect(Path input) throws IOException {
        return Inspection.of(load(input, true));
    }

    public static Path addResource(Path project, String name) throws IOException {
        String stem = ResourceNames.checkedStem(name);
        Path root = project.resolve("resources");
        ResourceProject.validateRoot(project);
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

        if (Files.exists(input.resolve("resources"), LinkOption.NOFOLLOW_LINKS)) {
            return new ResourceProject(input).load();
        }
        Path src = input.resolve("src");
        Path root = Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS) ? src : input;
        Map<String, String> sources = new LinkedHashMap<>();
        try (var files = Files.find(root, Integer.MAX_VALUE,
                (file, attributes) -> attributes.isRegularFile() && file.toString().endsWith(".jgl"))) {
            for (Path file : files.sorted(Comparator.comparing(Sources::name)).toList()) {
                sources.put(name(relative ? input.relativize(file) : file), read(file));
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (sources.isEmpty()) {
            throw new IOException("No .jgl files found in " + root + ".");
        }
        return Program.parseFiles(sources);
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
