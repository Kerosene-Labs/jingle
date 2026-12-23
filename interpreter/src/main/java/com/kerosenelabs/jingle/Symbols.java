package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** One resource's declaration pass, followed by dependency-ordered checking and linking. */
final class Symbols {
    /**
     * Deferred declaration entry awaiting dependency-ordered type checking.
     *
     * @param name       declaration name token
     * @param parameters ordered parameter declarations (empty for shared constants)
     * @param function   {@code true} for a function, {@code false} for a shared constant
     * @param result     declared return or value type
     * @param body       saved parser positioned at the start of the declaration body
     */
    private record Declaration(Token name, Map<String, Property> parameters, boolean function, Type result, Parser body) {}

    /**
     * Pending import statement paired with its decoded target path text.
     *
     * @param statement parsed import AST node
     * @param path      decoded path literal text
     */
    private record RequestedImport(Import statement, String path) {}

    private final List<RequestedImport> requests = new ArrayList<>();
    /** Linked imports by importing file, then by name. */
    private final Map<String, Map<String, LinkedImport>> imports = new LinkedHashMap<>();
    /** Imported names with a use. Resolved helpers are cached, so linking the imports again must keep these. */
    private final Set<Token> used = new HashSet<>();
    private final Map<String, Token> names = new LinkedHashMap<>();
    private final Map<String, Declaration> declarations = new LinkedHashMap<>();
    private final Map<String, Definition> resolved = new LinkedHashMap<>();
    private final List<Job> pendingJobs = new ArrayList<>();
    private final Set<String> resolving = new HashSet<>();
    private int depth;

    /**
     * Records a scheduled background job declaration to be linked against resource definitions.
     *
     * @param job parsed job declaration
     */
    void addJob(Job job) {
        pendingJobs.add(job);
    }

    /**
     * Registers a top-level constant or function declaration for deferred dependency-ordered checking.
     *
     * @param name     declaration name token
     * @param parameters ordered parameter map (empty for shared constants)
     * @param function {@code true} for a function, {@code false} for a shared constant
     * @param result   declared return or value type
     * @param body     parser positioned at the start of the declaration body
     * @throws SourceError with {@code JGL110} if the name is already declared in this scope
     */
    void declare(Token name, Map<String, Property> parameters, boolean function, Type result, Parser body) {
        register(name);
        declarations.put(name.text(), new Declaration(name, parameters, function, result, body));
    }

    /**
     * Registers an already-resolved Java import binding in this scope.
     *
     * @param definition resolved Java binding definition
     * @throws SourceError with {@code JGL110} if the name is already declared in this scope
     */
    void declareImport(Definition definition) {
        register(definition.name());
        resolved.put(definition.name().text(), definition);
    }

    /**
     * Records a declared name in this scope's namespace, rejecting duplicate declarations.
     *
     * @param name declaration name token
     * @throws SourceError with {@code JGL110} if {@code name} is already declared in this scope
     */
    private void register(Token name) {
        var previous = names.putIfAbsent(name.text(), name);
        if (previous != null) throw alreadyDeclared(name, previous);
    }

    /**
     * Builds a {@code JGL110} duplicate-declaration diagnostic pointing to the earlier declaration.
     *
     * @param name     conflicting declaration token
     * @param previous earlier declaration token with the same name
     * @return constructed {@link SourceError}
     */
    private static SourceError alreadyDeclared(Token name, Token previous) {
        return new SourceError(name, "JGL110", "Name '" + name.text()
                + "' was already declared at " + previous.location() + ".");
    }

    /**
     * Queues a file import statement to be resolved once all project files are parsed.
     *
     * @param statement parsed import AST node
     * @param path      decoded import path string
     */
    void requestImport(Import statement, String path) {
        requests.add(new RequestedImport(statement, path));
    }

