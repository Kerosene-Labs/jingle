package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kerosenelabs.jingle.project.Sources;
import com.kerosenelabs.jingle.ui.WebUi;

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

/** Integration tests verifying TLS serving, shared-access authentication, CSRF checks, structured logging, and the web console over loopback HTTPS. */
class HttpsIT {
    /**
     * Verifies a non-loopback TLS server enforces Basic auth on API and web routes, rejects cross-site mutations, checks Origin headers, and never logs secrets.
     *
     * @param directory temporary directory for keystore, database, and logs
     * @throws Exception if key generation, server startup, or HTTP calls fail
     */
    @Test
    void gatesSharedCrmApiAndConsoleBeforeWriting(@TempDir Path directory) throws Exception {
        Path store = directory.resolve("server.p12");
        Path certificate = directory.resolve("server.pem");
        String tlsPassword = java.util.UUID.randomUUID().toString();
        String sharedPassword = java.util.UUID.randomUUID().toString();
        keytool(tlsPassword, "-genkeypair", "-alias", "shared", "-keyalg", "EC",
                "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                "-validity", "1", "-keystore", store.toString(), "-storetype", "PKCS12");
        keytool(tlsPassword, "-exportcert", "-rfc", "-alias", "shared", "-keystore", store.toString(),
                "-file", certificate.toString());

        String project = CliIT.EXAMPLES.resolve("crm").toString();
        String database = directory.resolve("crm.sqlite").toString();
        var initialization = CliIT.command("db-init", project, "--database", database)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(initialization.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, initialization.exitValue());
        } finally {
            initialization.destroyForcibly();
        }

        var log = directory.resolve("startup");
        var events = directory.resolve("events");
        var command = CliIT.command("run", project, "--host", "0.0.0.0", "--port", "0",
                "--database", database, "--tls-keystore", store.toString(), "--log-format", "json")
                .redirectOutput(log.toFile()).redirectError(events.toFile());
        command.environment().put("JINGLE_TLS_PASSWORD", tlsPassword);
        command.environment().put("JINGLE_SHARED_PASSWORD", sharedPassword);
        var server = command.start();
        String authorization = "Basic " + java.util.Base64.getEncoder()
                .encodeToString(("jingle:" + sharedPassword).getBytes(StandardCharsets.US_ASCII));

        try {
            awaitReady(server, log);
            String startup = Files.readAllLines(log).getFirst();
            assertTrue(startup.startsWith("Listening on https://0.0.0.0:"), startup);
            int port = URI.create(startup.substring("Listening on ".length())).getPort();
            String origin = "https://127.0.0.1:" + port;
            try (var client = clientTrusting(certificate)) {
                for (String path : List.of("/", "/web", "/web/_assets/styles.css", "/api/sales/companies")) {
                    var denied = client.send(HttpRequest.newBuilder(URI.create(origin + path)).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(401, denied.statusCode(), path);
                    assertEquals(SharedAccess.CHALLENGE, denied.headers().firstValue("WWW-Authenticate").orElseThrow());
                    assertEquals("no-store", denied.headers().firstValue("Cache-Control").orElseThrow());
                    assertEquals("authentication_required", CliIT.JSON.readTree(denied.body()).path("code").asText());
                }

                var api = URI.create(origin + "/api/sales/companies");
                String body = """
                        {"code":"test","name":"Test Company","accountOwner":"Maya"}
                        """;
                var missingAuth = client.send(HttpRequest.newBuilder(api).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(401, missingAuth.statusCode());
                var wrongAuth = client.send(HttpRequest.newBuilder(api).header("Authorization", "Basic invalid!")
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(401, wrongAuth.statusCode());

                var crossSite = client.send(HttpRequest.newBuilder(api).header("Authorization", authorization)
                        .header("Content-Type", "application/json").header("Sec-Fetch-Site", "cross-site")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, crossSite.statusCode());

                var noMediaType = client.send(HttpRequest.newBuilder(api).header("Authorization", authorization)
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(415, noMediaType.statusCode());

                var list = HttpRequest.newBuilder(api).header("Authorization", authorization).GET().build();
                assertEquals(0, CliIT.JSON.readTree(client.send(list, HttpResponse.BodyHandlers.ofString()).body())
                        .path("items").size());

                var form = URI.create(origin + "/web/sales/companies/add-company");
                String formData = "in.code=test&in.name=Test+Company&in.accountOwner=Maya";
                var refused = client.send(HttpRequest.newBuilder(form).header("Authorization", authorization)
                        .header("Origin", "https://other.example")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(formData)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, refused.statusCode());
                var noOrigin = client.send(HttpRequest.newBuilder(form).header("Authorization", authorization)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(formData)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, noOrigin.statusCode());

                var created = client.send(HttpRequest.newBuilder(form).header("Authorization", authorization)
                        .header("Origin", origin).header("Sec-Fetch-Site", "same-origin")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(formData)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(201, created.statusCode(), created.body());
                assertEquals("no-store", created.headers().firstValue("Cache-Control").orElseThrow());
                var result = client.send(list, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, result.statusCode());
                var rows = CliIT.JSON.readTree(result.body()).path("items");
                assertEquals(1, rows.size());
                assertEquals("Test Company", rows.get(0).path("name").asText());
            }
        } finally {
            server.destroy();
            if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly().waitFor();
        }
        String logs = Files.readString(log) + Files.readString(events);
        for (String secret : List.of(sharedPassword, tlsPassword, authorization)) {
            assertFalse(logs.contains(secret), "credentials reached the server log");
        }
    }

    /**
     * Invokes {@code keytool} using an environment-passed password to generate or export test TLS certificates.
     *
     * @param password keystore password supplied via {@code JINGLE_TEST_KEYSTORE_PASSWORD}
     * @param arguments {@code keytool} command-line arguments
     * @throws Exception if spawning or waiting for {@code keytool} fails
     */
    private static void keytool(String password, String... arguments) throws Exception {
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-storepass:env", "JINGLE_TEST_KEYSTORE_PASSWORD", "-noprompt"));
        args.addAll(List.of(arguments));
        var builder = new ProcessBuilder(args).redirectErrorStream(true);
        builder.environment().put("JINGLE_TEST_KEYSTORE_PASSWORD", password);
        var process = builder.start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "keytool timed out");
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies HTTP write methods over TLS match {@code jingle eval}, enforce {@code 415}/{@code 411}/{@code 413}/{@code 400} framing checks, and stream split UTF-8 bodies.
     *
     * @param directory temporary directory for server logs
     * @throws Exception if server startup or TLS requests fail
     */
    @Test
    void dispatchesWritesAndRejectsInvalidBodiesOverTls(@TempDir Path directory) throws Exception {
        String source = CliIT.EXAMPLES.resolve("store").toString();
        Path log = directory.resolve("server.log");
        Path errors = directory.resolve("events.log");
        var server = CliIT.command("run", source, "--port", "0")
                .redirectOutput(log.toFile()).redirectError(errors.toFile()).start();
        try {
            awaitReady(server, log);
            var lines = Files.readAllLines(log);
            Path cert = Path.of(lines.getFirst().substring("Certificate: ".length()));
            URI origin = URI.create(lines.get(1).substring("Listening on ".length()));
            record Case(String method, String path, String body, int status) {}
            try (var client = clientTrusting(cert)) {
                for (var test : List.of(
                        new Case("POST", "/api/items", "{\"title\":\"café\",\"quantity\":2}", 201),
                        new Case("PUT", "/api/items/3", "{\"title\":\"Ada\",\"active\":true}", 200),
                        new Case("PATCH", "/api/items/3", "{\"active\":false}", 200),
                        new Case("DELETE", "/api/items/3", "", 204),
                        new Case("GET", "/api/items/3", "", 405),
                        new Case("PATCH", "/api/missing", "{}", 404),
                        new Case("POST", "/api/items", "{\"title\":\"sentinel\",\"title\":\"bad\"}", 400))) {
                    var request = HttpRequest.newBuilder(origin.resolve(test.path())).timeout(Duration.ofSeconds(5))
                            .header("Content-Type", "application/json")
                            .method(test.method(), HttpRequest.BodyPublishers.ofString(test.body())).build();
                    var reply = client.send(request, HttpResponse.BodyHandlers.ofString());
                    assertEquals(test.status(), reply.statusCode(), reply.body());
                    var eval = CliIT.command("eval", source, test.path(), "--method", test.method());
                    if (!test.body().isEmpty()) eval.command().addAll(List.of("--body", test.body()));
                    var process = eval.redirectErrorStream(true).start();
                    assertTrue(process.waitFor(5, TimeUnit.SECONDS));
                    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    assertEquals(0, process.exitValue(), output);
                    var result = CliIT.JSON.readTree(output);
                    assertEquals(test.status(), result.path("status").asInt());
                    if (test.status() == 204) {
                        assertEquals("", reply.body());
                        assertTrue(reply.headers().firstValue("Content-Length").isEmpty());
                    } else {
                        var actual = (ObjectNode) CliIT.JSON.readTree(reply.body());
                        if (test.status() >= 400) assertNotNull(actual.remove("requestId"));
                        assertEquals(result.get("body"), actual);
                    }
                    if (test.status() == 405) assertEquals("PUT, PATCH, DELETE", reply.headers().firstValue("Allow").orElseThrow());
                }
                var console = client.send(HttpRequest.newBuilder(origin.resolve("/web/items"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertTrue(console.body().contains("| Corner store</title>"), console.body());
                var unprefixed = client.send(HttpRequest.newBuilder(origin.resolve("/items"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(404, unprefixed.statusCode(), unprefixed.body());
            }
            var context = contextTrusting(cert);
            String head = "POST /api/items HTTP/1.1\r\nHost: localhost\r\n";
            int port = origin.getPort();
            assertTrue(exchange(context, port, head + "Content-Length: 2\r\n\r\n{}").startsWith("HTTP/1.1 415 "));
            assertTrue(exchange(context, port, head + "\r\n").startsWith("HTTP/1.1 411 "));
            assertTrue(exchange(context, port, head + "Content-Length: 1048577\r\n\r\n").startsWith("HTTP/1.1 413 "));
            assertTrue(exchange(context, port, head + "Content-Length: 0\r\ncontent-length: 1\r\n\r\n").startsWith("HTTP/1.1 400 "));
            try (var socket = context.getSocketFactory().createSocket("127.0.0.1", port)) {
                socket.setSoTimeout(5000);
                byte[] bytes = "{\"title\":\"🌍\",\"quantity\":2}".getBytes(StandardCharsets.UTF_8);
                var out = socket.getOutputStream();
                out.write((head + "content-type:application/json\r\ncontent-length:" + bytes.length
                        + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(bytes, 0, 11);
                out.flush();
                out.write(bytes, 11, bytes.length - 11);
                String reply = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(reply.startsWith("HTTP/1.1 201 ") && reply.contains("🌍"), reply);
            }
            assertFalse(Files.readString(errors).contains("sentinel"));
        } finally {
            server.destroy();
            if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly().waitFor();
        }
    }

    /**
     * Verifies example projects return identical statuses, bodies, request IDs, and structured JSON log entries over verified loopback TLS.
     *
     * @param example example directory name under {@link CliIT#EXAMPLES}
     * @param directory temporary directory for server logs
     * @throws Exception if server startup or HTTP verification fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"greeting", "catalog", "people", "numbers"})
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
                for (String target : List.of("/api/whole_numbers/-7", "/api/whole_numbers/oops", "/api/whole_numbers/44",
                        "/api/people?empty=true", "/api/people?empty=false",
                        "/api/health", "/api/reports/Ada", "/api/missing", "/api/greetings/Ada?visits=3", "/api/greetings/Ada?visits=0",
                        "/api/greetings/Ren%C3%A9e?visits=1", "/api/greetings/%22A%22?visits=3", "/api/greetings/Ada?visits=-1",
                        "/api/greetings/Ada?visits=1&visits=2", "/api/greetings/Ada?visits=", "/api/greetings/Ada?visits", "/api/greetings/Ada")) {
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

    /**
     * Verifies malformed requests, unsupported methods, and TLS handshake failures emit sanitized JSON logs with no leaked request data or stack traces.
     *
     * @param directory temporary directory for server logs
     * @throws Exception if server startup or socket exchanges fail
     */
    @Test
    void logsFailuresWithoutRequestDataOrStackTraces(@TempDir Path directory) throws Exception {
        Path log = directory.resolve("server.log");
        Path events = directory.resolve("events.log");
        Process process = CliIT.command("run", CliIT.EXAMPLES.resolve("greeting").toString(), "--port", "0",
                "--log-format", "json").redirectError(events.toFile()).redirectOutput(log.toFile()).start();
        try {
            awaitReady(process, log);
            var lines = Files.readAllLines(log);
            var context = contextTrusting(Path.of(lines.getFirst().substring("Certificate: ".length())));
            int port = URI.create(lines.get(1).substring("Listening on ".length())).getPort();
            String headers = " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer sentinel\r\n";
            for (String request : List.of(
                    "GET /api/greetings/sentinel?visits=sentinel" + headers + "\r\n",
                    "GET /api/greetings/sentinel?visits=1&sentinel=sentinel" + headers + "\r\n",
                    "GET /api/sentinel?token=sentinel" + headers + "\r\n",
                    "POST /api/greetings/sentinel" + headers + "Content-Length: 8\r\n\r\nsentinel")) {
                String response = exchange(context, port, request);
                assertFalse(response.contains("sentinel"), response);
                assertTrue(response.contains("requestId"), response);
            }
            // An unsupported method is refused by Kindling with 501 and the same sentinel-free log entry.
            String unsupported = exchange(context, port, "sentinel /sentinel" + headers + "\r\n");
            assertTrue(unsupported.startsWith("HTTP/1.1 501 "), unsupported);
            assertTrue(unsupported.contains("\"not_implemented\""), unsupported);
            assertFalse(unsupported.contains("sentinel"), unsupported);
            for (String request : List.of(
                    "GET /api/greetings/Ada?visits=%zzsentinel" + headers + "\r\n",
                    "GET /api/health" + headers + "Content-Length: sentinel\r\n\r\n")) {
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
            assertEquals("/greetings/{name}", entries.get(1).path("route").asText());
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

    /**
     * Verifies the packaged server serves {@code /web}, pinned assets, htmx form fragments, CSP headers, escaping, and cross-site refusal over TLS.
     *
     * @param directory temporary directory for the scaffolded project and logs
     * @throws Exception if scaffolding, server startup, or HTTP calls fail
     */
    @Test
    void servesWebUiAndAssetsWithCspOverTls(@TempDir Path directory) throws Exception {
        // A new project has no jingle.toml, so the console takes its name from the directory.
        Path source = directory.resolve("report_desk");
        assertEquals(0, CliIT.command("new", source.toString()).start().waitFor());
        Path log = directory.resolve("server.log");
        Path errors = directory.resolve("events.log");
        Process process = CliIT.command("run", source.toString(), "--port", "0", "--log-format", "json")
                .redirectError(errors.toFile()).redirectOutput(log.toFile()).start();
        try {
            awaitReady(process, log);
            var lines = Files.readAllLines(log);
            Path cert = Path.of(lines.getFirst().substring("Certificate: ".length()));
            URI origin = URI.create(lines.get(1).substring("Listening on ".length()));
            assertEquals("Web UI: " + origin + "/web", lines.get(2));
            try (var client = clientTrusting(cert)) {
                var root = client.send(HttpRequest.newBuilder(origin.resolve("/"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(302, root.statusCode());
                assertEquals("/web", root.headers().firstValue("Location").orElseThrow());
                assertEquals("", root.body());

                // Only Report is a web resource, so the console opens on it. Health keeps its API.
                var start = client.send(HttpRequest.newBuilder(origin.resolve("/web"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(302, start.statusCode());
                assertEquals("/web/reports", start.headers().firstValue("Location").orElseThrow());

                var web = client.send(HttpRequest.newBuilder(origin.resolve("/web/reports"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, web.statusCode());
                assertEquals("text/html; charset=utf-8", web.headers().firstValue("Content-Type").orElseThrow());
                assertEquals(WebUi.CSP, web.headers().firstValue("Content-Security-Policy").orElseThrow());
                assertEquals("nosniff", web.headers().firstValue("X-Content-Type-Options").orElseThrow());
                assertEquals("no-store", web.headers().firstValue("Cache-Control").orElseThrow());
                assertTrue(web.body().contains("<title>Find report | Report desk</title>") && web.body().contains("Find report"), web.body());
                assertFalse(web.body().contains("/web/health"), web.body());

                var css = client.send(HttpRequest.newBuilder(origin.resolve("/web/_assets/styles.css"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, css.statusCode());
                assertEquals("text/css; charset=utf-8", css.headers().firstValue("Content-Type").orElseThrow());
                assertEquals("public, max-age=3600", css.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals("nosniff", css.headers().firstValue("X-Content-Type-Options").orElseThrow());
                assertFalse(css.body().isBlank());

                var js = client.send(HttpRequest.newBuilder(origin.resolve("/web/_assets/htmx.min.js"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, js.statusCode());
                assertEquals("text/javascript; charset=utf-8", js.headers().firstValue("Content-Type").orElseThrow());
                assertEquals("public, max-age=3600", js.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals("nosniff", js.headers().firstValue("X-Content-Type-Options").orElseThrow());
                assertFalse(js.body().isBlank());

                String findReport = "/web/reports/find-report";
                var actionPage = client.send(HttpRequest.newBuilder(origin.resolve(findReport))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, actionPage.statusCode());
                assertTrue(actionPage.body().contains("hx-post=\"" + findReport + "\""), actionPage.body());

                var runRequest = HttpRequest.newBuilder(origin.resolve(findReport))
                        .timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("HX-Request", "true")
                        .POST(HttpRequest.BodyPublishers.ofString("in.name=sentinel-%3Cimg%20src%3Dx%20onerror%3Dalert(1)%3E"))
                        .build();
                var fragment = client.send(runRequest, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, fragment.statusCode(), fragment.body());
                assertEquals("text/html; charset=utf-8", fragment.headers().firstValue("Content-Type").orElseThrow());
                assertEquals(WebUi.CSP, fragment.headers().firstValue("Content-Security-Policy").orElseThrow());
                assertFalse(fragment.body().toLowerCase().contains("<!doctype"), fragment.body());
                assertFalse(fragment.body().contains("<img src=x onerror=alert(1)>"), fragment.body());
                assertTrue(fragment.body().contains("&lt;img src=x onerror=alert(1)&gt;"), fragment.body());

                var crossSite = client.send(HttpRequest.newBuilder(origin.resolve(findReport))
                        .timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Sec-Fetch-Site", "cross-site")
                        .POST(HttpRequest.BodyPublishers.ofString("in.name=Ada")).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, crossSite.statusCode(), crossSite.body());
                assertEquals("text/html; charset=utf-8", crossSite.headers().firstValue("Content-Type").orElseThrow());
                assertFalse(crossSite.body().contains("Report for Ada"), crossSite.body());

                var unprefixed = client.send(HttpRequest.newBuilder(origin.resolve("/hello/Ada"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(404, unprefixed.statusCode(), unprefixed.body());
                assertEquals("application/json", unprefixed.headers().firstValue("Content-Type").orElseThrow());

                var unprefixedReport = client.send(HttpRequest.newBuilder(origin.resolve("/reports/Ada"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(404, unprefixedReport.statusCode(), unprefixedReport.body());

                var api = client.send(HttpRequest.newBuilder(origin.resolve("/api/reports/Ada"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, api.statusCode(), api.body());
                for (var expected : java.util.Map.of("/api/health", 200, "/web/health", 404).entrySet()) {
                    var health = client.send(HttpRequest.newBuilder(origin.resolve(expected.getKey()))
                            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(expected.getValue(), health.statusCode(), expected.getKey());
                }
            }
            var logged = entries(errors, 13);
            String rawEvents = Files.readString(errors);
            assertFalse(rawEvents.contains("sentinel"), rawEvents);
            assertFalse(rawEvents.contains("alert(1)"), rawEvents);
            assertTrue(logged.stream().anyMatch(entry -> "/web/{section}/{action}".equals(entry.path("route").asText())), rawEvents);
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
        }
    }

    /**
     * Polls {@code log} until the server prints {@code Listening on https://} or fails if the process exits or times out.
     *
     * @param process running server process
     * @param log path to the server stdout log file
     * @throws Exception if reading the log fails or the wait is interrupted
     */
    static void awaitReady(Process process, Path log) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!Files.readString(log).contains("Listening on https://")) {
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

    /**
     * Sends a raw HTTP/1.1 request over a TLS socket and reads the full response text.
     *
     * @param context TLS context trusting the server certificate
     * @param port loopback server port
     * @param request raw HTTP/1.1 request payload
     * @return raw UTF-8 HTTP response
     * @throws IOException if socket communication fails
     */
    private static String exchange(SSLContext context, int port, String request) throws IOException {
        try (var socket = context.getSocketFactory().createSocket("127.0.0.1", port)) {
            socket.setSoTimeout(4000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Builds an {@link SSLContext} that trusts only the X.509 certificate stored at {@code certificate}.
     *
     * @param certificate path to the PEM-encoded certificate file
     * @return initialized TLS {@link SSLContext}
     * @throws Exception if loading the certificate or initializing TLS fails
     */
    static SSLContext contextTrusting(Path certificate) throws Exception {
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

    /**
     * Creates an HTTP/1.1 client trusting the given loopback TLS certificate.
     *
     * @param certificate path to the PEM-encoded certificate file
     * @return configured {@link HttpClient}
     * @throws Exception if initializing the {@link SSLContext} fails
     */
    private static HttpClient clientTrusting(Path certificate) throws Exception {
        return HttpClient.newBuilder().sslContext(contextTrusting(certificate)).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(4)).build();
    }
}
