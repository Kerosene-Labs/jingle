package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.kerosenelabs.jingle.CliIT.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class LanguageServerIT {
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

    @Test
    void tracksUnsavedProjectTypesAndOffersCheckedCrossFileEdits(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("work 👋");
        Path example = CliIT.EXAMPLES.resolve("catalog");
        try (var paths = Files.walk(example)) {
            for (var path : paths.toList()) Files.copy(path, root.resolve(example.relativize(path)));
        }
        Path report = root.resolve("resources/reports/report.jgl");
        Path summary = root.resolve("resources/reports/types/summary.jgl");
        Path helper = root.resolve("resources/reports/lib/labels.jgl");
        String uri = report.toUri().toASCIIString();
        String helperUri = helper.toUri().toASCIIString();
        String typeUri = summary.toUri().toASCIIString();
        String text = Files.readString(report);
        var target = Map.of("uri", uri);
        var call = Map.of("textDocument", target, "position", Map.of("line", 4, "character", 26));
        var field = Map.of("line", 4, "character", 17);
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
            assertTrue(decode(read(out), legend).containsAll(List.of("4:25:5:function", "4:31:4:parameter")));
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
            assertEquals(2, uses.size());
            assertEquals(helperUri, uses.at("/0/uri").asText());
            assertEquals(uri, uses.at("/1/uri").asText());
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
                    "text", Files.readString(summary).replace("Text", "Integer"))));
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
            assertTrue(read(out).at("/result/contents/value").asText().contains("has label as Integer"));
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
                    "position", Map.of("line", 4, "character", 34)));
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
            String imports = Files.readString(CliIT.EXAMPLES.resolve("numbers/resources/numbers/number.jgl"));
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
