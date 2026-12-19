package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Token;
import com.kerosenelabs.jingle.Program.Expression;
import com.kerosenelabs.jingle.Program.Type;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Project-wide names exist only during checking. The runtime retains resolved expressions. */
final class Symbols {
    private record Declaration(Token name, Map<String, Type> parameters, Type result, Parser body) {}
    record Definition(Map<String, Type> parameters, boolean function, Expression value) {}

    private final Map<String, Declaration> declarations = new LinkedHashMap<>();
    private final Map<String, Definition> resolved = new LinkedHashMap<>();
    private final Set<String> resolving = new HashSet<>();
    private int depth;

    void declare(Token name, Map<String, Type> parameters, Type result, Parser body) {
        var previous = declarations.putIfAbsent(name.text(), new Declaration(name, parameters, result, body));
        if (previous != null) {
            throw new SourceError(name, "JGL110", "Name '" + name.text()
                    + "' was already declared at " + previous.name().location() + ".");
        }
    }

    void checkAll() {
        for (var declaration : declarations.values()) {
            resolve(declaration.name());
        }
    }

    Definition resolve(Token reference) {
        String name = reference.text();
        var known = resolved.get(name);
        if (known != null) return known;
        var declaration = declarations.get(name);
        if (declaration == null) {
            throw new SourceError(reference, "JGL108", "Unknown name '" + name + "'.");
        }
        if (!resolving.add(name)) {
            throw new SourceError(reference, "JGL111", "Circular reference to '" + name
                    + "' declared at " + declaration.name().location() + ".");
        }
        enter(reference);
        var value = declaration.body().checkedExpression(declaration.parameters(), declaration.result());
        boolean function = declaration.result() != null;
        if (!function) value = Program.constant(declaration.name(), value);
        var definition = new Definition(declaration.parameters(), function, value);
        resolved.put(name, definition);
        resolving.remove(name);
        leave();
        return definition;
    }

    void enter(Token token) {
        if (++depth > 64) {
            throw new SourceError(token, "JGL112", "Too many nested calls or references.");
        }
    }

    void leave() {
        depth--;
    }
}
