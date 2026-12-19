package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.project.Sources;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class HttpsIT {
    @ParameterizedTest
    @ValueSource(strings = {"greeting.jgl", "directory", "catalog"})
    void servesTheSameProgramOverVerifiedLoopbackTls(String example, @TempDir Path directory) throws Exception {
        Path source = CliIT.EXAMPLES.resolve(example);
        var program = example.equals("catalog") ? Sources.load(source)
                : Program.parse(Files.readString(CliIT.EXAMPLES.resolve("greeting.jgl")));
        Path log = directory.resolve("server.log");
        Process process = CliIT.command("run", source.toString(), "--port", "0")
                .redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(log.toFile()).start();
        Path certificate;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!Files.readString(log).contains("Listening on https://127.0.0.1:")) {
                assertTrue(process.isAlive(), "server stopped before readiness");
                assertTrue(System.nanoTime() < deadline, "server readiness timed out");
                Thread.sleep(25);
            }
            var lines = Files.readAllLines(log);
            certificate = Path.of(lines.getFirst().substring("Certificate: ".length()));
            assertFalse(Files.exists(certificate.resolveSibling("local.p12")));
            URI origin = URI.create(lines.get(1).substring("Listening on ".length()));
            assertEquals("127.0.0.1", origin.getHost());
            assertTrue(origin.getPort() > 0);
            try (var client = clientTrusting(certificate)) {
                for (String target : List.of("/health", "/reports/Ada", "/missing", "/hello/Ada?visits=3", "/hello/Ada?visits=0",
                        "/hello/Ren%C3%A9e?visits=1", "/hello/%22A%22?visits=3", "/hello/Ada?visits=-1",
                        "/hello/Ada?visits=1&visits=2", "/hello/Ada?visits=", "/hello/Ada?visits", "/hello/Ada")) {
                    var request = HttpRequest.newBuilder(origin.resolve(target)).timeout(Duration.ofSeconds(4)).build();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    var expected = program.get(target);
                    assertEquals(expected.status(), response.statusCode(), target);
                    assertEquals("application/json", response.headers().firstValue("Content-Type").orElseThrow());
                    var expectedBody = CliIT.JSON.readTree(CliIT.JSON.writeValueAsBytes(expected.body()));
                    assertEquals(expectedBody, CliIT.JSON.readTree(response.body()), target);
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

    private static HttpClient clientTrusting(Path certificate) throws Exception {
        var keys = KeyStore.getInstance("PKCS12");
        keys.load(null, null);
        try (var stream = Files.newInputStream(certificate)) {
            keys.setCertificateEntry("localhost", CertificateFactory.getInstance("X.509").generateCertificate(stream));
        }
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, trust.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(4)).build();
    }
}
