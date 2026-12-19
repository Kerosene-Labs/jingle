package com.kerosenelabs.jingle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Collect named source text in discovery order, then resolve endpoints against all exposed types. */
public final class ResourceChecker {
    private final Map<String, Program.Shape> shapes = new LinkedHashMap<>();
    private final List<Parser> pending = new ArrayList<>();

    public void type(String file, String source) {
        var shape = new Parser(file, source, new Symbols()).shape();
        var previous = shapes.putIfAbsent(shape.name().text(), shape);
        if (previous != null) throw new SourceError(shape.name(), "JGL203",
                "Type already declared at " + previous.name().location() + ".");
    }

    /** A fresh helper scope per resource. Type names and pending routes belong to the project. */
    public Scope newScope() {
        return new Scope();
    }

    public final class Scope {
        private final Symbols symbols = new Symbols();

        private Scope() {}

        public void helper(String file, String source) {
            new Parser(file, source, symbols).helpers();
        }

        public void definition(String file, String source) {
            var name = new Parser(file, source, symbols).resource(pending);
            String expected = ResourceNames.stem(name.text()) + ".jgl";
            if (!file.endsWith("/" + expected) && !file.equals(expected)) {
                throw new SourceError(name, "JGL202", "Expected definition file " + expected + ".");
            }
            symbols.checkAll();
        }
    }

    public void reserved(String file, String source) {
        new Parser(file, source, new Symbols()).requireEmpty();
    }

    public Program check() {
        if (pending.isEmpty()) {
            throw SourceError.layout("resources", "Create a resource directory with a singular definition file.");
        }
        return Program.linkEndpoints(pending, shapes);
    }
}
