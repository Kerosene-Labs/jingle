package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.databind.JsonNode;
import com.kerosenelabs.jingle.Lexer;
import com.kerosenelabs.jingle.SemanticModel.*;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.analysis.Importables;
import com.kerosenelabs.jingle.analysis.Rename;
import com.kerosenelabs.jingle.analysis.SemanticTools;
import com.kerosenelabs.jingle.analysis.StaticAnalysis;
import com.kerosenelabs.jingle.formatter.Formatter;
import com.kerosenelabs.jingle.lsp.Workspace.Document;
import com.kerosenelabs.jingle.lsp.Workspace.Location;
import com.kerosenelabs.jingle.lsp.Workspace.Range;
import com.kerosenelabs.jingle.lsp.Workspace.Snapshot;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Translate LSP positions, edits and symbol kinds at the protocol boundary. */
final class TextDocumentService {
    private static final List<String> LEGEND = List.of("keyword", "type", "string", "number",
            "comment", "variable", "operator", "enumMember", "function", "parameter", "property", "class");
    /** An import line up to its closing quote. Groups are the name, the path so far and the quote if present. */
    private static final Pattern IMPORT = Pattern.compile("import[ \\t]+(\\w+)[ \\t]+from[ \\t]*\"([^\"]*)(\"?)");
    private static final Pattern IMPORTED_NAME = Pattern.compile("import[ \\t]+(?!java\\b)(\\w+)");
    private final Document document;
    private final Snapshot snapshot;

    /**
     * Creates a request handler bound to one open {@link Document} and its latest {@link Snapshot}.
     *
     * @param document target open document
     * @param snapshot workspace analysis snapshot containing {@code document}
     */
    TextDocumentService(Document document, Snapshot snapshot) {
        this.document = document;
        this.snapshot = snapshot;
    }

    /**
     * Returns the LSP {@code ServerCapabilities} map advertised during initialization.
     *
     * @return LSP server capabilities descriptor
     */
    static Map<String, Object> capabilities() {
        var capabilities = new LinkedHashMap<String, Object>();
        capabilities.put("textDocumentSync", Map.of("openClose", true, "change", 1, "save", true));
        capabilities.put("semanticTokensProvider", Map.of("full", true, "legend",
                Map.of("tokenTypes", LEGEND, "tokenModifiers", List.of())));
        capabilities.put("completionProvider", Map.of("triggerCharacters", List.of(" ", "/", ".")));
        capabilities.put("signatureHelpProvider", Map.of("triggerCharacters", List.of("(", ",")));
        capabilities.put("workspaceSymbolProvider", true);
        capabilities.put("hoverProvider", true);
        capabilities.put("definitionProvider", true);
        capabilities.put("referencesProvider", true);
        capabilities.put("documentSymbolProvider", true);
        capabilities.put("renameProvider", Map.of("prepareProvider", true));
        capabilities.put("codeActionProvider", true);
        capabilities.put("callHierarchyProvider", true);
        capabilities.put("documentFormattingProvider", true);
        capabilities.put("documentRangeFormattingProvider", true);
        capabilities.put("codeLensProvider", Map.of("resolveProvider", false));
        capabilities.put("inlayHintProvider", true);
        capabilities.put("foldingRangeProvider", true);
        capabilities.put("documentLinkProvider", Map.of("resolveProvider", false));
        return capabilities;
    }

