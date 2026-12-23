package com.kerosenelabs.jingle;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Public facts projected from a checked {@link Program}. Never serialize evaluation instructions,
 * source text, or request values.
 *
 * @param resources distinct resource names declared in the program
 * @param types     all declared {@code type} and {@code choice} shapes
 * @param routes    all HTTP endpoint routes (including persistence CRUD routes)
 * @param models    all persistent storage models
 */
public record Inspection(List<String> resources, List<Shape> types, List<Operation> routes, List<Storage.Model> models) {
    /**
     * One-based source position of a declared type, endpoint, or job.
     *
     * @param file   source key or file path
     * @param line   one-based line number
     * @param column one-based column number
     */
    public record Location(String file, int line, int column) {
        /**
         * Converts a zero-based lexer token position into a one-based {@link Location}.
         *
         * @param token source token
         */
        Location(Lexer.Token token) {
            this(token.file(), token.line() + 1, token.column() + 1);
        }
    }
    /**
     * Public summary of a declared {@code type} or {@code choice} shape.
     *
     * @param name    declared type name
     * @param fields  field names mapped to type names (empty for choice shapes)
     * @param choices allowed values for a choice shape (empty for record shapes)
     * @param source  declaration location
     */
    public record Shape(String name, Map<String, String> fields, List<String> choices, Location source) {
        /**
         * Creates a record shape inspection entry with no choice values.
         *
         * @param name   declared type name
         * @param fields field names mapped to type names
         * @param source declaration location
         */
        public Shape(String name, Map<String, String> fields, Location source) {
            this(name, fields, List.of(), source);
        }
    }
    /**
     * Declared input parameter of an HTTP endpoint.
     *
     * @param name     input parameter name
     * @param type     scalar enum name or Jingle type spelling
     * @param source   input source ({@code PATH}, {@code QUERY}, or {@code BODY})
     * @param optional whether the input may be omitted
     */
    public record Input(String name, String type, String source, boolean optional) {
        /**
         * Creates a required endpoint input description.
         *
         * @param name   input parameter name
         * @param type   scalar enum name or Jingle type spelling
         * @param source input source ({@code PATH}, {@code QUERY}, or {@code BODY})
         */
        public Input(String name, String type, String source) { this(name, type, source, false); }
    }

    /**
     * Public metadata for a single HTTP endpoint route.
     *
     * @param resource     owning resource name, or {@code null} for standalone programs
     * @param method       HTTP method name
     * @param path         runtime URL path under {@link Program#API_PREFIX}
     * @param access       normalized access rule ({@code "public"}, {@code "authenticated"}, or {@code "role:<name>"})
     * @param web          whether the owning resource is marked {@code web}
     * @param inputs       declared route inputs
     * @param responseType declared response type name, or {@code null} for untyped JSON
     * @param source       declaration location
     */
    public record Operation(String resource, String method, String path, String access, boolean web,
                            List<Input> inputs, String responseType, Location source) {}

    /**
     * Extracts public inspection metadata from a checked {@link Program}.
     *
     * @param program checked program to inspect
     * @return immutable inspection snapshot
     */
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

    /**
     * A scheduled background job declared inside a resource.
     *
     * @param resource owning resource name, or {@code null} for standalone scopes
     * @param schedule normalized interval or cron schedule string
     * @param target   name of the zero-argument target function
     * @param source   declaration location
     */
    public record Job(String resource, String schedule, String target, Location source) {}

    /**
     * Returns all scheduled background jobs declared in {@code program}.
     *
     * @param program checked program containing job declarations
     * @return immutable list of scheduled job metadata
     */
    public List<Job> jobs(Program program) {
        return program.jobs();
    }

    /**
     * Grouped inspection view of a single named resource. {@code web} controls whether the web
     * console displays the resource and does not alter API authorization rules.
     *
     * @param name       resource name
     * @param web        whether the resource is exposed in the web console
     * @param persistent whether the resource is backed by a {@link Storage.Model}
     * @param routes     HTTP endpoints owned by this resource
     * @param types      declared types located under this resource's {@code types/} directory
     */
    public record Resource(String name, boolean web, boolean persistent, List<Operation> routes, List<Shape> types) {}

    /**
     * Looks up the inspection view for a single named resource.
     *
     * @param name resource name
     * @return resource metadata, or {@code null} if {@code name} is not present
     */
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
