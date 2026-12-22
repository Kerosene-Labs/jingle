package com.kerosenelabs.jingle;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public facts only. Never serialize evaluation instructions, source text or request values. */
public record Inspection(List<String> resources, List<Shape> types, List<Operation> routes, List<Storage.Model> models) {
    public record Location(String file, int line, int column) {
        Location(Lexer.Token token) {
            this(token.file(), token.line() + 1, token.column() + 1);
        }
    }
    public record Shape(String name, Map<String, String> fields, List<String> choices, Location source) {
        public Shape(String name, Map<String, String> fields, Location source) {
            this(name, fields, List.of(), source);
        }
    }
    public record Input(String name, String type, String source, boolean optional) {
        public Input(String name, String type, String source) { this(name, type, source, false); }
    }
    public record Operation(String resource, String method, String path, String access, boolean web,
                            List<Input> inputs, String responseType, Location source) {}

    public static Inspection of(Program program) {
        var routes = program.tree.scopes().stream().flatMap(scope -> scope.endpoints().stream().map(endpoint -> {
            String template = endpoint.path().template();
            String path = Program.API_PREFIX + (template.equals("/") ? "" : template);
            return new Operation(
                    scope.resource() == null ? null : scope.resource().text(), endpoint.path().method().name(),
                    path, endpoint.access(), scope.web(), endpoint.inputs().stream()
                            .map(b -> new Input(b.name().text(), b.type() instanceof Ast.Scalar scalar ? scalar.name() : b.type().spelling(), b.source().name(), b.optional())).toList(),
                    endpoint.returns() == null ? null : endpoint.returns().text(), new Location(endpoint.origin()));
        })).toList();
        var types = program.tree.shapes().values().stream().map(shape -> {
            var fields = new LinkedHashMap<String, String>();
            shape.fields().forEach((name, type) -> fields.put(name, type.type() instanceof Ast.Scalar scalar
                    ? scalar.name() : type.type().spelling()));
            return new Shape(shape.name().text(), Collections.unmodifiableMap(fields), shape.choices(),
                    new Location(shape.name()));
        }).toList();
        return new Inspection(program.tree.scopes().stream().map(Ast.Scope::resource)
                .filter(java.util.Objects::nonNull).map(Lexer.Token::text).distinct().toList(),
                types, routes, program.models());
    }

    /** A scheduled background job declared inside a resource. */
    public record Job(String resource, String schedule, String target, Location source) {}

    public List<Job> jobs(Program program) {
        return program.jobs();
    }

    /** web says whether the web console shows the resource. It does not change who may call its API routes. */
    public record Resource(String name, boolean web, boolean persistent, List<Operation> routes, List<Shape> types) {}

    public Resource resource(String name) {
        if (!resources.contains(name)) return null;
        var operations = routes.stream().filter(r -> name.equals(r.resource())).toList();
        String defaultFolder = "resources/" + ResourceNames.directory(ResourceNames.stem(name)) + "/types/";
        String folder = operations.stream()
                .map(op -> op.source().file())
                .filter(f -> f != null && f.contains("/"))
                .map(f -> f.substring(0, f.lastIndexOf('/') + 1) + "types/")
                .findFirst()
                .orElse(defaultFolder);
        var model = models.stream().filter(m -> m.name().equals(name)).findFirst();
        return new Resource(name, model.map(Storage.Model::web).orElseGet(() -> operations.getFirst().web()),
                model.isPresent(), operations, types.stream()
                .filter(t -> t.source().file() != null && t.source().file().startsWith(folder)).toList());
    }
}