    /**
     * Dispatches a single {@code textDocument/*} or {@code callHierarchy/*} LSP request.
     *
     * @param method LSP method name
     * @param params request parameters node
     * @return JSON-serializable LSP response payload, or {@code null} when nothing applies
     */
    Object request(String method, JsonNode params) {
        return switch (method) {
            case "textDocument/semanticTokens/full" -> Map.of("data", highlight());
            case "textDocument/completion" -> completion(position(params.path("position")));
            case "textDocument/signatureHelp" -> signatureHelp(position(params.path("position")));
            case "textDocument/codeAction" -> quickFix(params.path("range"));
            case "textDocument/documentSymbol" -> outline();
            case "textDocument/formatting" -> formatDocument();
            case "textDocument/rangeFormatting" -> formatRange(params.path("range"));
            case "textDocument/codeLens" -> codeLenses();
            case "textDocument/inlayHint" -> inlayHints(params.path("range"));
            case "textDocument/foldingRange" -> foldingRanges();
            case "textDocument/documentLink" -> documentLinks();
            case "callHierarchy/incomingCalls", "callHierarchy/outgoingCalls" ->
                    hierarchy(params.path("item"), method.equals("callHierarchy/incomingCalls"));
            case "textDocument/hover", "textDocument/definition", "textDocument/references",
                 "textDocument/rename", "textDocument/prepareRename", "textDocument/prepareCallHierarchy" ->
                    at(method, params, position(params.path("position")));
            default -> throw new UnsupportedOperationException();
        };
    }

    private List<Map<String, Object>> formatDocument() {
        String original = document.text();
        String formatted = Formatter.format(original);
        if (original.equals(formatted)) return List.of();
        int line = 0;
        int col = 0;
        for (int i = 0; i < original.length(); i++) {
            char c = original.charAt(i);
            if (c == '\n') { line++; col = 0; }
            else col++;
        }
        var range = Map.of(
                "start", Map.of("line", 0, "character", 0),
                "end", Map.of("line", line, "character", col));
        return List.of(Map.of("range", range, "newText", formatted));
    }

    private List<Map<String, Object>> formatRange(JsonNode range) {
        String[] lines = document.text().split("\n", -1);
        int startLine = Math.max(0, range.path("start").path("line").asInt(0));
        int endLine = Math.min(lines.length - 1, range.path("end").path("line").asInt(lines.length - 1));
        if (startLine > endLine) return List.of();
        var slice = new StringBuilder();
        for (int i = startLine; i <= endLine; i++) {
            if (i > startLine) slice.append('\n');
            slice.append(lines[i]);
        }
        String original = slice.toString();
        String formatted = Formatter.format(original);
        if (formatted.endsWith("\n") && !original.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        if (original.equals(formatted)) return List.of();
        return List.of(Map.of("range", Map.of(
                "start", Map.of("line", startLine, "character", 0),
                "end", Map.of("line", endLine, "character", lines[endLine].length())),
                "newText", formatted));
    }

    private List<Map<String, Object>> codeLenses() {
        var lenses = new ArrayList<Map<String, Object>>();
        if (snapshot.checked == null) return lenses;
        var program = snapshot.checked.program();
        var inspection = com.kerosenelabs.jingle.Inspection.of(program);
        for (var route : inspection.routes()) {
            if (!document.file().equals(route.source().file())) continue;
            int line = Math.max(0, route.source().line() - 1);
            lenses.add(Map.of(
                    "range", Map.of(
                            "start", Map.of("line", line, "character", 0),
                            "end", Map.of("line", line, "character", 0)),
                    "command", Map.of(
                            "title", route.method() + " " + route.path() + " · " + route.access(),
                            "command", "")));
        }
        for (var job : program.jobs()) {
            if (!document.file().equals(job.source().file())) continue;
            int line = Math.max(0, job.source().line() - 1);
            lenses.add(Map.of(
                    "range", Map.of(
                            "start", Map.of("line", line, "character", 0),
                            "end", Map.of("line", line, "character", 0)),
                    "command", Map.of(
                            "title", "cron · " + job.schedule() + " → " + job.target() + "()",
                            "command", "")));
        }
        if (snapshot.analysis != null) {
            var model = snapshot.analysis.model();
            for (var symbol : model.symbols()) {
                if (!document.file().equals(symbol.at().file())) continue;
                if (symbol.kind() != Kind.FUNCTION && symbol.kind() != Kind.TYPE) continue;
                long refCount = model.references().stream()
                        .filter(ref -> symbol.at().equals(ref.target())).count();
                int line = symbol.at().start().line();
                lenses.add(Map.of(
                        "range", Map.of(
                                "start", Map.of("line", line, "character", 0),
                                "end", Map.of("line", line, "character", 0)),
                        "command", Map.of(
                                "title", refCount == 1 ? "1 reference" : refCount + " references",
                                "command", "")));
            }
        }
        return lenses;
    }

    private List<Map<String, Object>> inlayHints(JsonNode range) {
        var hints = new ArrayList<Map<String, Object>>();
        if (snapshot.analysis == null) return hints;
        var model = snapshot.analysis.model();
        int startLine = range.path("start").path("line").asInt(0);
        int endLine = range.path("end").path("line").asInt(Integer.MAX_VALUE);
        var bySpan = new HashMap<Span, Symbol>();
        for (var symbol : model.symbols()) bySpan.put(symbol.at(), symbol);
        for (var call : model.calls()) {
            if (!document.file().equals(call.call().at().file())) continue;
            int callLine = call.call().at().start().line();
            if (callLine < startLine || callLine > endLine) continue;
            for (var arg : call.arguments()) {
                var param = bySpan.get(arg.parameter());
                if (param == null) continue;
                hints.add(Map.of(
                        "position", Map.of("line", arg.expression().start().line(),
                                "character", arg.expression().start().character()),
                        "label", param.name() + ":",
                        "kind", 2,
                        "paddingRight", true));
            }
        }
        return hints;
    }

    private List<Map<String, Object>> foldingRanges() {
        String[] lines = document.text().split("\n", -1);
        var ranges = new ArrayList<Map<String, Object>>();
        var stack = new java.util.ArrayDeque<int[]>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') indent++;
            while (!stack.isEmpty() && indent <= stack.peek()[1]) {
                int[] opened = stack.pop();
                int endLine = i - 1;
                while (endLine > opened[0] && lines[endLine].isBlank()) endLine--;
                if (endLine > opened[0]) {
                    ranges.add(Map.of("startLine", opened[0], "endLine", endLine, "kind", "region"));
                }
            }
            stack.push(new int[]{i, indent});
        }
        while (!stack.isEmpty()) {
            int[] opened = stack.pop();
            int endLine = lines.length - 1;
            while (endLine > opened[0] && lines[endLine].isBlank()) endLine--;
            if (endLine > opened[0]) {
                ranges.add(Map.of("startLine", opened[0], "endLine", endLine, "kind", "region"));
            }
        }
        return ranges;
    }

