package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Token;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class ResourceProject {
    private final Path root;
    private final Map<String, Program.Shape> shapes = new LinkedHashMap<>();
    private final List<Parser> pending = new ArrayList<>();

    ResourceProject(Path root) {
        this.root = root;
    }

    static void validateRoot(Path root) throws IOException {
        try (var paths = Files.list(root)) {
            for (Path path : paths.sorted().toList()) {
                String name = path.getFileName().toString();
                if (name.equals("src") || name.equals("application") || name.equals("endpoints")
                        || name.endsWith(".jgl")) {
                    throw new SourceError(new Token(Lexer.Kind.INVALID, "", 0, 0, name), "JGL202",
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
        if (pending.isEmpty()) throw layout(resources, "Create a resource directory with a singular definition file.");

        var endpoints = new ArrayList<Program.Endpoint>();
        var routes = new LinkedHashMap<Route, Token>();
        for (Parser parser : pending) endpoints.add(parser.endpoint(routes, shapes));
        return new Program(endpoints, shapes);
    }

    private void resource(Path folder) throws IOException {
        String directory = folder.getFileName().toString();
        var symbols = new Symbols();
        Path definition = null;
        for (Path file : children(folder)) {
            String name = file.getFileName().toString();
            if (name.equals("types")) {
                types(file);
            } else if (name.equals("lib")) {
                helpers(file, symbols);
            } else if (name.endsWith(".jgl") && Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                String stem = name.substring(0, name.length() - 4);
                if (ResourceNames.directory(stem).equals(directory)) {
                    if (definition != null) throw layout(file, "Multiple definitions for " + directory + ".");
                    definition = file;
                } else if (ResourceNames.SUPPORT.contains(stem)) {
                    Parser helper = parser(file, symbols);
                    if (stem.equals("service")) helper.helpers();
                    else helper.requireEmpty();
                } else {
                    throw layout(file, "Unrecognized file. Put helpers in lib/" + name + ".");
                }
            } else {
                throw layout(file, "Expected a resource definition, recognized supporting file, types/ or lib/.");
            }
        }
        if (definition == null) throw layout(folder, "Missing singular resource definition in " + directory + ".");
        Token name = parser(definition, symbols).resource(pending);
        String expected = ResourceNames.stem(name.text()) + ".jgl";
        if (!expected.equals(definition.getFileName().toString())) {
            throw new SourceError(name, "JGL202", "Expected definition file " + expected + ".");
        }
        symbols.checkAll();
    }

    private void helpers(Path folder, Symbols symbols) throws IOException {
        for (Path file : children(folder)) {
            if (Files.isDirectory(file, NOFOLLOW_LINKS)) helpers(file, symbols);
            else parser(file, symbols).helpers();
        }
    }

    private void types(Path folder) throws IOException {
        if (!Files.exists(folder, NOFOLLOW_LINKS)) return;
        for (Path file : children(folder)) {
            var shape = parser(file, new Symbols()).shape();
            var previous = shapes.putIfAbsent(shape.name().text(), shape);
            if (previous != null) throw new SourceError(shape.name(), "JGL203",
                    "Type already declared at " + previous.name().location() + ".");
        }
    }

    private Parser parser(Path file, Symbols symbols) throws IOException {
        if (!file.toString().endsWith(".jgl") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw layout(file, "Expected a regular .jgl file.");
        }
        return new Parser(Sources.name(root.relativize(file)), Sources.read(file), symbols);
    }

    private List<Path> children(Path folder) throws IOException {
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) throw layout(folder, "Expected a directory without symlinks.");
        try (var stream = Files.list(folder)) {
            return stream.sorted().toList();
        }
    }

    private SourceError layout(Path file, String message) {
        return new SourceError(new Token(Lexer.Kind.INVALID, "", 0, 0,
                Sources.name(root.relativize(file))), "JGL202", message);
    }
}
