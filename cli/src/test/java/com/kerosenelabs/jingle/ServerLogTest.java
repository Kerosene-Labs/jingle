package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.kindling.HttpRequest;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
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
        var request = new HttpRequest(new ByteArrayInputStream(
                "GET /sentinel?token=sentinel HTTP/1.1\r\nAuthorization: Bearer sentinel\r\n\r\n".getBytes(StandardCharsets.US_ASCII)));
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
    void transportFailuresOmitMessagesAndSeparateUnusedConnections() {
        var log = log(ServerLog.Format.TEXT);
        log.connectionFailed("a", "write", new SocketException("sentinel"));
        log.connectionFailed("b", "read", new EOFException("sentinel"));
        log.malformedRequest("c", 400, new IllegalArgumentException("sentinel"));
        log.workerFailed("d", new OutOfMemoryError("sentinel"));
        var lines = output.toString().lines().toList();
        assertTrue(lines.get(0).contains(" WARN  connection_failed id=a phase=write error=java.net.SocketException at="), lines.get(0));
        assertTrue(lines.get(1).contains(" INFO  connection_failed id=b phase=read error=java.io.EOFException"), lines.get(1));
        assertTrue(lines.get(2).contains(" WARN  malformed_request id=c status=400 error=java.lang.IllegalArgumentException"), lines.get(2));
        assertTrue(lines.get(3).contains(" ERROR worker_failed id=d status=500 code=internal_error error=java.lang.OutOfMemoryError"), lines.get(3));
        assertFalse(output.toString().contains("sentinel"));
    }
}
