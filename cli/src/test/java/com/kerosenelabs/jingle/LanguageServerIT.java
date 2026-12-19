package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.kerosenelabs.jingle.CliIT.JSON;
import static org.junit.jupiter.api.Assertions.*;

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
                        "uri", uri, "version", 1, "languageId", "jingle", "text", "# hello\r\n  let x be \"👋\" + name")));
                send(input, "tokens", "textDocument/semanticTokens/full", target);
                send(input, null, "textDocument/didChange", Map.of("textDocument", Map.of("uri", uri, "version", 2),
                        "contentChanges", List.of(Map.of("text", "Text 123 true\n\"unfinished\nfunction f returns Text"))));
                send(input, 3, "textDocument/semanticTokens/full", target);
                send(input, 4, "textDocument/hover", target);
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
            assertEquals(1, capabilities.path("textDocumentSync").asInt());
            assertTrue(provider.path("full").asBoolean());
            assertFalse(capabilities.has("completionProvider"));
            var legend = provider.path("legend").path("tokenTypes");
            var first = read(output);
            assertEquals("tokens", first.path("id").asText());
            assertEquals(List.of("0:0:7:comment", "1:2:3:keyword", "1:6:1:variable", "1:8:2:keyword",
                    "1:11:4:string", "1:16:1:operator", "1:18:4:variable"), decode(first, legend));
            assertEquals(List.of("0:0:4:type", "0:5:3:number", "0:9:4:enumMember", "1:0:11:string",
                            "2:0:8:keyword", "2:9:1:variable", "2:11:7:keyword", "2:19:4:type"),
                    decode(read(output), legend));
            assertEquals(-32601, read(output).path("error").path("code").intValue());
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
    void rejectsOversizedFramesWithoutAllocatingTheBody() {
        var input = new ByteArrayInputStream("Content-Length: 99999999\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        assertThrows(IOException.class, () -> new LanguageServer(JSON).listen(input, OutputStream.nullOutputStream()));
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