    /**
     * Links every queued import against the loaded project files and shapes. Standalone sources
     * have no files to import from.
     *
     * @param files  all loaded project source keys (empty for standalone source)
     * @param shapes project-wide declared {@code type} and {@code choice} shapes
     * @throws SourceError with {@code JGL205} or {@code JGL110} on invalid, private, missing, or colliding imports
     */
    void linkImports(Set<String> files, Map<String, Shape> shapes) {
        imports.clear();
        for (var request : requests) {
            Token name = request.statement().name();
            Token declaration = declarationOf(request, files, shapes);
            Token local = names.get(name.text());
            if (local != null && local.file().equals(name.file())) throw alreadyDeclared(name, local);
            var previous = imports.computeIfAbsent(name.file(), file -> new LinkedHashMap<>())
                    .putIfAbsent(name.text(), new LinkedImport(name, declaration));
            if (previous != null) throw alreadyDeclared(name, previous.name());
        }
    }

    /**
     * Resolves a single import request to the declaration token it targets, enforcing project
     * presence, canonical paths, resource privacy, and symbol existence.
     *
     * @param request queued import statement and decoded path
     * @param files   all loaded project source keys
     * @param shapes  project-wide declared shapes
     * @return target declaration token
     * @throws SourceError with {@code JGL205} if the import is invalid, private, or cannot be resolved
     */
    private Token declarationOf(RequestedImport request, Set<String> files, Map<String, Shape> shapes) {
        Token name = request.statement().name();
        Token path = request.statement().path();
        if (files.isEmpty()) {
            throw new SourceError(path, "JGL205", "Imports need a project. This source was checked on its own.");
        }
        Token helper = names.get(name.text());
        Token type = shapes.containsKey(name.text()) ? shapes.get(name.text()).name() : null;
        String target;
        try {
            target = ImportPath.resolve(path, request.path(), name.file());
        } catch (SourceError invalid) {
            throw wrongImport(path, invalid.getMessage(), request, helper, type, List.of());
        }
        // Answer from the path alone, so the error never says whether a private file or name exists.
        if (ImportPath.isPrivate(name.file(), target)) {
            throw new SourceError(path, "JGL205", "Only types can be imported from another resource.");
        }
        if (!files.contains(target)) {
            throw wrongImport(path, "There is no " + target + " in this project.", request, helper, type, List.of());
        }
        if (helper != null && helper.file().equals(target)) return helper;
        if (type != null && type.file().equals(target)) return type;
        throw wrongImport(name, "No type or helper named '" + name.text() + "' is declared in " + target + ".",
                request, helper, type, importable(target, request, shapes));
    }

    /**
     * Returns candidate names the request could import from {@code target} instead.
     * Excludes resource types when the importing file is a helper file.
     *
     * @param target  resolved target source key
     * @param request failing import request
     * @param shapes  project-wide declared shapes
     * @return sorted list of available importable names
     */
    private List<String> importable(String target, RequestedImport request, Map<String, Shape> shapes) {
        String file = request.statement().name().file();
        var found = new TreeSet<String>();
        for (var name : names.values()) if (target.equals(name.file())) found.add(name.text());
        if (!ImportPath.isHelperFile(file)) {
            for (var shape : shapes.values()) if (target.equals(shape.name().file())) found.add(shape.name().text());
        }
        found.removeIf(name -> isTaken(name, file, request));
        return List.copyOf(found);
    }

    /**
     * Chooses the best replacement declaration for a broken import. When both a helper and a type
     * share the same name, the requested path determines which one is suggested.
     *
     * @param request failing import request
     * @param helper  matching helper declaration token, or {@code null}
     * @param type    matching type declaration token, or {@code null}
     * @return suggested declaration token, or {@code null}
     */
    private Token replacement(RequestedImport request, Token helper, Token type) {
        String file = request.statement().name().file();
        if (type == null || importLine(type, file, request) == null) return helper;
        boolean meansType = type.file().equalsIgnoreCase(ImportPath.requested(request.path(), file));
        return meansType || importLine(helper, file, request) == null ? type : helper;
    }

    /**
     * Builds the import statement line that makes {@code declaration} visible in {@code file}, or
     * returns {@code null} when it is already local, private, unreachable, or shadowed.
     *
     * @param declaration target declaration token, or {@code null}
     * @param file        source key of the importing file
     * @param replaced    import request being replaced (ignored when checking name collisions), or {@code null}
     * @return import line string, or {@code null}
     */
    private String importLine(Token declaration, String file, RequestedImport replaced) {
        if (declaration == null || declaration.file().equals(file) || ImportPath.isPrivate(file, declaration.file())) return null;
        return isTaken(declaration.text(), file, replaced) ? null : ImportPath.line(file, declaration);
    }

