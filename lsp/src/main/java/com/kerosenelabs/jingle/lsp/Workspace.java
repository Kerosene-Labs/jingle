package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.kerosenelabs.jingle.SemanticModel.Position;
import com.kerosenelabs.jingle.SemanticModel.Span;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.analysis.Importables;
import com.kerosenelabs.jingle.analysis.SemanticTools;
import com.kerosenelabs.jingle.analysis.StaticAnalysis;
import com.kerosenelabs.jingle.project.Sources;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Tracks open editor buffers, workspace folder roots, and per-project {@link Snapshot} analyses.
 *
 * <p>Each project snapshot merges all open buffers for that unit with files discovered beneath its
 * initialized workspace root.
 */
final class Workspace {
    /**
     * Compilation unit identity: either a project directory root or a standalone buffer URI.
     *
     * @param root       project root directory, or {@code null} for standalone buffers
     * @param standalone standalone document URI, or {@code null} for project units
     */
    record Unit(Path root, String standalone) {
        /**
         * Loads and checks the unit with the given in-memory file contents.
         *
         * @param texts file contents keyed by project-relative path or standalone URI
         * @return checked source snapshot
         * @throws IOException if project files cannot be read
         */
        Sources.Snapshot load(Map<String, String> texts) throws IOException {
            if (root == null) return Sources.Snapshot.standalone(texts);
            return Sources.loadProject(root, texts);
        }
    }

    /**
     * An open editor buffer tracked by the workspace.
     *
     * @param uri     client document URI
     * @param unit    owning compilation unit
     * @param file    project-relative path or standalone URI
     * @param text    current buffer text
     * @param version latest document version
     */
    record Document(String uri, Unit unit, String file, String text, int version) {}

    /**
     * Zero-based LSP range.
     *
     * @param start inclusive start position
     * @param end   exclusive end position
     */
    record Range(Position start, Position end) {
        /**
         * Creates an LSP range from a compiler {@link Span}.
         *
         * @param span source span to convert
         */
        Range(Span span) { this(span.start(), span.end()); }
    }

    /**
     * LSP location pairing a document URI with a range.
     *
     * @param uri   target document URI
     * @param range span within the document
     */
    record Location(String uri, Range range) {}

    /**
     * Diagnostic related-information entry linking to a declaration site.
     *
     * @param location related declaration location
     * @param message  explanation for the related site
     */
    record RelatedInformation(Location location, String message) {}

    /**
     * LSP diagnostic entry published for an open or referenced document.
     *
     * @param range              offending source range
     * @param severity           LSP severity code ({@code 1} error, {@code 2} warning)
     * @param code               diagnostic code
     * @param message            human-readable message
     * @param source             diagnostic source tag ({@code "jingle"})
     * @param relatedInformation optional related locations
     */
    record Diagnostic(Range range, int severity, String code, String message, String source,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<RelatedInformation> relatedInformation) {}

    /**
     * Batch of diagnostics to emit via {@code textDocument/publishDiagnostics}.
     *
     * @param uri         target document URI
     * @param version     open document version, or {@code null} when cleared or unopened
     * @param diagnostics diagnostics for {@code uri}
     */
    record Publication(String uri, Integer version, List<Diagnostic> diagnostics) {}

    private boolean relatedInformation;
    private final List<Path> roots = new ArrayList<>();
    private final Map<String, Document> documents = new LinkedHashMap<>();
    private final Map<Unit, Snapshot> snapshots = new LinkedHashMap<>();

    /**
     * Configures workspace folder roots and client diagnostic capabilities from {@code initialize} params.
     *
     * @param params LSP {@code initialize} request parameters
     */
    void initialize(JsonNode params) {
        relatedInformation = params.at("/capabilities/textDocument/publishDiagnostics/relatedInformation").asBoolean();
        for (var folder : params.path("workspaceFolders")) path(folder.path("uri").asText()).ifPresent(roots::add);
        if (roots.isEmpty()) path(params.path("rootUri").asText()).ifPresent(roots::add);
        roots.sort(Comparator.comparingInt(Path::getNameCount).reversed());
    }

    /**
     * Converts a local {@code file:} URI (without authority) into a normalized {@link Path}.
     *
     * @param uri document or workspace folder URI string
     * @return normalized local path, or empty for opaque/non-file URIs
     */
    private static Optional<Path> path(String uri) {
        try {
            var parsed = URI.create(uri);
            if ("file".equalsIgnoreCase(parsed.getScheme()) && parsed.getAuthority() == null) {
                return Optional.of(Path.of(parsed).normalize());
            }
        } catch (IllegalArgumentException ignored) {
            // Opaque editor identifiers are buffer-only.
        }
        return Optional.empty();
    }