    private List<Map<String, Object>> documentLinks() {
        var links = new ArrayList<Map<String, Object>>();
        String[] lines = document.text().split("\n", -1);
        var root = snapshot.unit.root();
        if (root == null) return links;
        var normalizedRoot = root.toAbsolutePath().normalize();
        var currentDir = normalizedRoot.resolve(document.file()).normalize().getParent();
        for (int i = 0; i < lines.length; i++) {
            var matcher = IMPORT.matcher(lines[i]);
            if (!matcher.find() || matcher.group(3).isEmpty()) continue;
            String rawPath = matcher.group(2);
            if (rawPath.isBlank() || rawPath.contains("\\") || rawPath.indexOf('\0') >= 0) continue;
            java.nio.file.Path candidate;
            try {
                candidate = (rawPath.startsWith("./") && currentDir != null
                        ? currentDir.resolve(rawPath + ".jgl")
                        : normalizedRoot.resolve(rawPath + ".jgl")).toAbsolutePath().normalize();
            } catch (java.nio.file.InvalidPathException invalid) {
                continue;
            }
            if (isSafeProjectFile(normalizedRoot, candidate)) {
                links.add(Map.of(
                        "range", Map.of(
                                "start", Map.of("line", i, "character", matcher.start(2)),
                                "end", Map.of("line", i, "character", matcher.end(2))),
                        "target", candidate.toUri().toString()));
            }
        }
        return links;
    }

