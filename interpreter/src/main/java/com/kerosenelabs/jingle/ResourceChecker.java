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
        private Persistence.Declaration persistence;
        private String section;

        private Scope() {}

        /** Optional nested directory prefix relative to {@code resources/} (e.g. {@code "sales"}). */
        public Scope section(String section) {
            this.section = (section == null || section.isBlank()) ? null : section;
            return this;
        }

        public void helper(String file, String source) {
            files.add(file);
            new Parser(file, source, symbols, libraries).helpers();
        }

        public void definition(String file, String source) {
            files.add(file);
            definition(file, source, true);
        }

        private void definition(String file, String source, boolean named) {
            var parser = new Parser(file, source, symbols, libraries, shapes);
            parser.section(section);
            resource = parser.resource(pending);
            web = parser.web();
            persistence = parser.persistence();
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
        var declarations = new LinkedHashMap<String, Persistence.Declaration>();
        for (var scope : scopes) {
            if (scope.persistence == null) continue;
            var declared = scope.persistence;
            if (declarations.putIfAbsent(declared.name().text(), declared) != null) {
                throw new SourceError(declared.name(), "JGL210", "Persistent resource already declared.");
            }
        }
        var tables = new HashSet<String>();
        for (var declared : declarations.values()) {
            if (declared.model().table().startsWith("sqlite_")) {
                throw new SourceError(declared.name(), "JGL210", "SQLite reserves table names starting with sqlite_.");
            }
            if (!tables.add(declared.model().table())) {
                throw new SourceError(declared.name(), "JGL210", "Persistent resources must have distinct table names.");
            }
            for (var field : declared.fields()) {
                if (field.reference() != null && !declarations.containsKey(field.reference().text())) {
                    throw new SourceError(field.reference(), "JGL210", "Reference a persistent resource in this project.");
                }
            }
        }
        var linked = scopes.stream().map(s -> {
            var scope = s.symbols.link(s.resource, s.web, s.end, s.pending, routes, shapes, failures);
            if (s.persistence == null) return scope;
            var endpoints = new ArrayList<>(scope.endpoints());
            try {
                endpoints.addAll(s.persistence.endpoints(routes));
            } catch (SourceError collision) {
                failures.add(collision);
            }
            return new Ast.Scope(scope.resource(), scope.web(), scope.end(), scope.imports(), scope.definitions(),
                    List.copyOf(endpoints), s.persistence, scope.jobs());
        }).toList();
        failures.addAll(scopes.stream().flatMap(s -> s.symbols.unusedImports(failures).stream()).toList());
        SourceError.reject(failures, linked, shapes.values());
        return new Program(linked, shapes);
    }
}
