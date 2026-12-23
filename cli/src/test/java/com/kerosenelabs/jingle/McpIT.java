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

/** End-to-end stdio integration tests for the packaged {@code jingle mcp} server. */
@Timeout(20)
class McpIT {
    private BufferedReader output;
    private PrintWriter input;
    private int next;

    /**
     * Sends a numbered JSON-RPC request over stdio and reads the matching response line.
     *
     * @param method JSON-RPC method name
     * @param params raw JSON params object
     * @return parsed JSON-RPC response node
     * @throws Exception if writing, reading, or parsing fails
     */
    private JsonNode request(String method, String params) throws Exception {
        input.println("{\"jsonrpc\":\"2.0\",\"id\":" + ++next + ",\"method\":\"" + method + "\",\"params\":" + params + "}");
        var response = CliIT.JSON.readTree(output.readLine());
        assertEquals(next, response.path("id").asInt());
        return response;
    }

    /**
     * Invokes an MCP tool via {@code tools/call}.
     *
     * @param name registered MCP tool name
     * @param args raw JSON arguments object
     * @return parsed JSON-RPC response node
     * @throws Exception if communication fails
     */
    private JsonNode call(String name, String args) throws Exception {
        return request("tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + args + "}");
    }

    /**
     * Verifies multi-project MCP mode requires a {@code project} argument per tool call, isolates state across projects, and rejects invalid or symlinked roots.
     *
     * @param temp temporary directory for the secondary test project and symlink
     * @throws Exception if process execution or protocol calls fail
     */
    @Test
    void selectsAProjectForEachCallWithoutCarryingStateBetweenApps(@TempDir Path temp) throws Exception {
        var catalog = CliIT.EXAMPLES.resolve("catalog").toAbsolutePath().normalize();
        var other = temp.resolve("my shop");
        var orders = Files.createDirectories(other.resolve("resources/orders"));
        Files.writeString(orders.resolve("order.jgl"), """
                resource Order
                    endpoint GET "/"
                        allow public
                        return {} with 200
                """);
        var server = CliIT.command("mcp").start();
        try {
            output = server.inputReader();
            input = new PrintWriter(server.outputWriter(), true);
            request("initialize", "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{}}");
            input.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            var tools = request("tools/list", "{}").at("/result/tools");
            assertEquals(11, tools.size());
            for (var tool : tools) {
                assertEquals("string", tool.at("/inputSchema/properties/project/type").asText());
                assertTrue(tool.at("/inputSchema/required").toString().contains("\"project\""));
            }
            var first = CliIT.JSON.createObjectNode().put("project", catalog.toString());
            var second = CliIT.JSON.createObjectNode().put("project", other.toString());
            assertEquals("Report", call("list_resources", first.toString()).at("/result/structuredContent/resources/1").asText());
            assertEquals("Order", call("list_resources", second.toString()).at("/result/structuredContent/resources/0").asText());
            var change = second.deepCopy();
            change.putObject("files").put("resources/orders/order.jgl", "broken");
            assertTrue(call("check_changes", change.toString()).at("/result/isError").asBoolean());
            for (String bad : new String[]{"{}", "{\"project\":1}", "{\"project\":\".\"}",
                    "{\"project\":\"/a/../b\"}", "{\"project\":\"\\u0000\"}"}) {
                assertEquals(-32602, call("check_project", bad).at("/error/code").asInt());
            }
            var missing = CliIT.JSON.createObjectNode().put("project", temp.toString());
            assertEquals("JGL202", call("check_project", missing.toString()).at("/result/structuredContent/error/code").asText());
            var link = Files.createSymbolicLink(temp.resolve("link"), other);
            var linked = CliIT.JSON.createObjectNode().put("project", link.toString());
            assertTrue(call("check_project", linked.toString()).at("/result/isError").asBoolean());
            assertTrue(call("check_project", second.toString()).at("/result/structuredContent/ok").asBoolean());
            first.put("path", "/api/reports/{name}");
            assertEquals("Summary", call("explain_route", first.toString()).at("/result/structuredContent/responseType").asText());
            input.close();
            assertTrue(server.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, server.exitValue());
        } finally {
            server.destroyForcibly();
        }
    }

