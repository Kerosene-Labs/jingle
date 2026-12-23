package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Drives the stdio protocol in-process so every transport branch, notification and semantic tool runs against a real project. */
class LanguageServerFlowTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path EXAMPLES = Path.of("../docs/examples");
    private static final String REPORT = "resources/reports/report.jgl";
    private static final String SUMMARY = "resources/reports/types/summary.jgl";
    private static final String LABELS = "resources/reports/lib/labels.jgl";

    private static final String BODY = """
            web resource Report
                endpoint GET "/{name}" returns Summary
                    allow public
                    accepts name as Text from path
                    return {"label": label(name)} with 200
            """;
    private static final String IMPORT_LABEL = "import label from \"./lib/labels\"\n";
    private static final String IMPORT_SUMMARY = "import Summary from \"./types/summary\"\n";

    /**
     * Copies the catalog example project into {@code root}.
     *
     * @param root destination directory for the temporary workspace
     * @throws IOException if walking or copying files fails
     */
    private static void copyCatalog(Path root) throws IOException {
        Path example = EXAMPLES.resolve("catalog");
        try (var paths = Files.walk(example)) {
            for (var path : paths.toList()) Files.copy(path, root.resolve(example.relativize(path)));
        }
    }

    /**
     * Encodes a single JSON-RPC frame with a {@code Content-Length} header into {@code frames}.
     *
     * @param frames buffer accumulating encoded LSP frames
     * @param id optional request id, or {@code null} for a notification
     * @param method JSON-RPC method name
     * @param params request or notification payload
     * @throws IOException if serialization or writing fails
     */
    private static void send(ByteArrayOutputStream frames, Object id, String method, Object params) throws IOException {
        var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        if (id != null) {
            message.set("id", JSON.valueToTree(id));
        }
        message.set("params", JSON.valueToTree(params));
        var bytes = JSON.writeValueAsBytes(message);
        frames.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        frames.write(bytes);
    }

    /**
     * Wraps the currently buffered frames as an {@link InputStream} for a single {@link LanguageServer#listen} call.
     *
     * @param frames encoded frame buffer
     * @return input stream positioned at the start of {@code frames}
     * @throws IOException if creating the stream fails
     */
    private static InputStream channel(ByteArrayOutputStream frames) throws IOException {
        return new ByteArrayInputStream(frames.toByteArray());
    }

    /**
     * Parses any new {@code Content-Length}-framed JSON messages appended to {@code text} since cursor {@code at[0]} and advances {@code at[0]}.
     *
     * @param text cumulative UTF-8 output written by the server
     * @param at single-element cursor holding the last parsed byte/character offset
     * @return newly parsed JSON-RPC messages
     * @throws com.fasterxml.jackson.core.JsonProcessingException if a frame body is invalid JSON
     */
    private static List<JsonNode> parse(String text, int[] at) throws com.fasterxml.jackson.core.JsonProcessingException {
        var results = new ArrayList<JsonNode>();
        int cursor = at[0];
        while (true) {
            cursor = text.indexOf("Content-Length: ", cursor);
            if (cursor < 0) break;
            var separator = text.indexOf("\r\n\r\n", cursor);
            var size = Integer.parseInt(text.substring(cursor + "Content-Length: ".length(), separator).strip());
            var start = separator + 4;
            results.add(JSON.readTree(text.substring(start, start + size)));
            cursor = start + size;
        }
        at[0] = text.length();
        return results;
    }

    /**
     * Drives an end-to-end LSP session covering initialization, duplicate-init rejection, document sync, hover, definition,
     * references, symbols, error validation, call hierarchy, signature help, cross-file diagnostics, rename blocking/execution,
     * quickfixes, completions, import quickfixes, watched-file refreshes, malformed frames, and graceful shutdown.
     *
     * @param temp temporary directory hosting the copied catalog project
     * @throws Exception if workspace setup or protocol processing fails
     */
    @Test
    void servesEverySemanticToolOverTheStioLifecycle(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("work");
        copyCatalog(root);
        var reportText = Files.readString(root.resolve(REPORT));
        var summaryText = Files.readString(root.resolve(SUMMARY));
        String reportUri = root.resolve(REPORT).toUri().toASCIIString();
        String summaryUri = root.resolve(SUMMARY).toUri().toASCIIString();
        String labelsUri = root.resolve(LABELS).toUri().toASCIIString();

        var server = new LanguageServer(JSON);
        var sink = new ByteArrayOutputStream();
        var at = new int[]{0};

        var target = Map.of("uri", reportUri);
        var call = Map.of("textDocument", target, "position", Map.of("line", 7, "character", 26));
        var field = Map.of("line", 7, "character", 17);

        var frames = new ByteArrayOutputStream();
        send(frames, 1, "initialize", Map.of("workspaceFolders", List.of(Map.of("uri", root.toUri().toASCIIString())),
                "capabilities", Map.of("textDocument", Map.of("publishDiagnostics", Map.of("relatedInformation", true)))));
        assertEquals(1, server.listen(channel(frames), sink));
        var capabilities = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/result/capabilities");
        assertTrue(capabilities.path("renameProvider").path("prepareProvider").asBoolean());
        assertEquals(1, capabilities.at("/textDocumentSync/change").asInt());

        frames.reset();
        send(frames, null, "initialized", Map.of());
        server.listen(channel(frames), sink);
        assertTrue(parse(sink.toString(StandardCharsets.UTF_8), at).isEmpty());

        // A second initialize after one is in flight is a server-state error, not a new session.
        frames.reset();
        send(frames, 2, "initialize", Map.of());
        server.listen(channel(frames), sink);
        assertEquals(-32600, parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/error/code").intValue());

        frames.reset();
        send(frames, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                "uri", reportUri, "version", 1, "languageId", "jingle", "text", reportText)));
        server.listen(channel(frames), sink);
        var opened = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals(1, opened.size());
        assertEquals(0, opened.get(0).at("/params/diagnostics").size());

        // Hover, definition, references and rename resolve against the checked cross-file index.
        for (var step : List.of("hover", "definition")) {
            frames.reset();
            send(frames, step, "textDocument/" + step, call);
            server.listen(channel(frames), sink);
            var result = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
            if (step.equals("hover")) {
                assertTrue(result.at("/contents/value").asText().contains("function label(name as Text)"));
            } else {
                assertEquals(labelsUri, result.path("uri").asText());
            }
        }
        frames.reset();
        send(frames, "refs", "textDocument/references", Map.of("textDocument", target, "position",
                call.get("position"), "context", Map.of("includeDeclaration", true)));
        server.listen(channel(frames), sink);
        var uses = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals(3, uses.size());
        assertEquals(labelsUri, uses.at("/0/uri").asText());
        assertEquals(reportUri, uses.at("/1/uri").asText());
        assertEquals(0, uses.at("/1/range/start/line").asInt(), "The import comes before the call");

        frames.reset();
        send(frames, "symbol", "workspace/symbol", Map.of("query", "label"));
        server.listen(channel(frames), sink);
        var symbols = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals(2, symbols.size());
        assertEquals("label", symbols.at("/0/name").asText());

        // Malformed parameters are rejected without touching the index.
        frames.reset();
        send(frames, "bad-query", "workspace/symbol", Map.of("query", 7));
        send(frames, "not-open", "textDocument/definition", Map.of("textDocument", Map.of("uri", "untitled:absent.jgl")));
        send(frames, "bad-position", "textDocument/definition", Map.of("textDocument", target,
                "position", Map.of("line", -1, "character", 0)));
        send(frames, "unsupported", "textDocument/unknownMethod", target);
        server.listen(channel(frames), sink);
        var errors = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals(4, errors.size());
        assertEquals(-32602, errors.get(0).at("/error/code").intValue());
        assertEquals(-32602, errors.get(1).at("/error/code").intValue());
        assertEquals(-32602, errors.get(2).at("/error/code").intValue());
        assertEquals(-32602, errors.get(3).at("/error/code").intValue());

        // Call hierarchy walks the endpoint through the helper function and back.
        frames.reset();
        send(frames, "prepare-hierarchy", "textDocument/prepareCallHierarchy", call);
        server.listen(channel(frames), sink);
        var item = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/result/0");
        assertEquals("label", item.path("name").asText());
        frames.reset();
        send(frames, "incoming", "callHierarchy/incomingCalls", Map.of("item", item));
        send(frames, "outgoing", "callHierarchy/outgoingCalls", Map.of("item", item));
        server.listen(channel(frames), sink);
        var calls = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals("GET /reports/{name}", calls.get(0).at("/result/0/from/name").asText());
        assertEquals(0, calls.get(1).at("/result").size(), "label calls nothing");

        frames.reset();
        send(frames, "outline", "textDocument/documentSymbol", target);
        server.listen(channel(frames), sink);
        var outline = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals(0, outline.size(), "The endpoint and its resource are not symbols of the file");

        frames.reset();
        send(frames, "help", "textDocument/signatureHelp", Map.of("textDocument", target,
                "position", Map.of("line", 7, "character", 31)));
        server.listen(channel(frames), sink);
        var help = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals("function label(name as Text) returns Text", help.at("/signatures/0/label").asText());
        assertEquals(0, help.path("activeParameter").intValue());

        // Unsaved cross-file edits republish diagnostics for both files and invalidate the rename preview.
        frames.reset();
        send(frames, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                "uri", summaryUri, "version", 1, "languageId", "jingle", "text",
                summaryText.replace("has label as Text", "has label as Number"))));
        server.listen(channel(frames), sink);
        var mismatch = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals(2, mismatch.size());
        assertEquals("JGL204", mismatch.get(0).at("/params/diagnostics/0/code").asText());
        assertEquals(summaryUri, mismatch.get(0).at("/params/diagnostics/0/relatedInformation/0/location/uri").asText());
        assertEquals(summaryUri, mismatch.get(1).at("/params/uri").asText());
        frames.reset();
        send(frames, "stale", "textDocument/definition", Map.of("textDocument", target, "position", field));
        server.listen(channel(frames), sink);
        assertEquals(summaryUri, parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/result/uri").asText());
        frames.reset();
        send(frames, "no-prepare", "textDocument/prepareRename", call);
        send(frames, "no-rename", "textDocument/rename", Map.of("textDocument", target, "position",
                call.get("position"), "newName", "caption"));
        server.listen(channel(frames), sink);
        var blocked = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertTrue(blocked.get(0).path("result").isNull());
        assertTrue(blocked.get(1).path("result").isNull(), "An unchecked project cannot rename");

        // Closing the buffer drops it and republishes clean diagnostics for the rest.
        frames.reset();
        send(frames, null, "textDocument/didClose", Map.of("textDocument", Map.of("uri", summaryUri)));
        server.listen(channel(frames), sink);
        assertEquals(2, parse(sink.toString(StandardCharsets.UTF_8), at).size());
        frames.reset();
        send(frames, "still-checked", "textDocument/definition", call);
        server.listen(channel(frames), sink);
        assertEquals(labelsUri, parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/result/uri").asText());

        // A rename preview on the checked project edits both the call and its definition.
        frames.reset();
        send(frames, "rename", "textDocument/rename", Map.of("textDocument", target, "position", field,
                "newName", "caption"));
        server.listen(channel(frames), sink);
        var changes = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/result/changes");
        assertEquals(2, changes.size());
        assertEquals("caption", changes.path(summaryUri).at("/0/newText").asText());
        assertEquals(17, changes.path(reportUri).at("/0/range/start/character").asInt());

        // An unresolved body publishes a diagnostic and stale lookups return nothing.
        frames.reset();
        send(frames, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", reportUri, "version", 2),
                "contentChanges", List.of(Map.of("text", reportText.replace("label(name)", "label(nmae)")))));
        server.listen(channel(frames), sink);
        var published = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals("JGL108", published.get(0).at("/params/diagnostics/0/code").asText());
        frames.reset();
        send(frames, "no-stale", "textDocument/definition", call);
        server.listen(channel(frames), sink);
        assertTrue(parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result").isNull());

        // The quickfix replaces the unresolved name with the checker's suggestion.
        frames.reset();
        send(frames, "fix", "textDocument/codeAction", Map.of("textDocument", target,
                "range", published.get(0).at("/params/diagnostics/0/range"), "context", Map.of()));
        server.listen(channel(frames), sink);
        assertEquals("name", parse(sink.toString(StandardCharsets.UTF_8), at).get(0)
                .at("/result/0/edit/changes").path(reportUri).at("/0/newText").asText());

        frames.reset();
        send(frames, "completion", "textDocument/completion", Map.of("textDocument", target,
                "position", Map.of("line", 7, "character", 34)));
        server.listen(channel(frames), sink);
        assertTrue(parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result").toString()
                .contains("\"name\""));

        // Import completions and the import quickfixes need the project's importable names.
        frames.reset();
        send(frames, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", reportUri, "version", 4),
                "contentChanges", List.of(Map.of("text", "import la"))));
        server.listen(channel(frames), sink);
        parse(sink.toString(StandardCharsets.UTF_8), at);
        frames.reset();
        send(frames, "import-names", "textDocument/completion", Map.of("textDocument", target,
                "position", Map.of("line", 0, "character", 9)));
        server.listen(channel(frames), sink);
        var names = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals(List.of("Status", "Summary", "java", "label"),
                names.findValuesAsText("label").stream().sorted().toList());
        frames.reset();
        send(frames, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", reportUri, "version", 5),
                "contentChanges", List.of(Map.of("text", BODY))));
        server.listen(channel(frames), sink);
        var missing = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals("JGL203", missing.get(0).at("/params/diagnostics/0/code").asText());
        frames.reset();
        send(frames, "fix-import", "textDocument/codeAction", Map.of("textDocument", target,
                "range", missing.get(0).at("/params/diagnostics/0/range"), "context", Map.of()));
        server.listen(channel(frames), sink);
        var importFix = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals("Import 'Summary' from './types/summary'", importFix.at("/0/title").asText());
        assertEquals(IMPORT_SUMMARY + "\n", importFix.at("/0/edit/changes").path(reportUri).at("/0/newText").asText(),
                "The inserted import keeps the blank separator");

        // Completions after an unfinished keyword come from the language itself.
        frames.reset();
        send(frames, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", reportUri, "version", 6),
                "contentChanges", List.of(Map.of("text", "web "))));
        server.listen(channel(frames), sink);
        parse(sink.toString(StandardCharsets.UTF_8), at);
        frames.reset();
        send(frames, "web-prefix", "textDocument/completion", Map.of("textDocument", target,
                "position", Map.of("line", 0, "character", 4)));
        server.listen(channel(frames), sink);
        var afterWeb = parse(sink.toString(StandardCharsets.UTF_8), at).get(0).path("result");
        assertEquals(1, afterWeb.size());
        assertEquals("resource", afterWeb.at("/0/label").asText());

        // didSave re-reads closed siblings; watched-file changes refresh every project unit.
        frames.reset();
        send(frames, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", reportUri, "version", 7),
                "contentChanges", List.of(Map.of("text", reportText))));
        server.listen(channel(frames), sink);
        parse(sink.toString(StandardCharsets.UTF_8), at);
        frames.reset();
        send(frames, null, "textDocument/didSave", Map.of("textDocument", Map.of("uri", reportUri)));
        server.listen(channel(frames), sink);
        parse(sink.toString(StandardCharsets.UTF_8), at);
        frames.reset();
        send(frames, null, "workspace/didChangeWatchedFiles", Map.of("changed", List.of()));
        server.listen(channel(frames), sink);
        var refreshed = parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals(reportUri, refreshed.get(0).at("/params/uri").asText());
        assertEquals(0, refreshed.get(0).at("/params/diagnostics").size());

        // Malformed frames and truncated bodies answer or end the stream without losing state.
        frames.reset();
        frames.write("Content-Length: 4\r\n\r\n{bad".getBytes(StandardCharsets.US_ASCII));
        server.listen(channel(frames), sink);
        assertEquals(-32700, parse(sink.toString(StandardCharsets.UTF_8), at).get(0).at("/error/code").intValue());

        frames.reset();
        send(frames, "shutdown", "shutdown", null);
        send(frames, null, "exit", null);
        assertEquals(0, server.listen(channel(frames), sink));
        parse(sink.toString(StandardCharsets.UTF_8), at);
        assertEquals(reportText, Files.readString(root.resolve(REPORT)), "The server only answers, it never writes");
    }
}
