package com.kerosenelabs.jingle.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class McpServerTest {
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
}
