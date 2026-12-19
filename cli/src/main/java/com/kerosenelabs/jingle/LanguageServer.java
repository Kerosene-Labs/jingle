package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A synchronous LSP server. Full-document sync keeps highlighting independent of the filesystem. */
final class LanguageServer {
    private static final List<String> LEGEND = List.of("keyword", "type", "string", "number",
            "comment", "variable", "operator", "enumMember");
    private static final int MAX_FRAME = 8 * 1024 * 1024;
    private final Map<String, String> documents = new HashMap<>();
    private final ObjectMapper json;
    private boolean initialized;
    private boolean shutdown;

    LanguageServer(ObjectMapper json) {
        this.json = json;
    }

    int listen(InputStream input, OutputStream output) throws IOException {
        var stream = new BufferedInputStream(input);
        while (true) {
            byte[] frame = readFrame(stream);
            if (frame == null) {
                return shutdown ? 0 : 1;
            }
            JsonNode message;
            try {
                message = json.readTree(frame);
            } catch (JsonProcessingException e) {
                send(output, error(null, -32700, "Invalid JSON"));
                continue;
            }
            String method = message.path("method").asText("");
            JsonNode id = message.get("id");
            if (method.equals("exit")) {
                return shutdown ? 0 : 1;
            }
            if (id == null) {
                if (initialized && !shutdown) {
                    notify(method, message.path("params"));
                }
                continue;
            }
            if (shutdown || method.equals("initialize") && initialized) {
                send(output, error(id, -32600, "Invalid server state"));
            } else if (method.equals("initialize")) {
                initialized = true;
                var provider = Map.of("full", true, "legend",
                        Map.of("tokenTypes", LEGEND, "tokenModifiers", List.of()));
                var capabilities = Map.of("textDocumentSync", 1, "semanticTokensProvider", provider);
                send(output, result(id, Map.of("capabilities", capabilities)));
            } else if (!initialized) {
                send(output, error(id, -32002, "Server not initialized"));
            } else if (method.equals("shutdown")) {
                shutdown = true;
                documents.clear();
                send(output, result(id, null));
            } else if (method.equals("textDocument/semanticTokens/full")) {
                String uri = message.path("params").path("textDocument").path("uri").asText();
                String source = documents.get(uri);
                if (source == null) {
                    send(output, error(id, -32602, "Document is not open"));
                } else {
                    send(output, result(id, Map.of("data", highlight(source))));
                }
            } else {
                send(output, error(id, -32601, "Method not supported"));
            }
        }
    }

    private void notify(String method, JsonNode params) {
        JsonNode document = params.path("textDocument");
        if (!document.path("uri").isTextual()) {
            return;
        }
        String uri = document.get("uri").textValue();
        switch (method) {
            case "textDocument/didOpen" -> {
                if (document.path("text").isTextual()) {
                    documents.put(uri, document.get("text").textValue());
                }
            }
            case "textDocument/didChange" -> {
                for (JsonNode change : params.path("contentChanges")) {
                    if (!change.has("range") && change.path("text").isTextual()) {
                        documents.replace(uri, change.get("text").textValue());
                    }
                }
            }
            case "textDocument/didClose" -> documents.remove(uri);
        }
    }

    private ArrayNode highlight(String source) {
        var data = json.createArrayNode();
        int lastLine = 0;
        int lastColumn = 0;
        for (var token : Lexer.scan(source)) {
            String style = switch (token.kind()) {
                case KEYWORD -> "keyword";
                case TYPE -> "type";
                case STRING -> "string";
                case INTEGER -> "number";
                case COMMENT -> "comment";
                case NAME -> switch (token.text()) {
                    case "function", "returns", "resource", "type", "has" -> "keyword";
                    default -> "variable";
                };
                case SYMBOL -> token.text().equals("+") ? "operator" : null;
                case BOOLEAN -> "enumMember";
                default -> null;
            };
            if (style == null) {
                continue;
            }
            int lines = token.line() - lastLine;
            int columns = lines == 0 ? token.column() - lastColumn : token.column();
            data.add(lines).add(columns).add(token.text().length()).add(LEGEND.indexOf(style)).add(0);
            lastLine = token.line();
            lastColumn = token.column();
        }
        return data;
    }

    private JsonNode result(JsonNode id, Object value) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        return response.set("result", json.valueToTree(value));
    }

    private JsonNode error(JsonNode id, int code, String message) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        response.putObject("error").put("code", code).put("message", message);
        return response;
    }

    private void send(OutputStream output, JsonNode response) throws IOException {
        byte[] bytes = json.writeValueAsBytes(response);
        output.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        output.write(bytes);
        output.flush();
    }

    private static byte[] readFrame(InputStream input) throws IOException {
        var header = new StringBuilder();
        while (header.length() < 8192) {
            int b = input.read();
            if (b == -1) {
                if (header.isEmpty()) {
                    return null;
                }
                throw new EOFException("Truncated LSP header");
            }
            header.append((char) b);
            if (b == '\n' && header.length() >= 4 && header.substring(header.length() - 4).equals("\r\n\r\n")) {
                int length = -1;
                for (String line : header.toString().split("\r\n")) {
                    String[] pair = line.split(":", 2);
                    if (pair.length == 2 && pair[0].equalsIgnoreCase("Content-Length")) {
                        String size = pair[1].trim();
                        if (length >= 0 || !size.matches("[0-9]{1,8}")) {
                            throw new IOException("Invalid LSP content length");
                        }
                        length = Integer.parseInt(size);
                    }
                }
                if (length < 1 || length > MAX_FRAME) {
                    throw new IOException("Missing or out-of-range LSP content length");
                }
                byte[] frame = input.readNBytes(length);
                if (frame.length != length) {
                    throw new EOFException("Truncated LSP message");
                }
                return frame;
            }
        }
        throw new IOException("LSP header is too large");
    }
}
