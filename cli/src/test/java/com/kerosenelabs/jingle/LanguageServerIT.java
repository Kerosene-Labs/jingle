package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.kerosenelabs.jingle.CliIT.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** End-to-end stdio integration tests for the packaged {@code jingle lsp} server. */
@Timeout(25)
class LanguageServerIT {
    /**
     * Verifies semantic token highlighting across unsaved edits, diagnostic publishing, unsupported method errors, and clean shutdown over stdio.
     *
     * @throws Exception if running the LSP process or framing messages fails
     */
    @Test
    void highlightsUnsavedEditsAndHonorsTheStdioLifecycle() throws Exception {
        var process = CliIT.command("lsp").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            String uri = "file:///missing/👋.jgl";
            var document = Map.of("uri", uri);
            var target = Map.of("textDocument", document);
            try (var input = process.getOutputStream()) {
                send(input, 1, "initialize", Map.of("capabilities", Map.of()));
                send(input, null, "initialized", Map.of());
                send(input, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                        "uri", uri, "version", 1, "languageId", "jingle", "text", "# hello\r\nlet x as Text be \"👋\" + name")));
                send(input, "tokens", "textDocument/semanticTokens/full", target);
                send(input, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 2),
                        "contentChanges", List.of(Map.of("text", "Text 123 true\n\"unfinished\nfunction f returns Text"))));
                send(input, 3, "textDocument/semanticTokens/full", target);
                send(input, 4, "textDocument/unsupported", target);
                send(input, null, "textDocument/didClose", target);
                send(input, 5, "textDocument/semanticTokens/full", target);
                send(input, 6, "shutdown", null);
                send(input, null, "exit", null);
            }
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            var output = process.getInputStream();
            var capabilities = read(output).path("result").path("capabilities");
            var provider = capabilities.path("semanticTokensProvider");
            assertEquals(1, capabilities.at("/textDocumentSync/change").asInt());
            assertTrue(provider.path("full").asBoolean());
            assertTrue(capabilities.has("completionProvider"));
            assertTrue(capabilities.at("/renameProvider/prepareProvider").asBoolean());
            assertTrue(capabilities.path("definitionProvider").asBoolean());
            var legend = provider.path("legend").path("tokenTypes");
            var problem = read(output);
            assertEquals("textDocument/publishDiagnostics", problem.path("method").asText());
            assertEquals("JGL108", problem.at("/params/diagnostics/0/code").asText());
            assertEquals(24, problem.at("/params/diagnostics/0/range/start/character").asInt());
            var first = read(output);
            assertEquals("tokens", first.path("id").asText());
            assertEquals(List.of("0:0:7:comment", "1:0:3:keyword", "1:4:1:variable", "1:6:2:keyword",
                    "1:9:4:type", "1:14:2:keyword", "1:17:4:string", "1:22:1:operator", "1:24:4:variable"), decode(first, legend));
            assertEquals(2, read(output).at("/params/version").asInt());
            assertEquals(List.of("0:0:4:type", "0:5:3:number", "0:9:4:enumMember", "1:0:11:string",
                            "2:0:8:keyword", "2:9:1:variable", "2:11:7:keyword", "2:19:4:type"),
                    decode(read(output), legend));
            assertEquals(-32601, read(output).path("error").path("code").intValue());
            assertTrue(read(output).at("/params/diagnostics").isEmpty());
            assertEquals(-32602, read(output).path("error").path("code").intValue());
            var shutdown = read(output);
            assertEquals(6, shutdown.path("id").intValue());
            assertTrue(shutdown.path("result").isNull());
            assertEquals(-1, output.read());
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies cross-file definition, hover, rename, references, call hierarchy, unsaved type mismatches, invalidation, quickfixes, and completions over stdio.
     *
     * @param temp temporary directory hosting the copied catalog project
     * @throws Exception if running the LSP process fails
     */
    @Test
    void tracksUnsavedProjectTypesAndOffersCheckedCrossFileEdits(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("work 👋");
        copyCatalog(root);
        Path report = root.resolve("resources/reports/report.jgl");
        Path summary = root.resolve("resources/reports/types/summary.jgl");
        Path helper = root.resolve("resources/reports/lib/labels.jgl");
        String uri = report.toUri().toASCIIString();
        String helperUri = helper.toUri().toASCIIString();
        String typeUri = summary.toUri().toASCIIString();
        String text = Files.readString(report);
        var target = Map.of("uri", uri);
        var call = Map.of("textDocument", target, "position", Map.of("line", 7, "character", 26));
        var field = Map.of("line", 7, "character", 17);
        var process = CliIT.command("lsp").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var in = process.getOutputStream(); var out = process.getInputStream()) {
            send(in, 1, "initialize", Map.of("workspaceFolders", List.of(Map.of(
                    "uri", root.toUri().toASCIIString(), "name", "test")), "capabilities",
                    Map.of("textDocument", Map.of("publishDiagnostics", Map.of("relatedInformation", true)))));
            var legend = read(out).at("/result/capabilities/semanticTokensProvider/legend/tokenTypes");
            send(in, null, "initialized", Map.of());
            send(in, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                    "uri", uri, "version", 1, "languageId", "jingle", "text", text)));
            assertEquals(0, read(out).at("/params/diagnostics").size());

            send(in, 2, "textDocument/definition", call);
            assertEquals(helperUri, read(out).at("/result/uri").asText());
            send(in, 3, "textDocument/hover", call);
            assertTrue(read(out).at("/result/contents/value").asText().contains("function label(name as Text)"));
            send(in, 4, "textDocument/semanticTokens/full", call);
            assertTrue(decode(read(out), legend).containsAll(List.of("7:25:5:function", "7:31:4:parameter")));
            send(in, 5, "textDocument/definition", Map.of("textDocument", target, "position", field));
            assertEquals(typeUri, read(out).at("/result/uri").asText());
            send(in, 6, "textDocument/rename", Map.of("textDocument", target, "position", field, "newName", "caption"));
            var changes = read(out).at("/result/changes");
            assertEquals(2, changes.size());
            assertEquals("caption", changes.path(typeUri).at("/0/newText").asText());
            assertEquals(17, changes.path(uri).at("/0/range/start/character").asInt());
            assertEquals(22, changes.path(uri).at("/0/range/end/character").asInt());

            send(in, "prepare", "textDocument/prepareRename", call);
            assertEquals("label", read(out).at("/result/placeholder").asText());
            var references = Map.of("textDocument", target, "position", call.get("position"),
                    "context", Map.of("includeDeclaration", true));
            send(in, "refs", "textDocument/references", references);
            var uses = read(out).path("result");
            assertEquals(3, uses.size());
            assertEquals(helperUri, uses.at("/0/uri").asText());
            assertEquals(uri, uses.at("/1/uri").asText());
            assertEquals(0, uses.at("/1/range/start/line").asInt(), "The import comes before the call");
            assertEquals(uri, uses.at("/2/uri").asText());
            assertEquals(7, uses.at("/2/range/start/line").asInt());
            send(in, "find", "workspace/symbol", Map.of("query", "label"));
            var labels = read(out).path("result");
            assertEquals(2, labels.size());
            assertEquals(helperUri, labels.at("/0/location/uri").asText());
            assertEquals(typeUri, labels.at("/1/location/uri").asText());
            send(in, 7, "textDocument/prepareCallHierarchy", call);
            var item = read(out).at("/result/0");
            send(in, 8, "callHierarchy/incomingCalls", Map.of("item", item));
            var caller = read(out).at("/result/0/from");
            assertEquals("GET /reports/{name}", caller.path("name").asText());
            send(in, 9, "callHierarchy/outgoingCalls", Map.of("item", caller));
            assertEquals("label", read(out).at("/result/0/to/name").asText());

            send(in, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                    "uri", typeUri, "version", 1, "languageId", "jingle",
                    "text", Files.readString(summary).replace("Text", "Number"))));
            var mismatch = read(out).path("params");
            assertEquals(uri, mismatch.path("uri").asText());
            assertEquals("JGL204", mismatch.at("/diagnostics/0/code").asText());
            assertEquals(25, mismatch.at("/diagnostics/0/range/start/character").asInt());
            var related = mismatch.at("/diagnostics/0/relatedInformation/0/location");
            assertEquals(typeUri, related.path("uri").asText());
            assertEquals(1, related.at("/range/start/line").asInt());
            assertEquals(8, related.at("/range/start/character").asInt());
            assertEquals(typeUri, read(out).at("/params/uri").asText());
            send(in, 10, "textDocument/definition", call);
            assertEquals(helperUri, read(out).at("/result/uri").asText());
            send(in, "new-type", "textDocument/hover", Map.of("textDocument", target, "position", field));
            assertTrue(read(out).at("/result/contents/value").asText().contains("has label as Number"));
            send(in, "no-prepare", "textDocument/prepareRename", call);
            assertTrue(read(out).path("result").isNull());
            send(in, "no-rename", "textDocument/rename", Map.of("textDocument", target, "position", field,
                    "newName", "caption"));
            assertTrue(read(out).path("result").isNull());
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", typeUri, "version", 2),
                    "contentChanges", List.of(Map.of("text", Files.readString(summary)
                            + "    has active as Boolean\n"))));
            var missing = read(out).at("/params/diagnostics/0");
            assertTrue(missing.path("message").asText().contains("Summary.active"));
            assertEquals(2, missing.at("/relatedInformation/0/location/range/start/line").asInt());
            assertEquals(typeUri, read(out).at("/params/uri").asText());
            send(in, "fresh-symbol", "workspace/symbol", Map.of("query", "active"));
            assertEquals(typeUri, read(out).at("/result/0/location/uri").asText());
            send(in, "fresh-link", "textDocument/definition", Map.of("textDocument", target, "position", field));
            assertEquals(typeUri, read(out).at("/result/uri").asText());
            send(in, null, "textDocument/didClose", Map.of("textDocument", Map.of("uri", typeUri)));
            assertEquals(0, read(out).at("/params/diagnostics").size());
            assertEquals(0, read(out).at("/params/diagnostics").size());
            send(in, 11, "textDocument/definition", call);
            assertEquals(helperUri, read(out).at("/result/uri").asText());

            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 3),
                    "contentChanges", List.of(Map.of("text", text.replace("label(name)", "label(nmae)")))));
            var diagnostic = read(out).at("/params/diagnostics/0");
            assertEquals("JGL108", diagnostic.path("code").asText());
            send(in, "no-stale", "textDocument/definition", call);
            assertTrue(read(out).path("result").isNull(), "An unresolved body must invalidate the index");
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 2),
                    "contentChanges", List.of(Map.of("text", text))));
            send(in, 12, "textDocument/codeAction", Map.of("textDocument", target, "range", diagnostic.path("range"),
                    "context", Map.of("diagnostics", List.of(diagnostic))));
            assertEquals("name", read(out).at("/result/0/edit/changes").path(uri).at("/0/newText").asText());
            send(in, 13, "textDocument/completion", Map.of("textDocument", target,
                    "position", Map.of("line", 7, "character", 34)));
            assertTrue(read(out).path("result").toString().contains("\"name\""));
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 4),
                    "contentChanges", List.of(Map.of("text", "web "))));
            assertEquals("JGL003", read(out).at("/params/diagnostics/0/code").asText());
            send(in, "prefix", "textDocument/completion", Map.of("textDocument", target,
                    "position", Map.of("line", 0, "character", 4)));
            var afterPrefix = read(out).path("result");
            assertEquals(1, afterPrefix.size(), afterPrefix.toString());
            assertEquals("resource", afterPrefix.at("/0/label").asText());
            send(in, 14, "shutdown", null);
            assertTrue(read(out).path("result").isNull());
            send(in, null, "exit", null);
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            assertEquals(text, Files.readString(report));
            assertTrue(Files.readString(summary).contains("label as Text"));
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies nested call signature help, case-insensitive workspace symbols, document symbols, iterator hover/definition, and Java import navigation.
     *
     * @throws Exception if running the LSP process fails
     */
    @Test
    void resolvesNestedAndUnfinishedArgumentsWithoutStaleSymbols() throws Exception {
        String uri = "untitled:tags.jgl";
        var doc = Map.of("uri", uri);
        var text = Files.readString(CliIT.EXAMPLES.resolve("tags/resources/tags/tag.jgl"))
                .replace("combine(a, b)", "combine(decorate(\"x,y\"), b)");
        var line = text.lines().toList().get(21);
        var process = CliIT.command("lsp").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var in = process.getOutputStream(); var out = process.getInputStream()) {
            send(in, 1, "initialize", Map.of("capabilities", Map.of()));
            var capabilities = read(out).at("/result/capabilities");
            assertTrue(capabilities.at("/workspaceSymbolProvider").asBoolean());
            assertEquals(",", capabilities.at("/signatureHelpProvider/triggerCharacters/1").asText());
            send(in, null, "initialized", Map.of());
            send(in, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                    "uri", uri, "version", 1, "text", text, "languageId", "jingle")));
            assertEquals("JGL301", read(out).at("/params/diagnostics/0/code").asText());
            send(in, 2, "textDocument/signatureHelp", Map.of("textDocument", doc,
                    "position", Map.of("line", 21, "character", line.indexOf(",y") + 1)));
            var inner = read(out).path("result");
            assertEquals(0, inner.path("activeParameter").intValue());
            assertEquals("function decorate(value as Text) returns Text", inner.at("/signatures/0/label").asText());

            var point = Map.of("line", 21, "character", line.indexOf(", b") + 1);
            send(in, 3, "textDocument/signatureHelp", Map.of("textDocument", doc, "position", point));
            var outer = read(out).path("result");
            assertEquals(1, outer.path("activeParameter").asInt());
            assertEquals("second as Text", outer.at("/signatures/0/parameters/1/label").asText());
            send(in, 4, "workspace/symbol", Map.of("query", "COMB"));
            assertEquals("combine", read(out).at("/result/0/name").asText());
            send(in, 5, "textDocument/documentSymbol", Map.of("textDocument", doc));
            assertEquals(List.of("Tag", "decorate"), read(out).path("result").findValuesAsText("name").subList(0, 2));
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 2),
                    "contentChanges", List.of(Map.of("text", text.replace(", b)} with 200", ",")))));
            assertEquals("JGL001", read(out).at("/params/diagnostics/0/code").asText());
            send(in, 6, "textDocument/signatureHelp", Map.of("textDocument", doc, "position", point));
            assertEquals(outer, read(out).path("result"));
            send(in, 7, "workspace/symbol", Map.of("query", ""));
            assertEquals(0, read(out).path("result").size());
            String arrays = Files.readString(CliIT.EXAMPLES.resolve("people/resources/people/person.jgl"));
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 3),
                    "contentChanges", List.of(Map.of("text", arrays))));
            assertTrue(read(out).at("/params/diagnostics").isEmpty());
            var loop = arrays.lines().toList().get(4);
            var item = Map.of("textDocument", doc, "position", Map.of("line", 5,
                    "character", arrays.lines().toList().get(5).lastIndexOf("name")));
            send(in, "iterator", "textDocument/definition", item);
            assertEquals(loop.indexOf("name"), read(out).at("/result/range/start/character").intValue());
            send(in, "item-type", "textDocument/hover", item);
            assertTrue(read(out).at("/result/contents/value").asText().contains("for each name (Text)"));
            String imports = Files.readString(CliIT.EXAMPLES.resolve("numbers/resources/whole_numbers/whole_number.jgl"));
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 4),
                    "contentChanges", List.of(Map.of("text", imports))));
            assertTrue(read(out).at("/params/diagnostics").isEmpty());
            var imported = Map.of("textDocument", doc, "position", Map.of("line", 14, "character", 16));
            send(in, "import", "textDocument/definition", imported);
            assertEquals(6, read(out).at("/result/range/start/line").intValue());
            send(in, "import-hover", "textDocument/hover", imported);
            assertTrue(read(out).at("/result/contents/value").asText().contains("Calls Java"));
            send(in, 8, "shutdown", null);
            assertTrue(read(out).path("result").isNull());
            send(in, null, "exit", null);
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies completions on blank indented lines inside blocks and keyword suggestions without offering {@code end}.
     *
     * @throws Exception if running the LSP process fails
     */
    @Test
    void completesOnBlankLinesInsideABlockWithoutOfferingATerminator() throws Exception {
        String uri = "untitled:blank.jgl";
        var doc = Map.of("uri", uri);
        String text = """
                endpoint GET "/{id}"
                    allow public
                    accepts id as Text from path
                %s
                    return {"id": id} with 200
                %s""".formatted("    ", "    ");
        var process = CliIT.command("lsp").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var in = process.getOutputStream(); var out = process.getInputStream()) {
            send(in, 1, "initialize", Map.of("capabilities", Map.of()));
            read(out);
            send(in, null, "initialized", Map.of());
            send(in, null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                    "uri", uri, "version", 1, "text", text, "languageId", "jingle")));
            assertTrue(read(out).at("/params/diagnostics").isEmpty());
            for (int line : new int[]{3, 5}) {
                send(in, line, "textDocument/completion", Map.of("textDocument", doc,
                        "position", Map.of("line", line, "character", 4)));
                assertEquals(List.of("id"), read(out).path("result").findValuesAsText("label"), "line " + line);
            }
            send(in, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 2),
                    "contentChanges", List.of(Map.of("text", "resource Item\n"))));
            assertEquals("JGL003", read(out).at("/params/diagnostics/0/code").asText());
            send(in, "keywords", "textDocument/completion", Map.of("textDocument", doc,
                    "position", Map.of("line", 1, "character", 0)));
            var keywords = read(out).path("result").findValuesAsText("label");
            assertTrue(keywords.contains("endpoint"), keywords.toString());
            assertFalse(keywords.contains("end"), keywords.toString());
            send(in, "stop", "shutdown", null);
            assertTrue(read(out).path("result").isNull());
            send(in, null, "exit", null);
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

    private static final String REPORT = "resources/reports/report.jgl";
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
     * @param root destination workspace directory
     * @throws IOException if copying files fails
     */
    private static void copyCatalog(Path root) throws IOException {
        Path example = CliIT.EXAMPLES.resolve("catalog");
        try (var paths = Files.walk(example)) {
            for (var path : paths.toList()) Files.copy(path, root.resolve(example.relativize(path)));
        }
    }

    /** One server on a project, with the report or another file open. Sources use the given line ending. */
    private static final class Editor implements AutoCloseable {
        private final String eol;
        private final boolean finalNewline;
        private final Process process;
        private final String file;
        private final String uri;
        private final Path root;
        private int version;
        private JsonNode diagnostics;
        String text;

        /**
         * Opens an LSP session rooted at {@code root} with {@link #REPORT} as the active file.
         *
         * @param root project root directory
         * @param eol line ending sequence to emit in test sources
         * @param finalNewline whether sources end with a trailing newline
         * @throws IOException if launching or initializing the server fails
         */
        Editor(Path root, String eol, boolean finalNewline) throws IOException {
            this(root, REPORT, eol, finalNewline);
        }

        /**
         * Opens an LSP session rooted at {@code root} targeting {@code file}.
         *
         * @param root project root directory
         * @param file project-relative active file path
         * @param eol line ending sequence to emit in test sources
         * @param finalNewline whether sources end with a trailing newline
         * @throws IOException if launching or initializing the server fails
         */
        Editor(Path root, String file, String eol, boolean finalNewline) throws IOException {
            this.root = root;
            this.file = file;
            this.eol = eol;
            this.finalNewline = finalNewline;
            uri = uri(file);
            process = CliIT.command("lsp").redirectError(ProcessBuilder.Redirect.INHERIT).start();
            send(process.getOutputStream(), 0, "initialize", Map.of("rootUri", root.toUri().toASCIIString(),
                    "capabilities", Map.of()));
            read(process.getInputStream());
            send(process.getOutputStream(), null, "initialized", Map.of());
        }

        /**
         * Converts a project-relative path into an ASCII {@code file://} URI.
         *
         * @param file project-relative file path
         * @return ASCII URI string
         */
        String uri(String file) {
            return root.resolve(file).toUri().toASCIIString();
        }

        /**
         * Formats an LF source string using this editor's configured line ending and trailing-newline preference.
         *
         * @param source LF-delimited source text
         * @return normalized source text
         */
        String source(String source) {
            return (finalNewline ? source : source.stripTrailing()).replace("\n", eol);
        }

        /**
         * Sends {@code textDocument/didOpen} for a file relative to the project root.
         *
         * @param file project-relative file path
         * @param source initial document contents
         * @throws IOException if writing to the LSP process fails
         */
        void open(String file, String source) throws IOException {
            send(process.getOutputStream(), null, "textDocument/didOpen", Map.of("textDocument", Map.of(
                    "uri", uri(file), "version", 0, "languageId", "jingle", "text", source)));
        }

        /**
         * Opens the active document if needed and sends a full-text {@code textDocument/didChange} notification.
         *
         * @param source updated document text
         * @throws IOException if writing to the LSP process fails
         */
        void edit(String source) throws IOException {
            if (version == 0) open(file, source);
            send(process.getOutputStream(), null, "textDocument/didChange", Map.of("textDocument",
                    Map.of("uri", uri, "version", ++version), "contentChanges", List.of(Map.of("text", source))));
            text = source;
        }

        /** Send a request about the report and skip any diagnostics published before its result. */
        JsonNode ask(String method, Map<String, Object> params) throws IOException {
            var all = new LinkedHashMap<String, Object>(params);
            all.put("textDocument", Map.of("uri", uri));
            send(process.getOutputStream(), method, method, all);
            while (true) {
                var message = read(process.getInputStream());
                if (message.path("method").asText().equals("textDocument/publishDiagnostics")) {
                    if (message.at("/params/uri").asText().equals(uri)) diagnostics = message.at("/params/diagnostics");
                } else {
                    assertTrue(message.has("result"), message::toString);
                    return message.path("result");
                }
            }
        }

        /**
         * Forces diagnostics to synchronize and returns the active file's current diagnostic codes.
         *
         * @return list of diagnostic code strings
         * @throws IOException if LSP communication fails
         */
        List<String> codes() throws IOException {
            ask("textDocument/documentSymbol", Map.of());
            return diagnostics.findValuesAsText("code");
        }

        /**
         * Sends a position-scoped request against the active file with {@code includeDeclaration: true}.
         *
         * @param method LSP method name
         * @param line zero-based line index
         * @param character zero-based character offset
         * @return response {@code result} node
         * @throws IOException if LSP communication fails
         */
        JsonNode at(String method, int line, int character) throws IOException {
            return ask(method, Map.of("position", Map.of("line", line, "character", character),
                    "context", Map.of("includeDeclaration", true)));
        }

        /** Titles and edits offered for the first diagnostic. */
        JsonNode fixes() throws IOException {
            codes();
            return ask("textDocument/codeAction", Map.of("range", diagnostics.at("/0/range"), "context", Map.of()));
        }

        /** Apply the one offered fix as an editor would. */
        void fix(String title) throws IOException {
            var fixes = fixes();
            assertEquals(List.of(title), fixes.findValuesAsText("title"));
            var edits = fixes.at("/0/edit/changes").path(uri);
            assertEquals(1, edits.size());
            edit(apply(edits.get(0)));
        }

        /**
         * Applies a single LSP {@code TextEdit} to {@link #text}.
         *
         * @param edit LSP text edit JSON object
         * @return updated document text
         */
        String apply(JsonNode edit) {
            return text.substring(0, offset(edit.at("/range/start"))) + edit.path("newText").asText()
                    + text.substring(offset(edit.at("/range/end")));
        }

        /**
         * Converts a zero-based LSP position JSON object into a character offset within {@link #text}.
         *
         * @param position LSP position JSON object
         * @return character offset in {@link #text}
         */
        private int offset(JsonNode position) {
            int start = 0;
            for (int line = position.path("line").asInt(); line > 0; line--) start = text.indexOf('\n', start) + 1;
            return start + position.path("character").asInt();
        }

        /** Terminates the underlying LSP process. */
        @Override public void close() {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies missing-import quickfixes add one import at a time and unused-import quickfixes clean up separators for LF/CRLF and final-newline combinations.
     *
     * @param crlf whether to use CRLF line endings
     * @param finalNewline whether files end with a trailing newline
     * @param temp temporary directory for the copied catalog project
     * @throws Exception if LSP communication fails
     */
    @ParameterizedTest
    @CsvSource({"false, true", "false, false", "true, true", "true, false"})
    void addsMissingImportsOneAtATimeAndRemovesUnusedOnes(boolean crlf, boolean finalNewline, @TempDir Path temp) throws Exception {
        Path root = temp.resolve("work");
        copyCatalog(root);
        String saved = Files.readString(root.resolve(REPORT));
        try (var editor = new Editor(root, crlf ? "\r\n" : "\n", finalNewline)) {
            // The second missing import only appears after the first is fixed.
            editor.edit(editor.source(BODY));
            assertEquals(List.of("JGL203"), editor.codes());
            editor.fix("Import 'Summary' from './types/summary'");
            assertEquals(editor.source(IMPORT_SUMMARY + "\n" + BODY), editor.text);
            assertEquals(List.of("JGL108"), editor.codes());
            editor.fix("Import 'label' from './lib/labels'");
            assertEquals(editor.source(IMPORT_SUMMARY + IMPORT_LABEL + "\n" + BODY), editor.text);
            assertEquals(List.of(), editor.codes());

            String unused = BODY.replace("label(name)", "name");
            editor.edit(editor.source(IMPORT_SUMMARY + IMPORT_LABEL + "\n" + unused));
            assertEquals(List.of("JGL206"), editor.codes());
            editor.fix("Remove unused import 'label'");
            assertEquals(editor.source(IMPORT_SUMMARY + "\n" + unused), editor.text);
            assertEquals(List.of(), editor.codes());

            String alone = unused.replace(" returns Summary", "");
            editor.edit(editor.source(IMPORT_LABEL + "\n" + alone));
            editor.fix("Remove unused import 'label'");
            assertEquals(editor.source(alone), editor.text);
            assertEquals(List.of(), editor.codes());
        }
        assertEquals(saved, Files.readString(root.resolve(REPORT)), "Fixes are edits for the editor to apply");
    }

    /**
     * Verifies path and name quickfixes apply only when an importable declaration exists and preserve trailing comments.
     *
     * @param temp temporary directory for the copied catalog project
     * @throws Exception if LSP communication fails
     */
    @Test
    void correctsImportPathsOnlyWhenTheNameCanBeImported(@TempDir Path temp) throws Exception {
        copyCatalog(temp.resolve("work"));
        try (var editor = new Editor(temp.resolve("work"), "\n", true)) {
            editor.edit(IMPORT_SUMMARY + "import label from \"../labels\"  # why\n\n" + BODY);
            assertEquals(List.of("JGL205"), editor.codes());
            editor.fix("Use './lib/labels'");
            assertEquals(IMPORT_SUMMARY + "import label from \"./lib/labels\"  # why\n\n" + BODY, editor.text);
            assertEquals(List.of(), editor.codes());
            String correct = editor.text;
            editor.edit(correct.replace("import label", "import lable"));
            assertEquals(List.of("JGL205"), editor.codes());
            editor.fix("Replace 'lable' with 'label'");
            assertEquals(correct, editor.text);
            editor.edit("import missing from \"./lib/absent\"\n" + editor.text);
            assertEquals(List.of("JGL205"), editor.codes());
            assertEquals(0, editor.fixes().size());
        }
    }

    /**
     * Verifies import name and path completions (including unsaved buffers), duplicate exclusion, quote replacement spans, and import definition/references.
     *
     * @param temp temporary directory for the copied catalog project
     * @throws Exception if LSP communication fails
     */
    @Test
    void completesAndNavigatesImportLines(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("work");
        copyCatalog(root);
        Files.createDirectories(root.resolve("resources/health/lib"));
        Files.writeString(root.resolve("resources/health/lib/secrets.jgl"), "let secret as Text be \"x\"");
        try (var editor = new Editor(root, "\n", true)) {
            editor.edit("import la");
            var names = editor.at("textDocument/completion", 0, 9);
            assertEquals(List.of("Status", "Summary", "java", "label"),
                    names.findValuesAsText("label").stream().sorted().toList());
            assertTrue(names.toString().contains("\"detail\":\"./lib/labels\""), names::toString);
            editor.edit("import label from \"./lib/labels\"\nimport \n" + BODY);
            assertFalse(editor.at("textDocument/completion", 1, 7).findValuesAsText("label").contains("label"),
                    "Importing a name twice is an error");

            editor.edit("import label from \"");
            var path = editor.at("textDocument/completion", 0, 19);
            assertEquals(List.of("./lib/labels"), path.findValuesAsText("label"));
            assertEquals("import label from \"./lib/labels", editor.apply(path.at("/0/textEdit")));
            for (String rest : List.of("\"\n", "\"  # why \"quoted\"\n\n" + BODY)) {
                for (int cursor : new int[]{19, 21, 24}) {
                    editor.edit("import label from \"./old" + rest);
                    path = editor.at("textDocument/completion", 0, cursor);
                    assertEquals("import label from \"./lib/labels" + rest, editor.apply(path.at("/0/textEdit")));
                }
                assertEquals(0, editor.at("textDocument/completion", 0, 25).size(), "After the closing quote");
            }
            editor.edit("import label from \"./l  # why");
            assertEquals("import label from \"./lib/labels  # why",
                    editor.apply(editor.at("textDocument/completion", 0, 22).at("/0/textEdit")));
            editor.edit("import label from ");
            assertEquals(0, editor.at("textDocument/completion", 0, 18).size(), "Not path and query");

            editor.edit("import other from \"\"\n" + BODY);
            assertEquals(List.of("./lib/labels", "./types/summary", "types/status"), editor.at("textDocument/completion", 0, 19)
                    .findValuesAsText("label").stream().sorted().toList());
            editor.open("resources/reports/lib/draft.jgl", "let other as Text be \"unsaved\"");
            assertEquals(List.of("./lib/draft"), editor.at("textDocument/completion", 0, 19).findValuesAsText("label"));

            String unused = IMPORT_SUMMARY + IMPORT_LABEL + "\n" + BODY;
            for (String source : List.of(unused, unused.replace("label(name)", "name"))) {
                editor.edit(source);
                boolean called = source.equals(unused);
                assertEquals(called ? List.of() : List.of("JGL206"), editor.codes());
                var definition = editor.at("textDocument/definition", 1, 8);
                assertEquals(editor.uri("resources/reports/lib/labels.jgl"), definition.path("uri").asText());
                assertEquals(0, definition.at("/range/start/line").asInt(-1));
                assertEquals(called ? List.of(0, 1, 7) : List.of(0, 1),
                        editor.at("textDocument/references", 1, 8).findValues("start").stream()
                                .map(start -> start.path("line").asInt()).toList());
                assertEquals(editor.uri("resources/reports/types/summary.jgl"),
                        editor.at("textDocument/definition", 0, 8).path("uri").asText());
            }
        }
        assertFalse(Files.exists(root.resolve("resources/reports/lib/draft.jgl")));
    }

    /**
     * Verifies tab-separated import lines behave identically to space-separated ones and type files never receive import or {@code java} completions.
     *
     * @param temp temporary directory for the copied catalog project
     * @throws Exception if LSP communication fails
     */
    @Test
    void completesAfterATabAndLeavesJavaOutOfTypeFiles(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("work");
        copyCatalog(root);
        try (var editor = new Editor(root, "\n", true)) {
            editor.edit("import\tla");
            assertEquals(List.of("Status", "Summary", "java", "label"), editor.at("textDocument/completion", 0, 9)
                    .findValuesAsText("label").stream().sorted().toList());
            editor.edit("import\tlabel\tfrom\t\"");
            assertEquals(List.of("./lib/labels"),
                    editor.at("textDocument/completion", 0, 19).findValuesAsText("label"));
            editor.edit("import ");
            var spaced = editor.at("textDocument/completion", 0, 7);
            editor.edit("import\t");
            assertEquals(spaced, editor.at("textDocument/completion", 0, 7));
            editor.edit("import java \"x\" ");
            spaced = editor.at("textDocument/completion", 0, 16);
            editor.edit("import\tjava\t\"x\" ");
            assertEquals(spaced, editor.at("textDocument/completion", 0, 16));
        }
        try (var editor = new Editor(root, "resources/reports/types/summary.jgl", "\n", true)) {
            for (String line : List.of("import ", "import\t", "import ja")) {
                editor.edit(line);
                assertEquals(0, editor.at("textDocument/completion", 0, line.length()).size(), line);
            }
        }
    }

    /**
     * Frames and writes a JSON-RPC message with {@code Content-Type} and {@code Content-Length} headers to {@code input}.
     *
     * @param input output stream connected to the LSP server stdin
     * @param id optional request id, or {@code null} for notifications
     * @param method JSON-RPC method name
     * @param params request or notification payload
     * @throws IOException if writing fails
     */
    private static void send(OutputStream input, Object id, String method, Object params) throws IOException {
        var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        if (id != null) {
            message.set("id", JSON.valueToTree(id));
        }
        message.set("params", JSON.valueToTree(params));
        var bytes = JSON.writeValueAsBytes(message);
        input.write(("Content-Type: application/vscode-jsonrpc; charset=utf-8\r\nContent-Length: " + bytes.length +
                "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        input.write(bytes);
        input.flush();
    }

    /**
     * Reads one {@code Content-Length}-framed JSON-RPC message from {@code output}.
     *
     * @param output input stream connected to the LSP server stdout
     * @return parsed JSON-RPC message
     * @throws IOException if reading or parsing fails
     */
    private static JsonNode read(InputStream output) throws IOException {
        var header = new ByteArrayOutputStream();
        while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            int next = output.read();
            assertTrue(next >= 0 && header.size() < 512, "Invalid stdout framing");
            header.write(next);
        }
        String text = header.toString(StandardCharsets.US_ASCII);
        assertTrue(text.startsWith("Content-Length: "));
        int size = Integer.parseInt(text.substring("Content-Length: ".length()).strip());
        return JSON.readTree(output.readNBytes(size));
    }

    /**
     * Decodes delta-encoded LSP semantic tokens into {@code line:column:length:type} strings using {@code legend}.
     *
     * @param message semantic tokens response message
     * @param legend token type legend array from server capabilities
     * @return decoded token descriptors
     */
    private static List<String> decode(JsonNode message, JsonNode legend) {
        var data = message.path("result").path("data");
        List<String> tokens = new ArrayList<>();
        int line = 0;
        int column = 0;
        for (int i = 0; i < data.size(); i += 5) {
            int delta = data.get(i).asInt();
            line += delta;
            column = (delta == 0 ? column : 0) + data.get(i + 1).asInt();
            String type = legend.get(data.get(i + 3).asInt()).asText();
            tokens.add(line + ":" + column + ":" + data.get(i + 2).asInt() + ":" + type);
        }
        return tokens;
    }
}
