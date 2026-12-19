package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.kindling.HttpRequest;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.SocketException;

import static org.junit.jupiter.api.Assertions.*;

class ServerLogTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private ServerLog log(ServerLog.Format format) {
        return new ServerLog(new PrintStream(output, true), format, JSON);
    }

    @Test
    void unexpectedFailuresAreTraceableWithoutTheirMessage() throws Exception {
        var server = new LocalServer(target -> {
            throw new IllegalStateException("sentinel " + target);
        }, JSON, log(ServerLog.Format.JSON));
        var request = new HttpRequest(new BufferedReader(new StringReader(
                "GET /sentinel?token=sentinel HTTP/1.1\r\nAuthorization: Bearer sentinel\r\n\r\n")));
        String response = server.handle(request).toString();
        var entry = JSON.readTree(output.toString());
        assertEquals("ERROR", entry.path("level").asText());
        assertEquals(500, entry.path("status").asInt());
        assertEquals("internal_error", entry.path("code").asText());
        assertEquals("java.lang.IllegalStateException", entry.path("error").asText());
        assertTrue(entry.path("at").asText().startsWith(getClass().getName()));
        var body = JSON.readTree(response.substring(response.indexOf("\r\n\r\n")));
        assertEquals("internal_error", body.path("code").asText());
        assertEquals(entry.path("id"), body.path("requestId"));
        assertFalse((output + response).contains("sentinel"), output + response);
    }

    @Test
    void workerFailuresDistinguishConnectionsRequestsAndDefects() {
        var log = log(ServerLog.Format.TEXT);
        log.connectionFailed("a", new RuntimeException(new SocketException("sentinel")));
        log.connectionFailed("b", new IllegalArgumentException("sentinel"));
        log.connectionFailed("c", new OutOfMemoryError("sentinel"));
        var lines = output.toString().lines().toList();
        assertTrue(lines.get(0).contains(" WARN  connection_failed id=a error=java.net.SocketException at="), lines.get(0));
        assertTrue(lines.get(1).contains(" WARN  unreadable_request id=b error=java.lang.IllegalArgumentException"), lines.get(1));
        assertTrue(lines.get(2).contains(" ERROR worker_failed id=c error=java.lang.OutOfMemoryError"), lines.get(2));
        assertFalse(output.toString().contains("sentinel"));
    }
}
