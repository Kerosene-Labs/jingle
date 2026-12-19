package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** A single stdio session is bound to its launch directory. No tool accepts a filesystem path. */
final class McpServer {
    private static final String VERSION = "2025-11-25";
    private static final List<Tool> TOOLS = List.of(
            new Tool("check_project", "Check the project on disk and report the first diagnostic.", null),
            new Tool("list_resources", "List resources, exposed types and checked GET routes.", null),
            new Tool("inspect_resource", "Show a resource by name, including routes and owned types.", "name"),
            new Tool("explain_route", "Look up an exact GET route template, including its source and inputs.", "path"));

    private record Tool(String name, String description, String argument) {
        Map<String, Object> descriptor() {
            var properties = argument == null ? Map.of() : Map.of(argument, Map.of("type", "string", "minLength", 1));
            return Map.of("name", name, "description", description,
                    "inputSchema", Map.of("type", "object", "properties", properties,
                            "required", argument == null ? List.of() : List.of(argument), "additionalProperties", false),
                    "annotations", Map.of("readOnlyHint", true, "openWorldHint", false));
        }
    }

    private final ObjectMapper json;
    private final Path root;
    private boolean initialized;
    private boolean ready;

    McpServer(ObjectMapper json, Path root) throws IOException {
        this.json = json;
        this.root = root.toRealPath();
        if (!java.nio.file.Files.isDirectory(this.root)) throw new IOException("Expected a project directory.");
    }

    void listen(InputStream in, PrintStream out) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            JsonNode reply;
            try {
                reply = dispatch(json.readTree(line));
            } catch (JsonProcessingException e) {
                reply = error(null, -32700, "Parse error");
            }
            if (reply != null) {
                out.write(json.writeValueAsBytes(reply));
                out.write('\n');
                out.flush();
            }
        }
    }

    private JsonNode dispatch(JsonNode request) {
        JsonNode id = request.get("id");
        if (!"2.0".equals(request.path("jsonrpc").asText()) || !request.path("method").isTextual()
                || id != null && !id.isTextual() && !id.isIntegralNumber()) {
            return error(null, -32600, "Invalid request");
        }
        String method = request.get("method").asText();
        if (id == null) {
            if (initialized && method.equals("notifications/initialized")) ready = true;
            return null;
        }
        var params = request.path("params");
        if (method.equals("ping")) return result(id, Map.of());
        if (method.equals("initialize") && !initialized) {
            if (!params.path("protocolVersion").isTextual()) return error(id, -32602, "Missing protocolVersion");
            initialized = true;
            return result(id, Map.of("protocolVersion", VERSION, "capabilities", Map.of("tools", Map.of()),
                    "serverInfo", Map.of("name", "jingle", "version", Main.class.getPackage().getImplementationVersion())));
        }
        if (!ready) return error(id, -32600, "Initialize the session first.");
        if (method.equals("tools/list")) return result(id, Map.of("tools", TOOLS.stream().map(Tool::descriptor).toList()));
        if (!method.equals("tools/call")) return error(id, -32601, "Method not found");

        String name = params.path("name").asText();
        Tool tool = TOOLS.stream().filter(t -> t.name().equals(name)).findFirst().orElse(null);
        if (tool == null) return error(id, -32602, "Unknown tool");
        var args = params.has("arguments") ? params.get("arguments") : json.createObjectNode();
        String key = tool.argument();
        if (!args.isObject() || args.size() != (key == null ? 0 : 1)
                || key != null && (!args.path(key).isTextual() || args.path(key).asText().isEmpty())) {
            return error(id, -32602, "Invalid tool arguments");
        }
        try {
            if (!java.nio.file.Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return toolResult(id, Map.of("error", "Project directory unavailable."), true);
            }
            var view = Sources.inspect(root);
            Object answer = switch (name) {
                case "check_project" -> Map.of("ok", true);
                case "list_resources" -> view;
                case "inspect_resource" -> view.resource(args.get("name").asText());
                case "explain_route" -> view.routes().stream()
                        .filter(r -> r.path().equals(args.get("path").asText())).findFirst().orElse(null);
                default -> throw new AssertionError(name);
            };
            return answer == null ? toolResult(id, Map.of("error", "No matching resource or route."), true)
                    : toolResult(id, answer, false);
        } catch (SourceError e) {
            return toolResult(id, Map.of("file", e.file(), "error", e.diagnostic()), true);
        } catch (IOException e) {
            return toolResult(id, Map.of("error", "Cannot read project sources."), true);
        }
    }

    private JsonNode toolResult(JsonNode id, Object data, boolean failed) {
        return result(id, Map.of("content", List.of(Map.of("type", "text", "text", json.valueToTree(data).toString())),
                "structuredContent", data, "isError", failed));
    }

    private JsonNode result(JsonNode id, Object value) {
        return json.valueToTree(Map.of("jsonrpc", "2.0", "id", id, "result", value));
    }

    private JsonNode error(JsonNode id, int code, String message) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        response.putObject("error").put("code", code).put("message", message);
        return response;
    }
}
