package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Collect named source text in discovery order, then resolve endpoints against all exposed types. */
public final class ResourceChecker {
    private final Map<String, Ast.Shape> shapes = new LinkedHashMap<>();
    private final List<Scope> scopes = new ArrayList<>();
    /** Every loaded project file. An import can only name one of these. */
    private final Set<String> files = new HashSet<>();

    private final ClassLoader libraries;

    public ResourceChecker() {
        this(ResourceChecker.class.getClassLoader());
    }

    public ResourceChecker(ClassLoader libraries) {
        this.libraries = libraries;
    }

    public void type(String file, String source) {
        files.add(file);
        var shape = new Parser(file, source, new Symbols()).shape();
        var previous = shapes.putIfAbsent(shape.name().text(), shape);
        if (previous != null) throw new SourceError(shape.name(), "JGL203",
                "Type already declared at " + previous.name().location() + ".");
    }

    /** Check one definition outside a project, where its file name carries no meaning. */
    Program single(String file, String source) {
        newScope().definition(file, source, false);
        return check();
    }

    public Scope newScope() {
        return new Scope();
    }

    public final class Scope {
        private final Symbols symbols = new Symbols();
        private final List<Parser> pending = new ArrayList<>();
        private Token resource;
        private boolean web;
        private Token end;

        private Scope() {}

        public void helper(String file, String source) {
            files.add(file);
            new Parser(file, source, symbols, libraries).helpers();
        }

        public void definition(String file, String source) {
            files.add(file);
            definition(file, source, true);
        }

        private void definition(String file, String source, boolean named) {
            var parser = new Parser(file, source, symbols, libraries);
            resource = parser.resource(pending);
            web = parser.web();
            end = parser.previousLineEnd();
            String expected = ResourceNames.stem(resource.text()) + ".jgl";
            if (named && !file.endsWith("/" + expected) && !file.equals(expected)) {
                throw new SourceError(resource, "JGL202", "Expected definition file " + expected + ".");
            }
            scopes.add(this);
        }
    }

    public void reserved(String file, String source) {
        files.add(file);
        new Parser(file, source, new Symbols()).requireEmpty();
    }

    public Program check() {
        if (scopes.isEmpty()) {
            throw SourceError.layout("resources", "Create a resource directory with a singular definition file.");
        }
        for (var scope : scopes) {
            scope.symbols.linkImports(files, shapes);
            scope.symbols.checkAll();
        }
        var routes = new LinkedHashMap<Route, Token>();
        var failures = new ArrayList<SourceError>();
        var linked = scopes.stream()
                .map(s -> s.symbols.link(s.resource, s.web, s.end, s.pending, routes, shapes, failures)).toList();
        // Keep navigation usable while changing a response. No executable Program escapes a failed check.
        boolean fullyLinked = !failures.isEmpty() && failures.stream().allMatch(error -> error.field() != null);
        SourceError.reject(failures, fullyLinked ? SemanticModel.linked(linked, shapes.values()) : null);
        return new Program(linked, shapes);
    }
}
