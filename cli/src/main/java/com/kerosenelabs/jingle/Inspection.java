package com.kerosenelabs.jingle;

import java.util.List;
import java.util.Map;

/** Public facts only. Never serialize evaluation instructions, source text or request values. */
record Inspection(List<String> resources, List<Shape> types, List<Operation> routes) {
    record Location(String file, int line, int column) {
        Location(Lexer.Token token) {
            this(token.file(), token.line() + 1, token.column() + 1);
        }
    }
    record Shape(String name, Map<String, Program.Type> fields, Location source) {}
    record Operation(String resource, String method, String path, String access,
                     List<Program.Binding> inputs, String responseType, Location source) {}

    static Inspection of(Program program) {
        var routes = program.endpoints().stream().map(endpoint -> new Operation(endpoint.resource(), "GET",
                "/" + String.join("/", endpoint.path().segments()), "public", endpoint.inputs(),
                endpoint.returns(), new Location(endpoint.origin()))).toList();
        var types = program.shapes.values().stream().map(shape ->
                new Shape(shape.name().text(), shape.fields(), new Location(shape.name()))).toList();
        return new Inspection(routes.stream().map(Operation::resource).filter(java.util.Objects::nonNull)
                .distinct().toList(), types, routes);
    }

    Object resource(String name) {
        if (!resources.contains(name)) return null;
        var operations = routes.stream().filter(r -> name.equals(r.resource())).toList();
        String folder = "resources/" + ResourceNames.directory(ResourceNames.stem(name)) + "/types/";
        return Map.of("name", name, "persistent", false, "routes", operations, "types", types.stream()
                .filter(t -> t.source().file().startsWith(folder)).toList());
    }
}