    /**
     * Verifies {@code check_changes} validates unsaved multi-file overlays without modifying disk or leaking them into later calls, and rejects invalid paths.
     *
     * @throws Exception if process execution or protocol calls fail
     */
    @Test
    void checksUnsavedChangesTogetherWithoutWritingOrReusingThem() throws Exception {
        Path root = CliIT.EXAMPLES.resolve("catalog");
        String summary = "resources/reports/types/summary.jgl";
        String report = "resources/reports/report.jgl";
        String helper = "resources/reports/lib/greeting.jgl";
        String original = Files.readString(root.resolve(summary));
        String endpoint = Files.readString(root.resolve(report));
        var server = CliIT.command("mcp", "--project", root.toString()).start();
        try {
            output = server.inputReader();
            input = new PrintWriter(server.outputWriter(), true);
            request("initialize", "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{}}");
            input.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            var changes = CliIT.JSON.createObjectNode();
            var files = changes.putObject("files");
            files.put(summary, original + "    has greeting as Text\n");
            var failure = call("check_changes", changes.toString()).path("result");
            assertTrue(failure.path("isError").asBoolean());
            assertEquals("MISSING", failure.at("/structuredContent/error/field/reason").asText());
            assertEquals(summary, failure.at("/structuredContent/error/field/declaration/file").asText());
            assertEquals(report, failure.at("/structuredContent/file").asText());
            assertEquals("GET /reports/{name}", failure.at("/structuredContent/error/field/endpoint").asText());
            files.put(report, "import welcome from \"./lib/greeting\"\n" + endpoint.replace("label(name)", "label(name), \"greeting\": welcome"));
            files.put(helper, "let welcome as Text be \"hello\"");
            var result = call("check_changes", changes.toString()).path("result");
            assertFalse(result.path("isError").asBoolean(true));
            assertTrue(result.at("/structuredContent/ok").asBoolean());
            assertFalse(result.toString().contains("hello"));
            files.removeAll();
            files.put(report + "/mistake.jgl", "let broken be");
            assertEquals("JGL202", call("check_changes", changes.toString()).at("/result/structuredContent/error/code").asText());
            assertFalse(Files.exists(root.resolve(helper)));
            assertEquals(original, Files.readString(root.resolve(summary)));
            assertEquals(endpoint, Files.readString(root.resolve(report)));
            assertTrue(call("list_symbols", "{\"query\":\"welcome\"}").at("/result/structuredContent/symbols").isEmpty());
            for (var bad : new String[]{"{}", "{\"files\":{}}", "{\"files\":{\"types/a.jgl\":42}}",
                    "{\"files\":{\"resources/../x.jgl\":\"\"}}", "{\"files\":{\"/other.jgl\":\"\"}}",
                    "{\"files\":{\"types//a.jgl\":\"\"}}", "{\"files\":{\".git/x.jgl\":\"\"}}"}) {
                assertEquals(-32602, call("check_changes", bad).at("/error/code").intValue());
            }
            assertTrue(call("check_project", "{}").at("/result/structuredContent/ok").asBoolean());
            input.close();
            assertTrue(server.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, server.exitValue());
        } finally {
            server.destroyForcibly();
        }
    }