    /**
     * Creates a {@link Document} binding {@code uri} to its deepest matching workspace project root,
     * or to a standalone compilation unit when outside all roots.
     *
     * @param uri     client document URI
     * @param text    initial buffer contents
     * @param version initial document version
     * @return constructed {@link Document}
     */
    private Document open(String uri, String text, int version) {
        var file = path(uri);
        if (file.isPresent() && file.get().toString().endsWith(".jgl")) {
            for (Path root : roots) {
                var project = Sources.projectRoot(root, file.get());
                if (project.isPresent()) {
                    String key = project.get().relativize(file.get()).toString().replace(java.io.File.separatorChar, '/');
                    if (Sources.relativeSource(key)) return new Document(uri, new Unit(project.get(), null), key, text, version);
                }
            }
        }
        return new Document(uri, new Unit(null, uri), uri, text, version);
    }

    /**
     * Returns the open document for {@code uri}, or {@code null} if not open.
     *
     * @param uri client document URI
     * @return open document or {@code null}
     */
    Document document(String uri) { return documents.get(uri); }

    /**
     * Returns the latest analysis snapshot for {@code document}'s compilation unit.
     *
     * @param document open document
     * @return unit snapshot
     */
    Snapshot snapshot(Document document) { return snapshots.get(document.unit()); }

    /**
     * Returns all active unit snapshots in the workspace.
     *
     * @return immutable list of unit snapshots
     */
    List<Snapshot> snapshots() { return List.copyOf(snapshots.values()); }

    /**
     * Applies an LSP document or file-watcher notification and returns updated diagnostic publications.
     *
     * @param method LSP notification method name
     * @param params notification parameters
     * @return diagnostic notifications to publish to the client
     */
    List<Publication> update(String method, JsonNode params) {
        if (method.equals("workspace/didChangeWatchedFiles")) {
            var publications = new ArrayList<Publication>();
            for (Unit unit : List.copyOf(snapshots.keySet())) {
                if (unit.root() != null) publications.addAll(refresh(unit));
            }
            return publications;
        }
        var descriptor = params.path("textDocument");
        String uri = descriptor.path("uri").asText("");
        if (uri.isEmpty()) return List.of();
        Document before = documents.get(uri);
        int version = descriptor.path("version").asInt(before == null ? 0 : before.version() + 1);
        switch (method) {
            case "textDocument/didOpen" -> {
                if (!descriptor.path("text").isTextual() || before != null) return List.of();
                Document document = open(uri, descriptor.path("text").textValue(), version);
                documents.put(uri, document);
                return refresh(document.unit());
            }
            case "textDocument/didChange" -> {
                if (before == null || version <= before.version()) return List.of();
                JsonNode changes = params.path("contentChanges");
                if (!changes.isArray() || changes.isEmpty()) return List.of();
                for (var change : changes) {
                    if (change.has("range") || !change.path("text").isTextual()) return List.of();
                }
                String text = changes.get(changes.size() - 1).get("text").textValue();
                documents.put(uri, new Document(uri, before.unit(), before.file(), text, version));
            }
            case "textDocument/didClose" -> documents.remove(uri);
            case "textDocument/didSave" -> { /* Re-read closed siblings. Open buffers remain authoritative. */ }
            default -> { return List.of(); }
        }
        return before == null ? List.of() : refresh(before.unit());
    }

    /**
     * Re-checks {@code unit} against its current open buffers, clears diagnostics that are no longer
     * present, and returns all {@link Publication} notifications to emit.
     *
     * @param unit compilation unit to refresh
     * @return immutable list of diagnostic publications
     */
    private List<Publication> refresh(Unit unit) {
        var open = new LinkedHashMap<String, Document>();
        for (var doc : documents.values()) {
            if (doc.unit().equals(unit)) open.put(doc.file(), doc);
        }
        Snapshot old = snapshots.remove(unit);
        var publications = new LinkedHashMap<String, Publication>();
        if (old != null) {
            for (var uri : old.diagnostics.keySet()) {
                publications.put(uri, new Publication(uri, null, List.of()));
            }
        }
        if (!open.isEmpty()) {
            var snapshot = new Snapshot(unit, open, relatedInformation);
            snapshots.put(unit, snapshot);
            snapshot.diagnostics.forEach((uri, problems) -> {
                var doc = documents.get(uri);
                publications.put(uri, new Publication(uri, doc == null ? null : doc.version(), problems));
            });
        }
        return List.copyOf(publications.values());
    }

