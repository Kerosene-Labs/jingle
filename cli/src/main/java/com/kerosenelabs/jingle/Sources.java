package com.kerosenelabs.jingle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/** A file stands alone. A project uses src/ when present, otherwise the supplied directory. */
final class Sources {
    private Sources() {}

    static Program load(Path input) throws IOException {
        if (!Files.isDirectory(input)) return Program.parse(read(input));

        Path src = input.resolve("src");
        Path root = Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS) ? src : input;
        Map<String, String> sources = new LinkedHashMap<>();
        try (var files = Files.find(root, Integer.MAX_VALUE,
                (file, attributes) -> attributes.isRegularFile() && file.toString().endsWith(".jgl"))) {
            for (Path file : files.sorted(Comparator.comparing(Sources::name)).toList()) {
                sources.put(name(file), read(file));
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (sources.isEmpty()) {
            throw new IOException("No .jgl files found in " + root + ".");
        }
        return Program.parseFiles(sources);
    }

    private static String name(Path file) {
        return file.toString().replace(java.io.File.separatorChar, '/');
    }

    private static String read(Path file) throws IOException {
        try {
            return Files.readString(file);
        } catch (MalformedInputException e) {
            throw new IOException(file + " must be UTF-8.", e);
        }
    }
}