    /**
     * Verifies pinned-project MCP mode enforces read-only schemas, matches CLI {@code inspect}/{@code analyze}/{@code check} JSON, previews renames, and refreshes on disk changes.
     *
     * @param project temporary directory holding the copied catalog project
     * @throws Exception if process execution or protocol calls fail
     */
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
            var tools = request("tools/list", "{}").at("/result/tools");
            assertEquals(11, tools.size());
            for (var tool : tools) {
                assertFalse(tool.at("/inputSchema/properties").has("project"));
                assertTrue(tool.at("/annotations/readOnlyHint").asBoolean());
                assertFalse(tool.at("/inputSchema/additionalProperties").asBoolean(true));
            }
            assertTrue(call("check_project", "{\"path\":\"../\"}").has("error"));
            assertTrue(call("check_project", "{\"project\":\"/another\"}").has("error"));
            assertTrue(call("execute", "{}").has("error"));
            var inventory = call("list_resources", "{}").at("/result/structuredContent");
            var cli = CliIT.command("inspect", project.toString()).start();
            assertTrue(cli.waitFor(5, TimeUnit.SECONDS));
            assertEquals(CliIT.JSON.readTree(cli.getInputStream()), inventory);
            assertEquals("Summary", call("inspect_resource", "{\"name\":\"Report\"}")
                    .at("/result/structuredContent/types/0/name").asText());
            assertEquals("resources/health/health.jgl", call("explain_route", "{\"path\":\"/api/health\"}")
                    .at("/result/structuredContent/source/file").asText());
            var analysis = call("analyze_project", "{}").at("/result/structuredContent");
            var analyze = CliIT.command("analyze", project.toString()).start();
            assertEquals(CliIT.JSON.readTree(analyze.getInputStream()), analysis);
            assertTrue(analyze.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, analyze.exitValue());
            assertFalse(analysis.toString().contains("Report for "));
            assertFalse(analysis.toString().contains(project.toString()));
            var symbols = call("list_symbols", "{\"query\":\"label\"}").at("/result/structuredContent/symbols");
            assertEquals(2, symbols.size());
            assertEquals("FUNCTION", symbols.at("/0/kind").asText());
            String symbol = symbols.at("/0/id").asText();
            var args = CliIT.JSON.createObjectNode().put("symbol", symbol);
            var impact = call("analyze_impact", args.toString()).at("/result/structuredContent");
            assertEquals("GET /reports/{name}", impact.at("/affected/0/name").asText());
            assertEquals("ARGUMENTS_ONLY", impact.at("/symbol/execution").asText());
            assertEquals("IMPORT", impact.at("/references/0/relation").asText());
            assertEquals("Report", impact.at("/references/0/from/name").asText());
            assertEquals("CALL", impact.at("/references/1/relation").asText());
            assertEquals("FIELD", impact.at("/responses/0/field/kind").asText());
            assertEquals(symbol, impact.at("/responses/0/calls/0/target/id").asText());
            assertEquals("name", impact.at("/responses/0/reads/0/name").asText());
            var hierarchy = call("call_hierarchy", args.toString()).at("/result/structuredContent");
            assertEquals("GET /reports/{name}", hierarchy.at("/incoming/0/from/name").asText());
            assertEquals(0, hierarchy.path("outgoing").size());
            assertEquals(analysis.at("/calls/0"), hierarchy.at("/incoming/0"));
            assertEquals("PARAMETER", hierarchy.at("/incoming/0/arguments/0/parameter/kind").asText());
            assertEquals("INPUT", hierarchy.at("/incoming/0/arguments/0/reads/0/kind").asText());
            assertTrue(hierarchy.at("/incoming/0/arguments/0/requiredCalls").isEmpty());
            assertTrue(call("preview_rename", args.toString()).has("error"));
            assertTrue(call("preview_rename", args.put("newName", "if").toString()).at("/result/isError").asBoolean());
            var preview = call("preview_rename", args.put("newName", "heading").toString()).at("/result/structuredContent");
            assertEquals(3, preview.path("edits").size());
            assertEquals("heading", preview.at("/edits/0/newText").asText());
            for (int i = 1; i <= 2; i++) {
                assertEquals("resources/reports/report.jgl", preview.at("/edits/" + i + "/source/file").asText());
            }
            assertTrue(Files.readString(project.resolve("resources/reports/lib/labels.jgl")).contains("function label"));
            assertTrue(call("list_symbols", "{\"query\":2}").has("error"));
            assertTrue(call("list_symbols", "{\"path\":\"../\"}").has("error"));
            assertTrue(call("analyze_impact", "{\"symbol\":\"../outside.jgl:1:1\"}").at("/result/isError").asBoolean());
            Path report = project.resolve("resources/reports/report.jgl");
            String source = Files.readString(report);
            Files.writeString(report, source.replace("return {", "let lines as List of Text be []\n        for each item in [name] as List of Text\n            add label(item) to lines\n        return {"));
            var item = call("list_symbols", "{\"query\":\"item\"}").at("/result/structuredContent/symbols/0");
            assertEquals("ITERATOR", item.path("kind").asText());
            var rename = CliIT.JSON.createObjectNode().put("symbol", item.path("id").asText()).put("newName", "person");
            assertEquals(2, call("preview_rename", rename.toString()).at("/result/structuredContent/edits").size());
            assertTrue(call("preview_rename", rename.put("newName", "name").toString()).at("/result/isError").asBoolean());
            var lines = call("list_symbols", "{\"query\":\"lines\"}").at("/result/structuredContent/symbols/0");
            rename.put("symbol", lines.path("id").asText()).put("newName", "captions");
            var edits = call("preview_rename", rename.toString()).at("/result/structuredContent/edits");
            assertEquals(2, edits.size(), "The add target is a reference to the declared array");
            String imports = Files.readString(CliIT.EXAMPLES.resolve("numbers/resources/whole_numbers/whole_number.jgl"));
            Files.writeString(report, imports.replace("web resource WholeNumber", "resource Report"));
            var javaReport = call("analyze_project", "{}").at("/result/structuredContent");
            assertTrue(javaReport.path("symbols").toString().contains("\"JAVA\""));
            assertEquals("success", javaReport.at("/calls/1/guards/0/variant").asText());
            Files.writeString(report, source.replace("label(name)", "label(nmae)"));
            var typo = call("check_project", "{}").at("/result/structuredContent/error");
            assertEquals("name", typo.at("/suggestion").asText());
            assertEquals("label", typo.at("/call/name").asText());
            assertEquals("Text", typo.at("/call/parameters/0/type").asText());
            Files.writeString(report, source);
            Path consumer = project.resolve("resources/health/health.jgl");
            String health = Files.readString(consumer);
            Files.writeString(consumer, health.replace("Status", "Summary").replace("types/status", "resources/reports/types/summary"));
            Files.writeString(report, source.replace("label(name)", "42"));
            var failures = call("check_project", "{}").at("/result/structuredContent");
            assertEquals("JGL204", failures.at("/error/code").asText());
            assertEquals("resources/health/health.jgl", failures.path("file").asText());
            assertEquals("UNEXPECTED", failures.at("/error/field/reason").asText());
            assertEquals("MISSING", failures.at("/additional/0/error/field/reason").asText());
            assertEquals("resources/reports/report.jgl", failures.at("/additional/1/file").asText());
            var field = failures.at("/additional/1/error/field");
            assertEquals("WRONG_TYPE", field.path("reason").asText());
            assertEquals("label", field.path("name").asText());
            assertEquals("Text", field.path("expected").asText());
            assertEquals("Number", field.path("actual").asText());
            assertEquals("resources/reports/types/summary.jgl", field.at("/declaration/file").asText());
            var check = CliIT.command("check", "--json", project.toString()).start();
            assertEquals(CliIT.JSON.readTree(check.getInputStream()), failures);
            assertTrue(check.waitFor(5, TimeUnit.SECONDS));
            assertEquals(1, check.exitValue());
            Files.writeString(report, source);
            Files.writeString(consumer, health);
            Path file = project.resolve("resources/health/health.jgl");
            String original = Files.readString(file);
            Files.writeString(file, original.replace("true", "42"));
            assertEquals("JGL204", call("list_resources", "{}").at("/result/structuredContent/error/code").asText());
            Files.writeString(file, original);
            assertTrue(call("check_project", "{}").at("/result/structuredContent/ok").asBoolean());
            Files.move(project.resolve("resources"), project.resolve("src"));
            assertEquals("JGL202", call("check_project", "{}").at("/result/structuredContent/error/code").asText());
            input.close();
            assertTrue(server.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, server.exitValue());
        } finally {
            server.destroyForcibly();
        }
    }

    /**
     * Verifies both {@code check_changes} and {@code check_project} return the exact {@code import} fix line when a required import is missing.
     *
     * @param temp temporary directory for the scaffolded project
     * @throws Exception if process execution or protocol calls fail
     */
    @Test
    void returnsTheLineThatAddsAMissingImport(@TempDir Path temp) throws Exception {
        Path project = temp.resolve("app");
        assertEquals(0, CliIT.command("new", project.toString()).start().waitFor());
        String report = "resources/reports/report.jgl";
        String line = "import label from \"./lib/labels\"";
        String source = Files.readString(project.resolve(report)).replace(line + "\n", "");
        var server = CliIT.command("mcp", "--project", project.toString()).start();
        try {
            output = server.inputReader();
            input = new PrintWriter(server.outputWriter(), true);
            request("initialize", "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{}}");
            input.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            var changes = CliIT.JSON.createObjectNode();
            changes.putObject("files").put(report, source);
            var unsaved = call("check_changes", changes.toString()).at("/result/structuredContent");
            assertEquals(report, unsaved.path("file").asText());
            assertEquals("JGL108", unsaved.at("/error/code").asText());
            assertEquals(line, unsaved.at("/error/import").asText());
            assertTrue(call("check_project", "{}").at("/result/structuredContent/ok").asBoolean());
            Files.writeString(project.resolve(report), source);
            assertEquals(unsaved, call("check_project", "{}").at("/result/structuredContent"));
            input.close();
            assertTrue(server.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, server.exitValue());
        } finally {
            server.destroyForcibly();
        }
    }
}
