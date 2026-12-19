package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kerosenelabs.jingle.project.Sources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class HttpsIT {
    @ParameterizedTest
    @ValueSource(strings = {"greeting.jgl", "catalog", "arrays.jgl", "java.jgl"})
    void servesTheSameProgramOverVerifiedLoopbackTls(String example, @TempDir Path directory) throws Exception {
        Path source = CliIT.EXAMPLES.resolve(example);
        var program = Sources.load(source);
        Path log = directory.resolve("server.log");
        Path events = directory.resolve("events.log");
        Process process = CliIT.command("run", source.toString(), "--port", "0", "--log-format", "json")
                .redirectError(events.toFile()).redirectOutput(log.toFile()).start();
        Path certificate;
        try {
            awaitReady(process, log);
            var lines = Files.readAllLines(log);
            certificate = Path.of(lines.getFirst().substring("Certificate: ".length()));
            assertFalse(Files.exists(certificate.resolveSibling("local.p12")));
            URI origin = URI.create(lines.get(1).substring("Listening on ".length()));
            assertEquals("127.0.0.1", origin.getHost());
            assertTrue(origin.getPort() > 0);
            try (var client = clientTrusting(certificate)) {
                for (String target : List.of("/numbers/-7", "/numbers/oops", "/numbers/44",
                        "/people?empty=true", "/people?empty=false",
                        "/health", "/reports/Ada", "/missing", "/hello/Ada?visits=3", "/hello/Ada?visits=0",
                        "/hello/Ren%C3%A9e?visits=1", "/hello/%22A%22?visits=3", "/hello/Ada?visits=-1",
                        "/hello/Ada?visits=1&visits=2", "/hello/Ada?visits=", "/hello/Ada?visits", "/hello/Ada")) {
                    var request = HttpRequest.newBuilder(origin.resolve(target)).timeout(Duration.ofSeconds(4)).build();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    var expected = program.get(target);
                    assertEquals(expected.status(), response.statusCode(), target);
                    assertEquals("application/json", response.headers().firstValue("Content-Type").orElseThrow());
                    String id = response.headers().firstValue("X-Request-Id").orElseThrow();
                    var expectedBody = (ObjectNode) CliIT.JSON.readTree(CliIT.JSON.writeValueAsBytes(expected.body()));
                    var outcome = program.evaluate(target);
                    if (outcome.failure() != null) expectedBody.put("requestId", id);
                    assertEquals(expectedBody, CliIT.JSON.readTree(response.body()), target);
                    var entry = entries(events, 1).stream().filter(e -> e.path("id").asText().equals(id))
                            .findFirst().orElseThrow();
                    assertEquals("request", entry.path("event").asText());
                    assertEquals(expected.status(), entry.path("status").asInt());
                    assertEquals(outcome.endpoint(), entry.has("route") ? "GET " + entry.path("route").asText() : null);
                    assertEquals(outcome.failure() == null ? "" : outcome.failure().code(), entry.path("code").asText());
                    assertTrue(entry.path("duration_ms").isNumber());
                }
            }
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
        }
        assertFalse(Files.exists(certificate), "certificate should be temporary");
    }

    @Test
    void logsFailuresWithoutRequestDataOrStackTraces(@TempDir Path directory) throws Exception {
        Path log = directory.resolve("server.log");
        Path events = directory.resolve("events.log");
        Process process = CliIT.command("run", CliIT.EXAMPLES.resolve("greeting.jgl").toString(), "--port", "0",
                "--log-format", "json").redirectError(events.toFile()).redirectOutput(log.toFile()).start();
        try {
            awaitReady(process, log);
            var lines = Files.readAllLines(log);
            var context = contextTrusting(Path.of(lines.getFirst().substring("Certificate: ".length())));
            int port = URI.create(lines.get(1).substring("Listening on ".length())).getPort();
            String headers = " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer sentinel\r\n";
            for (String request : List.of(
                    "GET /hello/sentinel?visits=sentinel" + headers + "\r\n",
                    "GET /hello/sentinel?visits=1&sentinel=sentinel" + headers + "\r\n",
                    "GET /sentinel?token=sentinel" + headers + "\r\n",
                    "POST /hello/sentinel" + headers + "Content-Length: 8\r\n\r\nsentinel")) {
                String response = exchange(context, port, request);
                assertFalse(response.contains("sentinel"), response);
                assertTrue(response.contains("requestId"), response);
            }
            for (String request : List.of("sentinel /sentinel" + headers + "\r\n",
                    "GET /hello/Ada?visits=%zzsentinel" + headers + "\r\n",
                    "GET /health" + headers + "Content-Length: sentinel\r\n\r\n")) {
                String response = exchange(context, port, request);
                assertTrue(response.startsWith("HTTP/1.1 400 "), response);
                assertTrue(response.contains("X-Request-Id: ") && response.contains("\"malformed_request\""), response);
                assertFalse(response.contains("sentinel"), response);
            }
            // The JVM's default trust store rejects the temporary certificate.
            assertThrows(IOException.class, () -> exchange(SSLContext.getDefault(), port, "unsent"));

            var entries = entries(events, 9);
            assertEquals(List.of("server_started", "request", "request", "request", "request",
                    "malformed_request", "malformed_request", "malformed_request", "connection_failed"),
                    entries.stream().map(entry -> entry.path("event").asText()).toList());
            assertEquals("/hello/{name}", entries.get(1).path("route").asText());
            assertEquals("invalid_input", entries.get(1).path("code").asText());
            assertEquals("visits", entries.get(1).path("field").asText());
            assertEquals("unknown_query", entries.get(2).path("code").asText());
            assertFalse(entries.get(3).has("route"));
            assertEquals("POST", entries.get(4).path("method").asText());
            assertEquals("handshake", entries.get(8).path("phase").asText());
            assertFalse(Files.readString(events).contains("sentinel"), Files.readString(events));
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
        }
        var stopped = entries(events, 10).getLast();
        assertEquals("server_stopped", stopped.path("event").asText());
        assertEquals(4, stopped.path("requests").asInt());
    }

    private static void awaitReady(Process process, Path log) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!Files.readString(log).contains("Listening on https://127.0.0.1:")) {
            assertTrue(process.isAlive(), "server stopped before readiness");
            assertTrue(System.nanoTime() < deadline, "server readiness timed out");
            Thread.sleep(25);
        }
    }

    /** Waits for complete entries. Every line must parse as JSON, so a stack trace fails the read. */
    private static List<JsonNode> entries(Path events, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        String text = Files.readString(events);
        while (text.chars().filter(c -> c == '\n').count() < expected && System.nanoTime() < deadline) {
            Thread.sleep(25);
            text = Files.readString(events);
        }
        var entries = new ArrayList<JsonNode>();
        for (String line : text.lines().toList()) entries.add(CliIT.JSON.readTree(line));
        assertTrue(entries.size() >= expected, text);
        return entries;
    }

    private static String exchange(SSLContext context, int port, String request) throws IOException {
        try (var socket = context.getSocketFactory().createSocket("127.0.0.1", port)) {
            socket.setSoTimeout(4000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static SSLContext contextTrusting(Path certificate) throws Exception {
        var keys = KeyStore.getInstance("PKCS12");
        keys.load(null, null);
        try (var stream = Files.newInputStream(certificate)) {
            keys.setCertificateEntry("localhost", CertificateFactory.getInstance("X.509").generateCertificate(stream));
        }
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, trust.getTrustManagers(), null);
        return tls;
    }

    private static HttpClient clientTrusting(Path certificate) throws Exception {
        return HttpClient.newBuilder().sslContext(contextTrusting(certificate)).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(4)).build();
    }
}
