package com.kerosenelabs.jingle.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.analysis.AnalysisReport;
import com.kerosenelabs.jingle.analysis.StaticAnalysis;
import com.kerosenelabs.jingle.formatter.Formatter;
import com.kerosenelabs.jingle.jsonrpc.JsonRpc;
import com.kerosenelabs.jingle.project.Sources;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Read-only Model Context Protocol (MCP) server speaking newline-delimited JSON-RPC 2.0 over stdio
 * (protocol version {@value #PROTOCOL_VERSION}, maximum input line size 8 MiB).
 *
 * <p>Resolves the Jingle application directory independently on every tool call unless the operator
 * pinned a project root at startup via the constructor.
 */
public final class McpServer {
    private static final String PROTOCOL_VERSION = "2025-11-25";
    static final int MAX_LINE_BYTES = 8 * 1024 * 1024;
    private static final Argument PROJECT = Argument.text("project",
            "Absolute local path to the Jingle application directory containing resources/. Supply it on every call.", true);
    private static final Argument NAME = Argument.text("name", "Resource name, such as Report.", true);
    private static final Argument PATH = Argument.text("path", "Mounted route template, such as /api/reports/{name}.", true);
    private static final Argument METHOD = Argument.text("method", "HTTP method, default GET.", false);
    private static final Argument QUERY = Argument.text("query", "Case-sensitive substring of a declaration name.", false);
    private static final Argument SYMBOL = Argument.text("symbol", "Exact declaration id from list_symbols.", true);
    private static final Argument NEW_NAME = Argument.text("newName", "Proposed Jingle identifier.", true);
    private static final Argument FILES = new Argument("files", true, Map.of(
            "type", "object", "minProperties", 1,
            "description", "Complete proposed file contents keyed by project-relative paths under resources/ or types/.",
            "propertyNames", Map.of("pattern", "^(resources|types)/.+[.]jgl$"),
            "additionalProperties", Map.of("type", "string")), McpServer::validFiles);

    private static final List<Tool> TOOLS = List.of(
            new Tool("check_project", "Check saved files and report warnings or source diagnostics."),
            new Tool("check_changes", "Check proposed additions or replacements in memory. No files are written.", FILES),
            new Tool("format_source", "Return canonically formatted contents for proposed .jgl files without writing files.", FILES),
            new Tool("list_resources", "List resources, exposed types and checked routes."),
            new Tool("inspect_resource", "Show a resource by name, including routes and owned types.", NAME),
            new Tool("explain_route", "Look up a method and mounted route template, including source and inputs.", PATH, METHOD),
            new Tool("list_symbols", "Find declarations by optional case-sensitive name substring. Use the returned id as symbol.", QUERY),
            new Tool("analyze_project", "List checked symbols, signatures, effects, references, calls and unused declarations."),
            new Tool("analyze_impact", "Show a symbol's direct references, execution constraints and transitive dependents.", SYMBOL),
            new Tool("call_hierarchy", "Show direct incoming and outgoing calls with argument dependencies and branch conditions.", SYMBOL),
            new Tool("preview_rename", "Check a rename and return proposed edits without writing files.", SYMBOL, NEW_NAME));

    /**
     * Validates that {@code files} is a non-empty JSON object mapping safe project-relative paths
     * under {@code resources/} or {@code types/} to string contents.
     *
     * @param files candidate {@code files} argument node
     * @return {@code true} if every entry key and value satisfies the source-file constraints
     */
    private static boolean validFiles(JsonNode files) {
        if (!files.isObject() || files.isEmpty()) return false;
        for (var entry : files.properties()) {
            String path = entry.getKey();
            if (!entry.getValue().isTextual() || !Sources.relativeSource(path)
                    || !(path.startsWith("resources/") || path.startsWith("types/"))) return false;
        }
        return true;
    }

    /**
     * Schema and validator definition for a single MCP tool argument.
     *
     * @param name     JSON property name
     * @param required whether the argument must be present
     * @param schema   JSON Schema snippet describing the argument
     * @param valid    predicate validating the argument value at runtime
     */
    private record Argument(String name, boolean required, Map<String, Object> schema, Predicate<JsonNode> valid) {
        /**
         * Creates a non-empty string argument definition.
         *
         * @param name        JSON property name
         * @param description human-readable schema description
         * @param required    whether the argument is required
         * @return configured string {@link Argument}
         */
        static Argument text(String name, String description, boolean required) {
            return new Argument(name, required, Map.of("type", "string", "minLength", 1, "description", description),
                    value -> value.isTextual() && !value.textValue().isEmpty());
        }
    }

    /**
     * Metadata, input validation, and JSON Schema descriptor for one read-only MCP tool.
     *
     * @param name        MCP tool name
     * @param description human-readable tool summary
     * @param arguments   accepted arguments in schema order
     */
    private record Tool(String name, String description, List<Argument> arguments) {
        /**
         * Creates a tool descriptor from vararg {@link Argument} definitions.
         *
         * @param name        MCP tool name
         * @param description human-readable tool summary
         * @param arguments   accepted arguments
         */
        Tool(String name, String description, Argument... arguments) {
            this(name, description, List.of(arguments));
        }

        /**
         * Returns a copy of this tool with the required {@code project} path argument prepended.
         *
         * @return project-scoped tool definition
         */
        Tool withProject() {
            var scoped = new ArrayList<Argument>();
            scoped.add(PROJECT);
            scoped.addAll(arguments);
            return new Tool(name, description, List.copyOf(scoped));
        }

        /**
         * Verifies that {@code args} is a JSON object containing every required argument, no unknown
         * properties, and values accepted by each argument's validator.
         *
         * @param args incoming tool arguments object
         * @return {@code true} if {@code args} strictly conforms to this tool's schema
         */
        boolean accepts(JsonNode args) {
            if (!args.isObject()) return false;
            int count = 0;
            for (var argument : arguments) {
                var value = args.get(argument.name());
                if (value == null && !argument.required()) continue;
                if (value == null || !argument.valid().test(value)) return false;
                count++;
            }
            return count == args.size();
        }

        /**
         * Serializes this tool into the MCP {@code tools/list} descriptor object with
         * {@code readOnlyHint=true} and {@code openWorldHint=false}.
         *
         * @return MCP tool descriptor map
         */
        Map<String, Object> descriptor() {
            var properties = new LinkedHashMap<String, Object>();
            for (var arg : arguments) properties.put(arg.name(), arg.schema());
            var required = arguments.stream().filter(Argument::required).map(Argument::name).toList();
            return Map.of("name", name, "description", description,
                    "inputSchema", Map.of("type", "object", "properties", properties,
                            "required", required, "additionalProperties", false),
                    "annotations", Map.of("readOnlyHint", true, "openWorldHint", false));
        }
    }

    private final ObjectMapper json;
    private final JsonRpc rpc;
    private final Path pinnedRoot;
    private final List<Tool> tools;
    private final String version;
    private boolean initialized;
    private boolean ready;

    /**
     * Creates an MCP server instance for read-only Jingle analysis and inspection tools.
     *
     * @param json    Jackson object mapper for JSON-RPC payloads
     * @param root    optional pinned project directory; when {@code null}, tools accept a {@code project} parameter
     * @param version server version reported during MCP initialization
     * @throws IOException if {@code root} cannot be resolved or is not a directory
     */
    public McpServer(ObjectMapper json, Path root, String version) throws IOException {
        this.json = json;
        this.rpc = new JsonRpc(json);
        this.version = Objects.requireNonNull(version);
        pinnedRoot = root == null ? null : root.toRealPath();
        if (pinnedRoot != null && !java.nio.file.Files.isDirectory(pinnedRoot)) {
            throw new IOException("Expected a project directory.");
        }
        tools = pinnedRoot == null ? TOOLS.stream().map(Tool::withProject).toList() : TOOLS;
    }

    /**
     * Reads newline-delimited JSON-RPC 2.0 requests from {@code in} and writes responses to {@code out} until EOF.
     *
     * @param in  client-to-server input stream
     * @param out server-to-client output stream
     * @throws IOException if stream reading or writing fails
     */
    public void listen(InputStream in, OutputStream out) throws IOException {
        var buffer = new ByteArrayOutputStream(4096);
        boolean oversized = false;
        while (true) {
            int b = in.read();
            if (b < 0 && buffer.size() == 0 && !oversized) break;
            if (b >= 0 && b != '\n') {
                if (!oversized) {
                    if (buffer.size() >= MAX_LINE_BYTES) {
                        oversized = true;
                        buffer.reset();
                    } else {
                        buffer.write(b);
                    }
                }
                continue;
            }
            JsonNode reply;
            if (oversized) {
                reply = rpc.error(null, -32600, "Request exceeds maximum size");
                oversized = false;
            } else {
                byte[] bytes = buffer.toByteArray();
                buffer.reset();
                int len = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
                try {
                    String line = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, 0, len))
                            .toString();
                    reply = dispatch(json.readTree(line));
                } catch (CharacterCodingException | JsonProcessingException e) {
                    reply = rpc.error(null, -32700, "Parse error");
                }
            }
            if (reply != null) {
                out.write(json.writeValueAsBytes(reply));
                out.write('\n');
                out.flush();
            }
            if (b < 0) break;
        }
    }

    /**
     * Validates and dispatches a single JSON-RPC 2.0 MCP message.
     *
     * <p>Handles {@code initialize}, {@code notifications/initialized}, {@code ping},
     * {@code tools/list}, and {@code tools/call}. Returns JSON-RPC errors {@code -32600} for invalid
     * requests or uninitialized sessions, {@code -32601} for unknown methods, and {@code -32602} for
     * unknown tools or invalid parameters/project paths.
     *
     * @param request decoded JSON-RPC message node
     * @return JSON-RPC response node, or {@code null} for notifications
     */
    private JsonNode dispatch(JsonNode request) {
        JsonNode id = request.get("id");
        if (!"2.0".equals(request.path("jsonrpc").asText()) || !request.path("method").isTextual()
                || id != null && !id.isTextual() && !id.isIntegralNumber()) {
            return rpc.error(null, -32600, "Invalid request");
        }
        String method = request.get("method").asText();
        if (id == null) {
            if (initialized && method.equals("notifications/initialized")) ready = true;
            return null;
        }
        var params = request.path("params");
        if (method.equals("ping")) return rpc.result(id, Map.of());
        if (method.equals("initialize") && !initialized) {
            if (!params.path("protocolVersion").isTextual()) return rpc.error(id, -32602, "Missing protocolVersion");
            initialized = true;
            return rpc.result(id, Map.of("protocolVersion", PROTOCOL_VERSION, "capabilities", Map.of("tools", Map.of()),
                    "serverInfo", Map.of("name", "jingle", "version", version)));
        }
        if (!ready) return rpc.error(id, -32600, "Initialize the session first.");
        if (method.equals("tools/list")) return rpc.result(id, Map.of("tools", tools.stream().map(Tool::descriptor).toList()));
        if (!method.equals("tools/call")) return rpc.error(id, -32601, "Method not found");

        String name = params.path("name").asText();
        Tool tool = tools.stream().filter(t -> t.name().equals(name)).findFirst().orElse(null);
        if (tool == null) return rpc.error(id, -32602, "Unknown tool");
        var args = params.has("arguments") ? params.get("arguments") : json.createObjectNode();
        if (!tool.accepts(args)) {
            return rpc.error(id, -32602, "Invalid tool arguments");
        }
        Path root = pinnedRoot;
        if (root == null) {
            try {
                root = Path.of(args.get("project").textValue());
            } catch (InvalidPathException invalid) {
                return rpc.error(id, -32602, "Invalid project directory.");
            }
            if (!root.isAbsolute() || root.getParent() == null || !root.equals(root.normalize())) {
                return rpc.error(id, -32602, "Use an absolute project directory without . or .. segments.");
            }
        }
        try {
            if (!java.nio.file.Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return toolResult(id, Map.of("error", "Project directory unavailable."), true);
            }
            if (name.equals("format_source")) {
                var formatted = new LinkedHashMap<String, Object>();
                int changedCount = 0;
                for (var file : args.get("files").properties()) {
                    String original = file.getValue().textValue();
                    String result = Formatter.format(original);
                    boolean changed = !original.equals(result);
                    if (changed) changedCount++;
                    formatted.put(file.getKey(), Map.of("formatted", result, "changed", changed));
                }
                return toolResult(id, Map.of("files", formatted, "changedCount", changedCount), false);
            }
            var buffers = new LinkedHashMap<String, String>();
            if (name.equals("check_changes")) {
                for (var file : args.get("files").properties()) buffers.put(file.getKey(), file.getValue().textValue());
            }
            var snapshot = Sources.loadProject(root, buffers);
            if (!name.equals("list_resources") && !name.equals("inspect_resource") && !name.equals("explain_route")) {
                return analyze(id, name, args, snapshot);
            }
            var view = Inspection.of(snapshot.program());
            Object answer = switch (name) {
                case "list_resources" -> view;
                case "inspect_resource" -> view.resource(args.get("name").asText());
                case "explain_route" -> view.routes().stream()
                        .filter(r -> r.method().equals(args.path("method").asText("GET")))
                        .filter(r -> r.path().equals(args.get("path").asText())).findFirst().orElse(null);
                default -> throw new AssertionError(name);
            };
            return answer == null ? toolResult(id, Map.of("error", "No matching resource or route."), true)
                    : toolResult(id, answer, false);
        } catch (SourceError e) {
            return toolResult(id, AnalysisReport.failure(e), true);
        } catch (IOException e) {
            return toolResult(id, Map.of("error", "Cannot read project sources."), true);
        }
    }

    /**
     * Executes static-analysis MCP tools ({@code check_project}, {@code check_changes},
     * {@code analyze_project}, {@code list_symbols}, {@code analyze_impact}, {@code call_hierarchy},
     * and {@code preview_rename}) against a loaded snapshot.
     *
     * @param id       JSON-RPC request ID
     * @param name     MCP tool name
     * @param args     validated tool arguments
     * @param snapshot loaded project snapshot
     * @return MCP {@code tools/call} response node
     */
    private JsonNode analyze(JsonNode id, String name, JsonNode args, Sources.Snapshot snapshot) {
        var analysis = new StaticAnalysis(snapshot.program());
        var report = new AnalysisReport(analysis);
        switch (name) {
            case "check_project", "check_changes" -> {
                return toolResult(id, analysis.warnings().isEmpty() ? Map.of("ok", true)
                        : Map.of("ok", true, "warnings", report.warnings()), false);
            }
            case "analyze_project" -> { return toolResult(id, report.inventory(), false); }
            case "list_symbols" -> {
                return toolResult(id, Map.of("symbols", report.symbols(args.path("query").asText(""))), false);
            }
        }
        String key = args.path("symbol").asText();
        var match = analysis.model().symbols().stream().filter(s -> AnalysisReport.identifier(s).equals(key)).findFirst();
        if (match.isEmpty()) {
            return toolResult(id, Map.of("error", "Unknown symbol. Get a current id from list_symbols."), true);
        }
        var symbol = match.get();
        try {
            Object result = switch (name) {
                case "analyze_impact" -> report.impact(symbol);
                case "call_hierarchy" -> report.hierarchy(symbol);
                case "preview_rename" -> report.preview(snapshot, symbol, args.path("newName").asText());
                default -> throw new AssertionError(name);
            };
            return toolResult(id, result, false);
        } catch (IllegalArgumentException invalid) {
            return toolResult(id, Map.of("error", invalid.getMessage()), true);
        }
    }

    /**
     * Wraps {@code data} in an MCP {@code tools/call} result containing both serialized JSON text
     * content and {@code structuredContent}.
     *
     * @param id     JSON-RPC request ID
     * @param data   payload object to return
     * @param failed {@code true} to set {@code isError} on the tool result
     * @return JSON-RPC result node
     */
    private JsonNode toolResult(JsonNode id, Object data, boolean failed) {
        return rpc.result(id, Map.of("content", List.of(Map.of("type", "text", "text", json.valueToTree(data).toString())),
                "structuredContent", data, "isError", failed));
    }
}