    /**
     * Immutable check and static-analysis snapshot for a single compilation {@link Unit}.
     */
    static final class Snapshot {
        private final Map<String, List<Diagnostic>> diagnostics = new LinkedHashMap<>();
        private final Map<String, Document> open;
        final Unit unit;
        Map<String, String> texts;
        Sources.Snapshot checked;
        StaticAnalysis analysis;
        SemanticTools tools;
        List<SourceError> errors = List.of();

        /**
         * Checks the open documents in {@code unit} and populates diagnostics, warnings, and semantic tools.
         *
         * @param unit               compilation unit to check
         * @param open               currently open buffers belonging to {@code unit}
         * @param relatedInformation whether the client supports diagnostic related information
         */
        Snapshot(Unit unit, Map<String, Document> open, boolean relatedInformation) {
            this.unit = unit;
            this.open = open;
            var buffers = new HashMap<String, String>();
            open.forEach((file, document) -> {
                buffers.put(file, document.text());
                diagnostics.put(document.uri(), new ArrayList<>());
            });
            texts = Map.copyOf(buffers);
            try {
                checked = unit.load(buffers);
                texts = checked.texts();
                analysis = new StaticAnalysis(checked.program());
                tools = new SemanticTools(analysis);
                for (var warning : analysis.warnings()) {
                    add(warning.at().file(), new Range(warning.at()), 2, warning.code(), warning.message(), List.of());
                }
            } catch (SourceError failure) {
                errors = failure.failures();
                if (failure.linkedModel() != null) {
                    analysis = new StaticAnalysis(failure.linkedModel());
                    tools = new SemanticTools(analysis);
                }
                for (var error : errors) {
                    String message = StaticAnalysis.message(error);
                    String file = error.file();
                    if (!open.containsKey(file) && !file.endsWith(".jgl")) {
                        message = file + ": " + message;
                        file = open.keySet().iterator().next();
                    }
                    List<RelatedInformation> related = List.of();
                    if (relatedInformation && error.field() != null) {
                        var field = error.field();
                        var at = field.declaration();
                        var location = new Location(uri(at.file()), new Range(at));
                        String name = field.expected() == null ? field.type() : field.type() + "." + field.name();
                        related = List.of(new RelatedInformation(location, name + " is declared here."));
                        message = error.getMessage();
                    }
                    add(file, errorRange(error), 1, error.diagnostic().code(), message, related);
                }
            } catch (IOException failure) {
                var start = new Position(0, 0);
                add(open.keySet().iterator().next(), new Range(start, start), 1, "IO",
                        "Cannot read the Jingle project. " + failure.getMessage(), List.of());
            }
        }

        /**
         * Returns importable declarations for {@code file}, incorporating unsaved open buffers even
         * when the project currently has check errors.
         *
         * @param file project-relative file path
         * @return list of import candidates, or empty for standalone units or unreadable roots
         */
        List<Importables.Candidate> importables(String file) {
            if (unit.root() == null) return List.of();
            var buffers = new HashMap<String, String>();
            open.forEach((name, document) -> buffers.put(name, document.text()));
            try {
                return Importables.of(Sources.texts(unit.root(), buffers), file);
            } catch (IOException unreadable) {
                return List.of();
            }
        }

        /**
         * Converts a one-based {@link SourceError} diagnostic span to a zero-based LSP {@link Range}.
         *
         * @param error source error diagnostic
         * @return zero-based LSP range
         */
        static Range errorRange(SourceError error) {
            var diagnostic = error.diagnostic();
            int line = diagnostic.line() - 1;
            int col = diagnostic.column() - 1;
            return new Range(new Position(line, col), new Position(line, col + diagnostic.length()));
        }

        /**
         * Appends a diagnostic entry to the bucket for {@code file}'s resolved document URI.
         *
         * @param file     project-relative file path or standalone URI
         * @param range    zero-based LSP diagnostic range
         * @param severity LSP severity code ({@code 1} error, {@code 2} warning)
         * @param code     diagnostic code
         * @param message  human-readable message
         * @param related  optional related-information entries
         */
        private void add(String file, Range range, int severity, String code, String message,
                         List<RelatedInformation> related) {
            diagnostics.computeIfAbsent(uri(file), ignored -> new ArrayList<>())
                    .add(new Diagnostic(range, severity, code, message, "jingle", related));
        }

        /**
         * Resolves a project-relative file key to its open buffer URI or canonical file URI.
         *
         * @param file project-relative file path or standalone URI
         * @return LSP document URI
         */
        String uri(String file) {
            var doc = open.get(file);
            if (doc != null) return doc.uri();
            return unit.root().resolve(file).toUri().toASCIIString();
        }
    }
}
