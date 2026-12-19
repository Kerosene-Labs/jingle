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
                """;
        var out = new ByteArrayOutputStream();
        server.listen(new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8)), out);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(2, lines.size());
        assertEquals("embedded", json.readTree(lines.getFirst()).at("/result/serverInfo/version").asText());
        var report = json.readTree(lines.getLast()).at("/result/structuredContent");
        assertEquals("/reports/{name}", report.at("/routes/0/path").asText());
        assertEquals("Summary", report.at("/types/0/name").asText());
    }
}
