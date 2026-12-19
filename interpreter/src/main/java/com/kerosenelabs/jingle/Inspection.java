package com.kerosenelabs.jingle;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public facts only. Never serialize evaluation instructions, source text or request values. */
public record Inspection(List<String> resources, List<Shape> types, List<Operation> routes) {
    public record Location(String file, int line, int column) {
        Location(Lexer.Token token) {
            this(token.file(), token.line() + 1, token.column() + 1);
        }
    }
    public record Shape(String name, Map<String, String> fields, Location source) {}
    public record Input(String name, String type, String source) {}
    public record Operation(String resource, String method, String path, String access,
                            List<Input> inputs, String responseType, Location source) {}

    public static Inspection of(Program program) {
        var routes = program.endpoints().stream().map(endpoint -> new Operation(endpoint.resource(), "GET",
                "/" + String.join("/", endpoint.path().segments()), "public", endpoint.inputs().stream()
                        .map(b -> new Input(b.name(), b.type().name(), b.source().name())).toList(),
                endpoint.returns(), new Location(endpoint.origin()))).toList();
        var types = program.shapes.values().stream().map(shape -> {
            var fields = new LinkedHashMap<String, String>();
            shape.fields().forEach((name, type) -> fields.put(name, type.name()));
            return new Shape(shape.name().text(), Collections.unmodifiableMap(fields), new Location(shape.name()));
        }).toList();
        return new Inspection(routes.stream().map(Operation::resource).filter(java.util.Objects::nonNull)
                .distinct().toList(), types, routes);
    }

    public record Resource(String name, boolean persistent, List<Operation> routes, List<Shape> types) {}

    public Resource resource(String name) {
        if (!resources.contains(name)) return null;
        var operations = routes.stream().filter(r -> name.equals(r.resource())).toList();
        String folder = "resources/" + ResourceNames.directory(ResourceNames.stem(name)) + "/types/";
        return new Resource(name, false, operations, types.stream()
                .filter(t -> t.source().file().startsWith(folder)).toList());
    }
}