    private static boolean isSafeProjectFile(java.nio.file.Path root, java.nio.file.Path candidate) {
        if (!candidate.startsWith(root) || candidate.equals(root)) return false;
        if (!java.nio.file.Files.isRegularFile(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
        for (var current = candidate; current != null && !current.equals(root); current = current.getParent()) {
            if (java.nio.file.Files.isSymbolicLink(current)) return false;
        }
        return true;
    }

    private static Position position(JsonNode point) {
        var line = point.path("line");
        var column = point.path("character");
        if (!line.isIntegralNumber() || !column.isIntegralNumber() || !line.canConvertToInt()
                || !column.canConvertToInt() || line.intValue() < 0 || column.intValue() < 0) {
            throw new IllegalArgumentException("Expected a non-negative line and character.");
        }
        return new Position(line.intValue(), column.intValue());
    }

    private Object at(String method, JsonNode params, Position point) {
        if (snapshot.tools == null) return null;
        if (snapshot.checked == null && (method.equals("textDocument/prepareRename")
                || method.equals("textDocument/rename"))) return null;
        var selection = snapshot.tools.at(document.file(), point);
        if (selection.isEmpty()) return null;
        var selected = selection.get();
        var symbol = selected.declaration();
        return switch (method) {
            case "textDocument/hover" -> Map.of("range", new Range(selected.site()), "contents",
                    Map.of("kind", "plaintext", "value", snapshot.tools.hover(symbol)));
            case "textDocument/definition" -> location(symbol.at());
            case "textDocument/references" -> snapshot.tools.references(symbol,
                    params.path("context").path("includeDeclaration").asBoolean()).stream().map(this::location).toList();
            case "textDocument/prepareRename" -> Rename.supported(symbol)
                    ? Map.of("range", new Range(selected.site()), "placeholder", symbol.name()) : null;
            case "textDocument/rename" -> workspaceEdit(Rename.preview(snapshot.checked, snapshot.tools, symbol, params.path("newName").asText("")));
            case "textDocument/prepareCallHierarchy" -> switch (symbol.kind()) {
                case FUNCTION, CONSTANT, ENDPOINT -> List.of(item(symbol));
                default -> null;
            };
            default -> throw new UnsupportedOperationException();
        };
    }

    private Location location(Span span) {
        return new Location(snapshot.uri(span.file()), new Range(span));
    }

    private Object signatureHelp(Position point) {
        var help = snapshot.tools == null
                ? SemanticTools.signatureAt(snapshot.errors, document.file(), point)
                : snapshot.tools.signatureAt(document.file(), point);
        if (help.isEmpty()) return null;
        var signature = help.get();
        var parameters = signature.labels().stream().map(label -> Map.of("label", label)).toList();
        var result = new LinkedHashMap<String, Object>();
        result.put("signatures", List.of(Map.of("label", signature.label(), "parameters", parameters)));
        result.put("activeSignature", 0);
        if (signature.activeParameter() >= 0) result.put("activeParameter", signature.activeParameter());
        return result;
    }

    /**
     * Searches all analyzed workspace snapshots for symbols matching {@code query}.
     *
     * @param snapshots active workspace snapshots
     * @param query     case-insensitive substring filter
     * @return list of LSP {@code SymbolInformation} maps
     */
    static List<?> search(List<Snapshot> snapshots, String query) {
        String term = query.toLowerCase(Locale.ROOT);
        var results = new ArrayList<Map<String, Object>>();
        for (var snapshot : snapshots) {
            if (snapshot.analysis == null) continue;
            for (var symbol : snapshot.analysis.model().symbols()) {
                if (symbol.name().toLowerCase(Locale.ROOT).contains(term)) {
                    results.add(symbolInformation(snapshot, symbol));
                }
            }
        }
        return results;
    }

    private static Map<String, Object> symbolInformation(Snapshot snapshot, Symbol symbol) {
        var location = new Location(snapshot.uri(symbol.at().file()), new Range(symbol.at()));
        return Map.of("name", symbol.name(), "kind", symbolKind(symbol.kind()), "location", location);
    }

    private List<?> outline() {
        if (snapshot.tools == null) return List.of();
        return snapshot.analysis.model().symbols().stream().filter(s -> s.at().file().equals(document.file()))
                .map(s -> symbolInformation(snapshot, s))
                .toList();
    }

    private static int symbolKind(Kind kind) {
        return switch (kind) {
            case RESOURCE -> 5;
            case TYPE -> 23;
            case FIELD -> 8;
            case ENDPOINT -> 6;
            case FUNCTION -> 12;
            case CONSTANT -> 14;
            case PAYLOAD, ITERATOR, LOCAL, PARAMETER, INPUT -> 13;
        };
    }

    private Map<String, Object> item(Symbol symbol) {
        return Map.of("name", symbol.name(), "kind", symbolKind(symbol.kind()), "uri", snapshot.uri(symbol.at().file()),
                "range", new Range(symbol.extent()), "selectionRange", new Range(symbol.at()), "data", document.uri());
    }

    private List<?> hierarchy(JsonNode item, boolean incoming) {
        if (snapshot.tools == null) return List.of();
        var start = position(item.at("/selectionRange/start"));
        String uri = item.path("uri").asText();
        var subject = snapshot.analysis.model().symbols().stream()
                .filter(s -> s.at().start().equals(start) && snapshot.uri(s.at().file()).equals(uri)
                        && s.name().equals(item.path("name").asText())).findFirst();
        if (subject.isEmpty()) return List.of();
        var calls = new LinkedHashMap<Span, List<Range>>();
        var sites = incoming ? snapshot.analysis.incomingCalls(subject.get()) : snapshot.analysis.outgoingCalls(subject.get());
        for (var site : sites) {
            var ref = site.call();
            var peer = incoming ? snapshot.analysis.caller(ref) : ref.target();
            calls.computeIfAbsent(peer, ignored -> new ArrayList<>()).add(new Range(ref.at()));
        }
        return calls.entrySet().stream().map(entry -> Map.of(incoming ? "from" : "to",
                item(snapshot.analysis.declaration(entry.getKey())), "fromRanges", entry.getValue())).toList();
    }

    private Map<String, ?> workspaceEdit(List<Rename.Edit> edits) {
        var changes = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var edit : edits) {
            changes.computeIfAbsent(snapshot.uri(edit.at().file()), ignored -> new ArrayList<>())
                    .add(Map.of("range", new Range(edit.at()), "newText", edit.newText()));
        }
        return Map.of("changes", changes);
    }

    private List<?> quickFix(JsonNode range) {
        var start = position(range.path("start"));
        var end = position(range.path("end"));
        var error = snapshot.errors.stream().filter(e -> document.file().equals(e.file())
                && start.compareTo(Snapshot.errorRange(e).end()) <= 0
                && end.compareTo(Snapshot.errorRange(e).start()) >= 0).findFirst().orElse(null);
        if (error == null) return List.of();
        var importFix = importFix(error);
        if (importFix != null) return List.of(importFix);
        String suggestion = StaticAnalysis.suggestion(error);
        if (suggestion == null) return List.of();
        Range problem = Snapshot.errorRange(error);
        var edits = List.of(new Rename.Edit(new Span(document.file(), problem.start(), problem.end()), suggestion));
        var preview = new HashMap<>(snapshot.texts);
        preview.put(document.file(), Rename.apply(document.text(), edits));
        try {
            snapshot.unit.load(preview);
        } catch (SourceError e) {
            var remaining = snapshot.errors.stream().filter(other -> other != error).toList();
            if (e.failures().size() != remaining.size()) return List.of();
            for (int i = 0; i < remaining.size(); i++) {
                var actual = e.failures().get(i);
                var expected = remaining.get(i);
                if (!actual.file().equals(expected.file()) || !actual.diagnostic().equals(expected.diagnostic())) {
                    return List.of();
                }
            }
        } catch (IOException e) {
            return List.of();
        }
        return List.of(action("Replace '" + error.token() + "' with '" + suggestion + "'", edits));
    }

    private Map<String, Object> action(String title, List<Rename.Edit> edits) {
        return Map.of("title", title, "kind", "quickfix", "isPreferred", true, "edit", workspaceEdit(edits));
    }

    /** The checker supplied the exact line. A preview would reject a fix that only reveals the next error. */
    private Map<String, Object> importFix(SourceError error) {
        var edits = new ImportEdits(document.file(), document.text());
        int line = error.diagnostic().line() - 1;
        if (error.diagnostic().code().equals("JGL206")) {
            return action("Remove unused import '" + error.token() + "'", List.of(edits.remove(line)));
        }
        String statement = error.importLine();
        if (statement == null) return null;
        String path = Importables.path(statement);
        if (error.diagnostic().code().equals("JGL205")) {
            return action("Use '" + path + "'", List.of(edits.replace(line, statement)));
        }
        return action("Import '" + error.token() + "' from '" + path + "'", List.of(edits.insert(statement)));
    }

    private List<?> completion(Position point) {
        String line = document.text().lines().skip(point.line()).findFirst().orElse("");
        String typed = line.substring(0, Math.min(line.length(), point.character()));
        String spaced = typed.replace('\t', ' ');
        if (spaced.startsWith("import ") && !spaced.startsWith("import java ")) return completeImport(line, typed, point);
        String prefix = typed.stripLeading();
        if (prefix.matches("persistent\\s+\\w*")) return labels(List.of("resource", "web"), 14);
        if (prefix.matches("persistent\\s+web\\s+\\w*")) return labels(List.of("resource"), 14);
        if (prefix.matches("has\\s+\\w+\\s+as\\s+\\w*")
                && document.text().lines().anyMatch(header -> header.startsWith("persistent "))) {
            return labels(List.of("Text", "Number", "Boolean", "UUID", "Email", "URL", "Timestamp", "Decimal"), 7);
        }
        if (prefix.matches(".*\\b(as|returns|List\\s+of)\\s+\\w*") && !prefix.startsWith("endpoint ")) {
            return labels(List.of("Text", "Number", "Boolean", "Email", "URL", "Timestamp", "Decimal",
                    "List of ", "Optional of ", "Result of "), 7);
        }
        boolean response = prefix.startsWith("endpoint ") && prefix.matches(".*\\breturns\\s+\\w*");
        for (var error : snapshot.errors) {
            if (document.file().equals(error.file()) && Snapshot.errorRange(error).start().line() == point.line()
                    && !error.candidates().isEmpty()) {
                return labels(error.candidates(), response ? 22 : 6);
            }
        }
        if (prefix.matches(".*\\bfrom\\s+\\w*")) return labels(List.of("path", "query", "body"), 14);
        if (prefix.matches(".*\\ballow\\s+\\w*")) return labels(List.of("public", "role "), 14);
        if (prefix.matches("\\s*(?:public\\s+|role\\s+\"[^\"]*\"\\s+)?has\\s+[\\w,\\s]*")
                && inAccessBlock(point.line())) {
            return labels(List.of("all", "create", "find", "list", "update", "replace", "delete"), 14);
        }
        if (prefix.matches("\\s*every\\s+\\w*")) return labels(List.of("15 minutes", "hour", "day at \"09:00\""), 14);
        if (prefix.matches("\\s*web\\s+\\w*")) return labels(List.of("resource"), 14);
        if (snapshot.tools == null) return labels(List.of("resource", "web", "persistent", "access", "endpoint", "function", "accepts",
                "allow", "public", "role", "has", "all", "let", "import", "java", "match", "on", "success", "fails", "for", "each", "in", "add", "to", "if", "else", "return"), 14);
        return snapshot.tools.complete(document.file(), point, response).stream()
                .map(c -> Map.of("label", c.name(), "detail", c.detail(), "kind", switch (c.kind()) {
                    case FUNCTION -> 3;
                    case CONSTANT -> 21;
                    case TYPE -> 22;
                    default -> 6;
                })).toList();
    }

    private boolean inAccessBlock(int line) {
        var lines = document.text().lines().toList();
        if (line < 0 || line >= lines.size()) return false;
        int currentIndent = leadingSpaces(lines.get(line));
        for (int i = line - 1; i >= 0; i--) {
            String text = lines.get(i);
            if (text.isBlank()) continue;
            int indent = leadingSpaces(text);
            if (indent < currentIndent) {
                return text.strip().equals("access");
            }
        }
        return false;
    }

    private static int leadingSpaces(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') i++;
        return i;
    }

    private List<?> completeImport(String line, String typed, Position point) {
        if (typed.matches("import\\s+\\w*")) {
            var imported = new ArrayList<String>();
            var lines = document.text().lines().toList();
            for (int i = 0; i < lines.size(); i++) {
                var other = IMPORTED_NAME.matcher(lines.get(i));
                if (i != point.line() && other.lookingAt()) imported.add(other.group(1));
            }
            var names = new ArrayList<Map<String, Object>>();
            for (var candidate : snapshot.importables(document.file())) {
                if (imported.contains(candidate.name())) continue;
                names.add(Map.of("label", candidate.name(), "detail", candidate.path(), "kind", 18));
            }
            if (!Importables.isTypeFile(document.file())) names.add(Map.of("label", "java", "kind", 14));
            return names;
        }
        var statement = IMPORT.matcher(line);
        if (!statement.lookingAt() || typed.length() < statement.start(2) || typed.length() > statement.end(2)) {
            return List.of();
        }
        // Without a closing quote the string runs on, so replace only the word at the cursor.
        int end = typed.length();
        if (!statement.group(3).isEmpty()) end = statement.end(2);
        else while (end < line.length() && !Character.isWhitespace(line.charAt(end))) end++;
        var range = new Range(new Position(point.line(), statement.start(2)), new Position(point.line(), end));
        var all = snapshot.importables(document.file());
        var named = all.stream().filter(candidate -> candidate.name().equals(statement.group(1))).toList();
        return (named.isEmpty() ? all : named).stream().map(Importables.Candidate::path).distinct()
                .map(path -> Map.of("label", path, "kind", 17, "textEdit", Map.of("range", range, "newText", path)))
                .toList();
    }

    private static List<?> labels(List<String> names, int kind) {
        return names.stream().map(name -> Map.of("label", name, "kind", kind)).toList();
    }

    private List<Integer> highlight() {
        var data = new ArrayList<Integer>();
        var kinds = new HashMap<Position, Kind>();
        if (snapshot.analysis != null) {
            for (var symbol : snapshot.analysis.model().symbols()) {
                if (symbol.at().file().equals(document.file())) kinds.put(symbol.at().start(), symbol.kind());
            }
            for (var ref : snapshot.analysis.model().references()) {
                if (ref.at().file().equals(document.file())) {
                    kinds.put(ref.at().start(), snapshot.analysis.declaration(ref.target()).kind());
                }
            }
        }
        int lastLine = 0;
        int lastColumn = 0;
        for (var token : Lexer.scan(document.text())) {
            Kind kind = kinds.get(new Position(token.line(), token.column()));
            String style = switch (token.kind()) {
                case KEYWORD -> "keyword";
                case TYPE -> "type";
                case STRING -> "string";
                case INTEGER -> "number";
                case COMMENT -> "comment";
                case NAME -> switch (kind) {
                    case FUNCTION -> "function";
                    case PARAMETER, INPUT -> "parameter";
                    case RESOURCE -> "class";
                    case FIELD -> "property";
                    case TYPE -> "type";
                    case null, default -> "variable";
                };
                case SYMBOL -> token.text().equals("+") ? "operator" : null;
                case BOOLEAN -> "enumMember";
                default -> null;
            };
            if (style == null) continue;
            int lines = token.line() - lastLine;
            data.add(lines);
            data.add(lines == 0 ? token.column() - lastColumn : token.column());
            data.add(token.text().length());
            data.add(LEGEND.indexOf(style));
            data.add(0);
            lastLine = token.line();
            lastColumn = token.column();
        }
        return data;
    }
}
