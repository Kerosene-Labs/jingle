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

/** A project snapshot combines all open buffers with files discovered beneath an initialized workspace. */
final class Workspace {
    record Unit(Path root, String standalone) {
        Sources.Snapshot load(Map<String, String> texts) throws IOException {
            if (root == null) return Sources.Snapshot.standalone(texts);
            return Sources.loadProject(root, texts);
        }
    }

    record Document(String uri, Unit unit, String file, String text, int version) {}
    record Range(Position start, Position end) {
        Range(Span span) { this(span.start(), span.end()); }
    }
    record Location(String uri, Range range) {}
    record RelatedInformation(Location location, String message) {}
    record Diagnostic(Range range, int severity, String code, String message, String source,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<RelatedInformation> relatedInformation) {}
    record Publication(String uri, Integer version, List<Diagnostic> diagnostics) {}

    private boolean relatedInformation;
    private final List<Path> roots = new ArrayList<>();
    private final Map<String, Document> documents = new LinkedHashMap<>();
    private final Map<Unit, Snapshot> snapshots = new LinkedHashMap<>();

    void initialize(JsonNode params) {
        relatedInformation = params.at("/capabilities/textDocument/publishDiagnostics/relatedInformation").asBoolean();
        for (var folder : params.path("workspaceFolders")) path(folder.path("uri").asText()).ifPresent(roots::add);
        if (roots.isEmpty()) path(params.path("rootUri").asText()).ifPresent(roots::add);
        roots.sort(Comparator.comparingInt(Path::getNameCount).reversed());
    }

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

    Document document(String uri) { return documents.get(uri); }
    Snapshot snapshot(Document document) { return snapshots.get(document.unit()); }
    List<Snapshot> snapshots() { return List.copyOf(snapshots.values()); }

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

    static final class Snapshot {
        private final Map<String, List<Diagnostic>> diagnostics = new LinkedHashMap<>();
        private final Map<String, Document> open;
        final Unit unit;
        Map<String, String> texts;
        Sources.Snapshot checked;
        StaticAnalysis analysis;
        SemanticTools tools;
        List<SourceError> errors = List.of();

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

        /** Names this file could import, including from unsaved files and while the project can't be checked. */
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

        static Range errorRange(SourceError error) {
            var diagnostic = error.diagnostic();
            int line = diagnostic.line() - 1;
            int col = diagnostic.column() - 1;
            return new Range(new Position(line, col), new Position(line, col + diagnostic.length()));
        }

        private void add(String file, Range range, int severity, String code, String message,
                         List<RelatedInformation> related) {
            diagnostics.computeIfAbsent(uri(file), ignored -> new ArrayList<>())
                    .add(new Diagnostic(range, severity, code, message, "jingle", related));
        }

        String uri(String file) {
            var doc = open.get(file);
            if (doc != null) return doc.uri();
            return unit.root().resolve(file).toUri().toASCIIString();
        }
    }
}