    /**
     * Reports whether {@code file} already declares or imports {@code name}, excluding {@code replaced}.
     *
     * @param name     candidate identifier name
     * @param file     source key of the importing file
     * @param replaced import request being replaced, or {@code null}
     * @return {@code true} if the name is already taken in {@code file}
     */
    private boolean isTaken(String name, String file, RequestedImport replaced) {
        Token declared = names.get(name);
        if (declared != null && declared.file().equals(file)) return true;
        return requests.stream().anyMatch(other -> other != replaced
                && other.statement().name().text().equals(name) && other.statement().name().file().equals(file));
    }

    /**
     * Returns the local declaration or linked import that blocks importing {@code declaration} into
     * {@code file}, or {@code null} if nothing blocks it or the target is unreachable.
     *
     * @param declaration desired declaration token, or {@code null}
     * @param file        source key of the importing file
     * @return blocking declaration token, or {@code null}
     */
    private Token blocking(Token declaration, String file) {
        if (declaration == null || ImportPath.isPrivate(file, declaration.file())
                || ImportPath.line(file, declaration) == null) return null;
        Token declared = names.get(declaration.text());
        if (declared != null && declared.file().equals(file)) return declared;
        var linked = imports.getOrDefault(file, Map.of()).get(declaration.text());
        return linked == null ? null : linked.declaration();
    }

    /**
     * Builds a {@code JGL205} error for an invalid import, attaching a suggested replacement line
     * when one can be computed.
     *
     * @param token      offending import token
     * @param problem    description of the import failure
     * @param request    failing import request
     * @param helper     matching helper declaration token, or {@code null}
     * @param type       matching type declaration token, or {@code null}
     * @param candidates alternative importable names from the target file
     * @return constructed {@link SourceError}
     */
    private SourceError wrongImport(Token token, String problem, RequestedImport request, Token helper, Token type,
                                    List<String> candidates) {
        Token replacement = replacement(request, helper, type);
        String line = importLine(replacement, token.file(), request);
        if (line == null) return new SourceError(token, "JGL205", problem, candidates);
        return SourceError.wrongImport(token, problem + " '" + replacement.text() + "' is declared in "
                + replacement.file() + ". Use '" + line + "'.", line);
    }

    /**
     * Type-checks and resolves all declared constants and functions in dependency order.
     */
    void checkAll() {
        for (var declaration : declarations.values()) resolve(declaration.name(), Set.of());
    }

