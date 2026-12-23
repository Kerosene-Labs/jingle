package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kerosenelabs.jingle.jsonrpc.JsonRpc;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Synchronous Language Server Protocol (LSP) server over {@code Content-Length}-framed stdio streams
 * (maximum frame size 8 MiB).
 *
 * <p>Each incoming request observes the latest full-document {@link Workspace} snapshot. Lifecycle
 * transitions follow standard LSP semantics: {@code initialize} must precede requests (otherwise
 * error {@code -32002}), and {@code shutdown} must precede {@code exit}/EOF for a zero exit status.
 */
public final class LanguageServer {
    private static final int MAX_FRAME = 8 * 1024 * 1024;
    private final Workspace workspace = new Workspace();
    private final ObjectMapper json;
    private final JsonRpc rpc;
    private boolean initialized;
    private boolean shutdown;

    /**
     * Creates an LSP server instance using the supplied Jackson {@link ObjectMapper}.
     *
     * @param json object mapper for LSP message serialization and deserialization
     */
    public LanguageServer(ObjectMapper json) {
        this.json = json;
        this.rpc = new JsonRpc(json);
    }

    /**
     * Runs the synchronous LSP message loop over {@code Content-Length}-framed streams until EOF or {@code exit}.
     *
     * @param input  client-to-server byte stream
     * @param output server-to-client byte stream
     * @return {@code 0} if {@code shutdown} preceded exit/EOF, otherwise {@code 1}
     * @throws IOException if reading or framing fails
     */
    public int listen(InputStream input, OutputStream output) throws IOException {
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
                send(output, rpc.error(null, -32700, "Invalid JSON"));
                continue;
            }
            String method = message.path("method").asText("");
            JsonNode id = message.get("id");
            if (method.equals("exit")) {
                return shutdown ? 0 : 1;
            }
            if (id == null) {
                if (initialized && !shutdown) {
                    for (var publication : workspace.update(method, message.path("params"))) {
                        ObjectNode params = json.valueToTree(publication);
                        if (publication.version() == null) params.remove("version");
                        var notification = json.createObjectNode().put("jsonrpc", "2.0")
                                .put("method", "textDocument/publishDiagnostics");
                        notification.set("params", params);
                        send(output, notification);
                    }
                }
                continue;
            }
            if (shutdown || method.equals("initialize") && initialized) {
                send(output, rpc.error(id, -32600, "Invalid server state"));
            } else if (method.equals("initialize")) {
                initialized = true;
                workspace.initialize(message.path("params"));
                send(output, rpc.result(id, Map.of("capabilities", TextDocumentService.capabilities())));
            } else if (!initialized) {
                send(output, rpc.error(id, -32002, "Server not initialized"));
            } else if (method.equals("shutdown")) {
                shutdown = true;
                send(output, rpc.result(id, null));
            } else {
                send(output, request(method, id, message.path("params")));
            }
        }
    }

    /**
     * Dispatches a single initialized LSP request ({@code workspace/symbol}, {@code textDocument/*},
     * or {@code callHierarchy/*}) and wraps the result or error as a JSON-RPC response.
     *
     * @param method LSP method name
     * @param id     JSON-RPC request ID
     * @param params request parameters object
     * @return JSON-RPC result or error response ({@code -32601} unsupported, {@code -32602} invalid params)
     */
    private JsonNode request(String method, JsonNode id, JsonNode params) {
        if (method.equals("workspace/symbol")) {
            if (!params.path("query").isTextual()) return rpc.error(id, -32602, "Expected a symbol query.");
            return rpc.result(id, TextDocumentService.search(workspace.snapshots(), params.path("query").textValue()));
        }
        if (!method.startsWith("textDocument/") && !method.startsWith("callHierarchy/")) {
            return rpc.error(id, -32601, "Method not supported");
        }
        String uri = method.startsWith("callHierarchy/") ? params.at("/item/data").asText("")
                : params.at("/textDocument/uri").asText("");
        var document = workspace.document(uri);
        if (document == null) return rpc.error(id, -32602, "Document is not open");
        var service = new TextDocumentService(document, workspace.snapshot(document));
        try {
            return rpc.result(id, service.request(method, params));
        } catch (IllegalArgumentException invalid) {
            return rpc.error(id, -32602, invalid.getMessage());
        } catch (UnsupportedOperationException unsupported) {
            return rpc.error(id, -32601, "Method not supported");
        }
    }

    /**
     * Serializes {@code response} with a {@code Content-Length} header and flushes it to {@code output}.
     *
     * @param output   server-to-client byte stream
     * @param response JSON-RPC message node
     * @throws IOException if writing or flushing fails
     */
    private void send(OutputStream output, JsonNode response) throws IOException {
        byte[] bytes = json.writeValueAsBytes(response);
        output.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        output.write(bytes);
        output.flush();
    }

    /**
     * Reads one {@code Content-Length}-framed LSP payload from {@code input}.
     *
     * @param input client-to-server byte stream
     * @return raw JSON payload bytes, or {@code null} on clean EOF before any header bytes
     * @throws EOFException if EOF occurs mid-header or mid-payload
     * @throws IOException  if headers exceed 8192 bytes or {@code Content-Length} is invalid
     */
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
                int length = contentLength(header.toString());
                byte[] frame = input.readNBytes(length);
                if (frame.length != length) {
                    throw new EOFException("Truncated LSP message");
                }
                return frame;
            }
        }
        throw new IOException("LSP header is too large");
    }

    /**
     * Parses and validates the single {@code Content-Length} header value from an LSP header block.
     *
     * @param header raw CRLF-delimited HTTP-style header block
     * @return positive payload byte length not exceeding {@value #MAX_FRAME}
     * @throws IOException if {@code Content-Length} is missing, duplicated, non-numeric, or out of range
     */
    private static int contentLength(String header) throws IOException {
        int length = -1;
        for (String line : header.split("\r\n")) {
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
        return length;
    }
}
