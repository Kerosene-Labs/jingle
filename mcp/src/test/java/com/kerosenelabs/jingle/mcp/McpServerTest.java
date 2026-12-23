package com.kerosenelabs.jingle.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import com.kerosenelabs.jingle.mcp.McpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests JSON-RPC protocol handling, analysis tools, formatting, and input bounds in {@link McpServer}. */
class McpServerTest {
    /**
     * Verifies {@link McpServer} initializes and executes {@code inspect_resource} and {@code explain_route} directly against the catalog example project.
     *
     * @throws Exception if JSON parsing or stream handling fails
     */
    @Test
    void servesTheCatalogWithoutTheCli() throws Exception {
        var json = new ObjectMapper();
        var server = new McpServer(json, Path.of("../docs/examples/catalog"), "embedded");
        var requests = """
                {"jsonrpc":"2.0","method":"initialize","id":1,"params":{"protocolVersion":"2025-11-25"}}
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                {"jsonrpc":"2.0","method":"tools/call","id":2,"params":{"name":"inspect_resource","arguments":{"name":"Report"}}}
                {"jsonrpc":"2.0","method":"tools/call","id":3,"params":{"name":"explain_route","arguments":{"path":"/api/reports/{name}"}}}
                {"jsonrpc":"2.0","method":"tools/call","id":4,"params":{"name":"explain_route","arguments":{"path":"/reports/{name}"}}}
                """;
        var out = new ByteArrayOutputStream();
        server.listen(new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8)), out);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(4, lines.size());
        assertEquals("embedded", json.readTree(lines.getFirst()).at("/result/serverInfo/version").asText());
        var report = json.readTree(lines.get(1)).at("/result/structuredContent");
        assertEquals("/api/reports/{name}", report.at("/routes/0/path").asText());
        assertEquals("Summary", report.at("/types/0/name").asText());
        var explained = json.readTree(lines.get(2)).at("/result");
        assertEquals(false, explained.at("/isError").asBoolean());
        assertEquals("/api/reports/{name}", explained.at("/structuredContent/path").asText());
        assertEquals(true, json.readTree(lines.get(3)).at("/result/isError").asBoolean());
    }

    /**
     * Verifies JSON-RPC error codes ({@code -32600}, {@code -32601}, {@code -32602}) plus {@code format_source}, {@code check_project}, {@code check_changes}, {@code list_symbols}, and {@code analyze_impact}.
     *
     * @throws Exception if JSON parsing or stream handling fails
     */
    @Test
    void answersWithErrorsAndAnalysis() throws Exception {
        var json = new ObjectMapper();
        var server = new McpServer(json, Path.of("../docs/examples/catalog"), "rich");
        var requests = """
                {"jsonrpc":"1.0","method":"ping","id":1}
                {"jsonrpc":"2.0","method":"initialize","id":2,"params":{"protocolVersion":"2025-11-25"}}
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                {"jsonrpc":"2.0","method":"bogus","id":3}
                {"jsonrpc":"2.0","method":"tools/call","id":4,"params":{"name":"inspect_resource","arguments":{"name":""}}}
                {"jsonrpc":"2.0","method":"tools/call","id":5,"params":{"name":"check_changes","arguments":{"files":{"bad.jgl":"x"}}}}
                {"jsonrpc":"2.0","method":"tools/call","id":6,"params":{"name":"format_source","arguments":{"files":{"resources/catalog.jgl":"greeting Catalog\\n    GET /greetings\\n"}}}}
                {"jsonrpc":"2.0","method":"tools/call","id":7,"params":{"name":"check_project"}}
                {"jsonrpc":"2.0","method":"tools/call","id":8,"params":{"name":"check_changes","arguments":{"files":{"resources/broken.jgl":"resource Broken\\n    endpoint GET /broken\\n"}}}}
                {"jsonrpc":"2.0","method":"tools/call","id":9,"params":{"name":"list_symbols","arguments":{"query":"Greeting"}}}
                {"jsonrpc":"2.0","method":"tools/call","id":10,"params":{"name":"analyze_impact","arguments":{"symbol":"nope"}}}
                """;
        var out = new ByteArrayOutputStream();
        server.listen(new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8)), out);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(10, lines.size());
        assertEquals(-32600, json.readTree(lines.get(0)).at("/error/code").asInt());
        assertEquals("rich", json.readTree(lines.get(1)).at("/result/serverInfo/version").asText());
        assertEquals(-32601, json.readTree(lines.get(2)).at("/error/code").asInt());
        assertEquals(-32602, json.readTree(lines.get(3)).at("/error/code").asInt());
        assertEquals(-32602, json.readTree(lines.get(4)).at("/error/code").asInt());
        var formatted = json.readTree(lines.get(5)).at("/result/structuredContent");
        assertEquals(1, formatted.at("/changedCount").asInt());
        assertEquals(true, formatted.at("/files/resources~1catalog.jgl/changed").asBoolean());
        assertEquals(true, json.readTree(lines.get(6)).at("/result/structuredContent/ok").asBoolean());
        assertEquals(true, json.readTree(lines.get(7)).at("/result/isError").asBoolean());
        var symbols = json.readTree(lines.get(8)).at("/result/structuredContent/symbols");
        assertTrue(symbols.isArray());
        assertEquals(true, json.readTree(lines.get(9)).at("/result/isError").asBoolean());
    }

    /**
     * Verifies symbol listing, project analysis, unknown-symbol error handling, and follow-up impact/hierarchy/rename queries on a discovered symbol identifier.
     *
     * @throws Exception if JSON parsing or stream handling fails
     */
    @Test
    void analyzesSymbolsFromTheCatalog() throws Exception {
        var json = new ObjectMapper();
        var server = new McpServer(json, Path.of("../docs/examples/catalog"), "symbols");
        var requests = """
                {"jsonrpc":"2.0","method":"initialize","id":1,"params":{"protocolVersion":"2025-11-25"}}
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                {"jsonrpc":"2.0","method":"tools/call","id":2,"params":{"name":"list_symbols","arguments":{"query":""}}}
                {"jsonrpc":"2.0","method":"tools/call","id":3,"params":{"name":"analyze_project"}}
                {"jsonrpc":"2.0","method":"tools/call","id":4,"params":{"name":"call_hierarchy","arguments":{"symbol":"nope"}}}
                {"jsonrpc":"2.0","method":"tools/call","id":5,"params":{"name":"preview_rename","arguments":{"symbol":"nope","newName":"Whatever"}}}
                """;
        var out = new ByteArrayOutputStream();
        server.listen(new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8)), out);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(5, lines.size());
        var symbols = json.readTree(lines.get(2)).at("/result/structuredContent/symbols");
        assertTrue(symbols.size() > 0);
        var symbolId = symbols.get(0).at("/identifier").asText();
        var server2 = new McpServer(json, Path.of("../docs/examples/catalog"), "deep");
        var followUp = """
                {"jsonrpc":"2.0","method":"initialize","id":1,"params":{"protocolVersion":"2025-11-25"}}
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                {"jsonrpc":"2.0","method":"tools/call","id":2,"params":{"name":"analyze_impact","arguments":{"symbol":"%SYMBOL%"}}}
                {"jsonrpc":"2.0","method":"tools/call","id":3,"params":{"name":"call_hierarchy","arguments":{"symbol":"%SYMBOL%"}}}
                {"jsonrpc":"2.0","method":"tools/call","id":4,"params":{"name":"preview_rename","arguments":{"symbol":"%SYMBOL%","newName":"Renamed"}}}
                """.replace("%SYMBOL%", symbolId);
        var out2 = new ByteArrayOutputStream();
        server2.listen(new ByteArrayInputStream(followUp.getBytes(StandardCharsets.UTF_8)), out2);
        var lines2 = out2.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(4, lines2.size());
        assertEquals(false, json.readTree(lines2.get(2)).at("/result/isError").asBoolean());
        assertEquals(false, json.readTree(lines2.get(3)).at("/result/isError").asBoolean());
    }

    /**
     * Verifies lines exceeding {@link McpServer#MAX_LINE_BYTES} return {@code -32600} without breaking subsequent requests, and invalid UTF-8 returns {@code -32700}.
     *
     * @throws Exception if JSON parsing or stream handling fails
     */
    @Test
    void rejectsOversizedLinesAndInvalidUtf8WithoutCrashing() throws Exception {
        var json = new ObjectMapper();
        var server = new McpServer(json, Path.of("../docs/examples/catalog"), "bounded");
        byte[] ping = "{\"jsonrpc\":\"2.0\",\"method\":\"ping\",\"id\":9}\n".getBytes(StandardCharsets.UTF_8);
        var in = new java.io.InputStream() {
            int pos = 0;
            final int limit = McpServer.MAX_LINE_BYTES + 32;
            @Override
            public int read() {
                if (pos < limit) {
                    pos++;
                    return 'a';
                }
                if (pos == limit) {
                    pos++;
                    return '\n';
                }
                int idx = pos - limit - 1;
                if (idx < ping.length) {
                    pos++;
                    return ping[idx] & 0xFF;
                }
                return -1;
            }
        };
        var out = new ByteArrayOutputStream();
        server.listen(in, out);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(2, lines.size());
        assertEquals(-32600, json.readTree(lines.get(0)).at("/error/code").asInt());
        assertEquals(9, json.readTree(lines.get(1)).at("/id").asInt());

        var badUtf8Out = new ByteArrayOutputStream();
        server.listen(new ByteArrayInputStream(new byte[]{(byte) 0xFF, (byte) 0xFE, '\n'}), badUtf8Out);
        assertEquals(-32700, json.readTree(badUtf8Out.toString(StandardCharsets.UTF_8).strip()).at("/error/code").asInt());
    }
}
