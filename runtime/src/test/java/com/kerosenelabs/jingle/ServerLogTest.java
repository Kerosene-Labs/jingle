package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.net.SocketException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests structured JSON and text logging in {@link ServerLog}, verifying traceability
 * via request IDs, transport failure classification, static web route categories, and
 * strict omission of exception messages, tokens, query parameters, and form inputs.
 */
class ServerLogTest {
    /** Shared Jackson mapper for writing and parsing JSON log entries. */
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Captures log output written during each test. */
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    /**
     * Creates a {@link ServerLog} writing into {@link #output} using the requested format.
     *
     * @param format output log format
     * @return configured logger instance
     */
    private ServerLog log(ServerLog.Format format) {
        return new ServerLog(new PrintStream(output, true), format, JSON);
    }

    /**
     * Verifies that unexpected handler exceptions emit an {@code ERROR} JSON record with
     * matching {@code requestId}, exception class, and caller frame while excluding the
     * exception message, URL query, and {@code Authorization} header.
     *
     * @throws Exception if parsing the request, response, or log output fails
     */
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

    /**
     * Verifies log severity levels and redaction of exception messages for write failures,
     * EOF reads, malformed requests, and fatal worker errors in text format.
     */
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

    /**
     * Verifies that {@code /web} requests log static route templates rather than raw
     * section/action values, queries, or form inputs, and that CSS assets include the
     * expected {@code text/css} content type header.
     *
     * @throws Exception if loading the greeting example or handling requests fails
     */
    @Test
    void webUiRequestsLogStaticRouteCategoriesWithoutLeakingInputs() throws Exception {
        var program = com.kerosenelabs.jingle.project.Sources.load(java.nio.file.Path.of("../docs/examples/greeting"));
        var server = new LocalServer(program::evaluate, new WebUi(program, "greeting"), JSON, log(ServerLog.Format.JSON));
        String body = "in.name=sentinel-name&in.visits=sentinel-visits";
        var request = new HttpRequest(new ByteArrayInputStream((
                "POST /web/greetings/find-greeting?debug=sentinel-query HTTP/1.1\r\n"
                        + "Content-Type: application/x-www-form-urlencoded\r\n"
                        + "HX-Request: true\r\n"
                        + "Content-Length: " + body.length() + "\r\n\r\n" + body)
                .getBytes(StandardCharsets.UTF_8)));
        server.handle(request);
        var asset = new HttpRequest(new ByteArrayInputStream(
                "GET /web/_assets/styles.css?v=sentinel-asset HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.UTF_8)));
        String assetResponse = server.handle(asset).toString();
        assertTrue(assetResponse.contains("Content-Type:text/css; charset=utf-8")
                || assetResponse.contains("Content-Type: text/css; charset=utf-8"), assetResponse);
        var unknown = new HttpRequest(new ByteArrayInputStream(
                "GET /web/sentinel-section HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.UTF_8)));
        server.handle(unknown);
        var entries = output.toString().lines().map(line -> {
            try {
                return JSON.readTree(line);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }).toList();
        assertEquals(3, entries.size());
        assertEquals("/web/{section}/{action}", entries.get(0).path("route").asText());
        assertEquals("/web/_assets/styles.css", entries.get(1).path("route").asText());
        assertEquals("/web/{section}", entries.get(2).path("route").asText());
        assertFalse(output.toString().contains("sentinel"), output.toString());
    }
}
