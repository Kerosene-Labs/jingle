package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One resource's declaration pass, followed by dependency-ordered checking and linking. */
final class Symbols {
    private record Declaration(Token name, Map<String, Property> parameters, boolean function, Type result, Parser body) {}

    private final Map<String, Token> names = new LinkedHashMap<>();
    private final Map<String, Declaration> declarations = new LinkedHashMap<>();
    private final Map<String, Definition> resolved = new LinkedHashMap<>();
    private final Set<String> resolving = new HashSet<>();
    private int depth;

    void declare(Token name, Map<String, Property> parameters, boolean function, Type result, Parser body) {
        register(name);
        declarations.put(name.text(), new Declaration(name, parameters, function, result, body));
    }

    void declareImport(Definition definition) {
        register(definition.name());
        resolved.put(definition.name().text(), definition);
    }

    private void register(Token name) {
        var previous = names.putIfAbsent(name.text(), name);
        if (previous != null) {
            throw new SourceError(name, "JGL110", "Name '" + name.text()
                    + "' was already declared at " + previous.location() + ".");
        }
    }

    void checkAll() {
        for (var declaration : declarations.values()) resolve(declaration.name(), Set.of());
    }

    Scope link(Token resource, boolean web, Token end, List<Parser> pending, Map<Route, Token> routes,
               Map<String, Shape> shapes, List<SourceError> failures) {
        var endpoints = new ArrayList<Endpoint>();
        for (var parser : pending) {
            try {
                var endpoint = parser.endpoint(routes, shapes);
                if (endpoint.responseType() != null) {
                    ResponseChecker.check(endpoint, endpoint.block(), failures);
                }
                endpoints.add(endpoint);
            } catch (SourceError problem) {
                // Endpoint cursors are independent. Never execute or index a partially linked program.
                failures.add(problem);
            }
        }
        return new Scope(resource, web, end, List.copyOf(resolved.values()), List.copyOf(endpoints));
    }

    Set<String> visible(Set<String> locals) {
        var visible = new java.util.TreeSet<>(locals);
        visible.addAll(names.keySet());
        return visible;
    }

    Definition resolve(Token reference, Set<String> locals) {
        String name = reference.text();
        var known = resolved.get(name);
        if (known != null) return known;
        var declaration = declarations.get(name);
        if (declaration == null) {
            throw SourceError.unknown(reference, visible(locals));
        }
        if (!resolving.add(name)) {
            throw new SourceError(reference, "JGL111", "Circular reference to '" + name
                    + "' declared at " + declaration.name().location() + ".");
        }
        enter(reference);
        var definition = declaration.body().definition(declaration.name(), declaration.parameters(),
                declaration.function(), declaration.result());
        resolved.put(name, definition);
        resolving.remove(name);
        leave();
        return definition;
    }

    void enter(Token token) {
        if (++depth > 64) throw new SourceError(token, "JGL112", "Too many nested calls or references.");
    }

    void leave() {
        depth--;
    }
}
