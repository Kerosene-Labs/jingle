package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class McpIT {
    private BufferedReader output;
    private PrintWriter input;
    private int next;

    private JsonNode request(String method, String params) throws Exception {
        input.println("{\"jsonrpc\":\"2.0\",\"id\":" + ++next + ",\"method\":\"" + method + "\",\"params\":" + params + "}");
        var response = CliIT.JSON.readTree(output.readLine());
        assertEquals(next, response.path("id").asInt());
        return response;
    }

    private JsonNode call(String name, String args) throws Exception {
        return request("tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + args + "}");
    }

    @Test
    void inspectsWithoutExecutingAndRefreshesAfterSourceFailures(@TempDir Path project) throws Exception {
        Path example = CliIT.EXAMPLES.resolve("catalog");
        try (var paths = Files.walk(example)) {
            for (var source : paths.skip(1).toList()) {
                Files.copy(source, project.resolve(example.relativize(source)));
            }
        }
        Process server = CliIT.command("mcp", "--project", project.toString()).start();
        try {
            output = server.inputReader();
            input = new PrintWriter(server.outputWriter(), true);
            input.println("{");
            assertEquals(-32700, CliIT.JSON.readTree(output.readLine()).at("/error/code").asInt());
            assertTrue(request("tools/list", "{}").has("error"));
            var init = request("initialize", "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{}}");
            assertTrue(init.at("/result/capabilities").has("tools"));
            input.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            assertEquals(4, request("tools/list", "{}").at("/result/tools").size());
            assertTrue(call("check_project", "{\"path\":\"../\"}").has("error"));
            assertTrue(call("execute", "{}").has("error"));
            var inventory = call("list_resources", "{}").at("/result/structuredContent");
            var cli = CliIT.command("inspect", project.toString()).start();
            assertTrue(cli.waitFor(5, TimeUnit.SECONDS));
            assertEquals(CliIT.JSON.readTree(cli.getInputStream()), inventory);
            assertEquals("Summary", call("inspect_resource", "{\"name\":\"Report\"}")
                    .at("/result/structuredContent/types/0/name").asText());
            assertEquals("resources/health/health.jgl", call("explain_route", "{\"path\":\"/health\"}")
                    .at("/result/structuredContent/source/file").asText());
            Path file = project.resolve("resources/health/health.jgl");
            String original = Files.readString(file);
            Files.writeString(file, original.replace("true", "42"));
            assertEquals("JGL204", call("list_resources", "{}").at("/result/structuredContent/error/code").asText());
            Files.writeString(file, original);
            assertTrue(call("check_project", "{}").at("/result/structuredContent/ok").asBoolean());
            input.close();
            assertTrue(server.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, server.exitValue());
        } finally {
            server.destroyForcibly();
        }
    }
}
