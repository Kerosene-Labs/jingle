package com.kerosenelabs.jingle.jsonrpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Minimal builder for JSON-RPC 2.0 response envelopes.
 *
 * <p>Transport framing, request dispatch, and session lifecycle are owned by each calling protocol
 * (such as the LSP or MCP server).</p>
 */
public final class JsonRpc {
    private final ObjectMapper json;

    /**
     * Creates a JSON-RPC 2.0 response builder using the given Jackson mapper.
     *
     * @param json object mapper for serializing result values
     */
    public JsonRpc(ObjectMapper json) {
        this.json = json;
    }

    /**
     * Builds a JSON-RPC 2.0 success response node.
     *
     * @param id    request identifier
     * @param value result payload to serialize
     * @return JSON-RPC response object
     */
    public JsonNode result(JsonNode id, Object value) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        return response.set("result", json.valueToTree(value));
    }

    /**
     * Builds a JSON-RPC 2.0 error response node.
     *
     * @param id      request identifier, or {@code null} for parse/invalid-request errors
     * @param code    JSON-RPC error code
     * @param message human-readable error message
     * @return JSON-RPC error object
     */
    public JsonNode error(JsonNode id, int code, String message) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        response.putObject("error").put("code", code).put("message", message);
        return response;
    }
}
