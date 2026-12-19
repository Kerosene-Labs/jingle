package com.kerosenelabs.jingle.jsonrpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** JSON-RPC 2.0 responses. Each protocol owns its framing and session lifecycle. */
public final class JsonRpc {
    private final ObjectMapper json;

    public JsonRpc(ObjectMapper json) {
        this.json = json;
    }

    public JsonNode result(JsonNode id, Object value) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        return response.set("result", json.valueToTree(value));
    }

    public JsonNode error(JsonNode id, int code, String message) {
        var response = json.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        response.putObject("error").put("code", code).put("message", message);
        return response;
    }
}
