package com.kerosenelabs.jingle.jsonrpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonRpcTest {
    private final ObjectMapper json = new ObjectMapper();
    private final JsonRpc rpc = new JsonRpc(json);

    @Test
    void keepsExplicitNullsForShutdownAndParseFailures() throws Exception {
        assertEquals(json.readTree("""
                {"jsonrpc":"2.0","id":"done","result":null}
                """), rpc.result(json.valueToTree("done"), null));
        assertEquals(json.readTree("""
                {"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"Parse error"}}
                """), rpc.error(null, -32700, "Parse error"));
    }
}