    /**
     * Parses and links all pending endpoints and scheduled jobs into a {@link Scope}.
     *
     * @param resource resource declaration token, or {@code null} for standalone programs
     * @param web      whether the resource is marked {@code web}
     * @param end      last real token of the resource header
     * @param pending  parsers positioned at each endpoint declaration
     * @param routes   route table updated to detect overlapping endpoints
     * @param shapes   project-wide declared response and choice shapes
     * @param failures collector for recoverable endpoint, response, and job errors
     * @return linked {@link Scope}
     */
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
        var linkedJobs = new ArrayList<Job>();
        for (var job : pendingJobs) {
            var def = resolved.get(job.target().text());
            if (def == null) {
                failures.add(SourceError.unknown(job.target(), resolved.keySet()));
            } else if (!def.function() || !def.parameters().isEmpty()) {
                failures.add(new SourceError(job.target(), "JGL220",
                        "Scheduled job target '" + job.target().text() + "' must be a zero-argument function."));
            } else {
                linkedJobs.add(job);
            }
        }
        var linked = imports.values().stream().flatMap(file -> file.values().stream()).toList();
        return new Scope(resource, web, end, linked, List.copyOf(resolved.values()), List.copyOf(endpoints),
                null, List.copyOf(linkedJobs));
    }

    /**
     * Reports unused imports in source order as {@link SourceError#UNUSED_IMPORT} ({@code JGL206}).
     * Skips files that had an unresolved endpoint error because that error may mask a use.
     *
     * @param failures previously collected endpoint and response failures
     * @return unused-import diagnostics
     */
    List<SourceError> unusedImports(List<SourceError> failures) {
        var unresolved = new HashSet<String>();
        for (var failure : failures) if (failure.field() == null) unresolved.add(failure.file());
        return requests.stream().map(request -> request.statement().name())
                .filter(name -> !used.contains(name) && !unresolved.contains(name.file()))
                .map(name -> new SourceError(name, SourceError.UNUSED_IMPORT, "Unused import '" + name.text() + "'."))
                .toList();
    }

    /**
     * Returns all names visible in {@code file}: the given local bindings plus helpers declared in
     * or imported into {@code file}.
     *
     * @param locals local variable and parameter names in scope
     * @param file   source key of the referencing file
     * @return sorted set of visible names
     */
    Set<String> visible(Set<String> locals, String file) {
        var visible = new TreeSet<>(locals);
        for (var name : names.values()) if (isVisible(name, file)) visible.add(name.text());
        return visible;
    }

    /**
     * Returns all type names declared in or imported into {@code file}.
     *
     * @param shapes project-wide declared shapes
     * @param file   source key of the referencing file
     * @return sorted set of visible type names
     */
    Set<String> visibleTypes(Map<String, Shape> shapes, String file) {
        var visible = new TreeSet<String>();
        for (var shape : shapes.values()) if (isVisible(shape.name(), file)) visible.add(shape.name().text());
        return visible;
    }

    /**
     * Reports whether {@code declaration} is visible to {@code file} either locally or via a linked import.
     *
     * @param declaration target declaration token
     * @param file        source key of the referencing file
     * @return {@code true} if visible
     */
    private boolean isVisible(Token declaration, String file) {
        if (Objects.equals(declaration.file(), file)) return true;
        var linked = imports.getOrDefault(file, Map.of()).get(declaration.text());
        return linked != null && linked.declaration().equals(declaration);
    }

    /**
     * Marks the linked import matching {@code reference} as used so it is not flagged with {@code JGL206}.
     *
     * @param reference identifier token that referenced the imported symbol
     */
    private void markUsed(Token reference) {
        var linked = imports.getOrDefault(reference.file(), Map.of()).get(reference.text());
        if (linked != null) used.add(linked.name());
    }

    /**
     * Resolves a response type token against project shapes visible to its file.
     *
     * @param reference response type token
     * @param shapes    project-wide declared shapes
     * @return resolved {@link Shape}
     * @throws SourceError with {@code JGL203} if the type is missing or not imported
     */
    Shape responseType(Token reference, Map<String, Shape> shapes) {
        String file = reference.file();
        var shape = shapes.get(reference.text());
        if (shape != null && isVisible(shape.name(), file)) {
            markUsed(reference);
            return shape;
        }
        Token type = shape == null ? null : shape.name();
        throw SourceError.unknownType(reference, visibleTypes(shapes, file), importLine(type, file, null),
                blocking(type, file));
    }

    /**
     * Resolves a helper or shared-value reference, recursively checking its declaration if not yet resolved.
     *
     * @param reference identifier token at the call or read site
     * @param locals    local names currently in scope for error suggestions
     * @return resolved {@link Definition}
     * @throws SourceError with {@code JGL108}, {@code JGL111}, or {@code JGL112} on missing, circular, or overly nested references
     */
    Definition resolve(Token reference, Set<String> locals) {
        String name = reference.text();
        String file = reference.file();
        var declared = names.get(name);
        if (declared == null || !isVisible(declared, file)) {
            throw SourceError.unknown(reference, visible(locals, file), importLine(declared, file, null),
                    blocking(declared, file));
        }
        markUsed(reference);
        var known = resolved.get(name);
        if (known != null) return known;
        var declaration = declarations.get(name);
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

    /**
     * Increments the compile-time reference/call nesting depth and rejects excessive recursion.
     *
     * @param token source token used for error reporting
     * @throws SourceError with {@code JGL112} if nesting depth exceeds 64
     */
    void enter(Token token) {
        if (++depth > 64) throw new SourceError(token, "JGL112", "Too many nested calls or references.");
    }

    /**
     * Decrements the compile-time reference/call nesting depth on exit.
     */
    void leave() {
        depth--;
    }
}
