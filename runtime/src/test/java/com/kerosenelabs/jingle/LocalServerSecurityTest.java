package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.orm.JdbcStorage;
import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Security tests for {@link LocalServer} and {@link LiveProgram}, covering fail-closed
 * stateless routes, percent-decoded auth checks, CSRF/origin validation, {@code /api/_audit}
 * admin gating, brute-force lockout, log redaction, and symlink refusal.
 */
class LocalServerSecurityTest {
    /** Shared Jackson mapper for JSON responses and log parsing. */
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Temporary directory for SQLite databases and symlink test fixtures. */
    @TempDir Path temp;

    /**
     * Constructs a parsed {@link HttpRequest} from raw HTTP/1.1 request components.
     *
     * @param method  HTTP method verb
     * @param path    request target URI
     * @param headers optional CRLF-terminated header lines
     * @param body    optional UTF-8 request body
     * @return parsed {@link HttpRequest}
     * @throws Exception if Kindling fails to parse the constructed request
     */
    private static HttpRequest req(String method, String path, String headers, String body) throws Exception {
        String content = body == null ? "" : body;
        String raw = method + " " + path + " HTTP/1.1\r\n"
                + (headers == null ? "" : headers)
                + (content.isEmpty() && !method.equals("POST") ? "" : "Content-Length: " + content.getBytes(StandardCharsets.UTF_8).length + "\r\n")
                + "\r\n" + content;
        return new HttpRequest(new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Extracts the raw response body following the HTTP header separator ({@code \r\n\r\n}).
     *
     * @param res Kindling HTTP response
     * @return body substring, or empty string if no separator is present
     */
    private static String bodyOf(com.kerosenelabs.kindling.HttpResponse res) {
        String raw = res.toString();
        int split = raw.indexOf("\r\n\r\n");
        return split < 0 ? "" : raw.substring(split + 4);
    }

    /**
     * Verifies that non-persistent routes with default authenticated access, {@code /web},
     * and {@code /openapi.json} (including percent-encoded variants) fail closed with 401
     * even when no database or auth store is configured.
     *
     * @throws Exception if constructing or handling the test requests fails
     */
    @Test
    void statelessProtectedRoutesFailClosedEvenWithoutDatabase() throws Exception {
        var stateless = Program.parse("""
                web resource Secret
                    endpoint GET "/vault"
                        return {"secret": "top"} with 200
                """);
        var logOut = new ByteArrayOutputStream();
        var log = new ServerLog(new PrintStream(logOut), ServerLog.Format.JSON, JSON);
        var server = new LocalServer(stateless::evaluate, new Console(false),
                () -> new WebUi(stateless, "Vault"), () -> OpenApi.spec(stateless, "Vault"),
                JSON, log, null, () -> null, () -> stateless);

        // SEC-02: Non-persistent route with allow authenticated must return 401 (never 200!)
        assertTrue(server.handle(req("GET", "/api/secrets/vault", null, null)).toString().startsWith("HTTP/1.1 401"));
        assertTrue(server.handle(req("GET", "/%61pi/secrets/vault", null, null)).toString().startsWith("HTTP/1.1 401"));
        assertTrue(server.handle(req("GET", "/web/secrets", null, null)).toString().startsWith("HTTP/1.1 401"));
        // SEC-04: /openapi.json is also gated when all routes are non-public
        assertTrue(server.handle(req("GET", "/openapi.json", null, null)).toString().startsWith("HTTP/1.1 401"));
        assertTrue(server.handle(req("GET", "/%6fpenapi.json", null, null)).toString().startsWith("HTTP/1.1 401"));
    }

    /**
     * Verifies percent-decoded auth enforcement on {@code /api} and {@code /web}, security
     * headers without Basic challenges, login content-type/origin/form validation, cookie
     * CSRF protection, admin-only {@code /api/_audit} with actor recording, brute-force
     * lockout (503 after 10 failures), and redaction of query secrets from {@link ServerLog}.
     *
     * @throws Exception if storage, auth, or HTTP request handling fails unexpectedly
     */
    @Test
    void enforcesPercentDecodingAuditAdminCsrfRateLimitHeadersAndLogRedaction() throws Exception {
        var program = Program.parse("""
                persistent web resource Item
                    has name as Text
                    access
                        public has list
                        has create
                        role "admin" has delete
                """);
        try (var storage = new JdbcStorage(temp.resolve("sec.sqlite"), program.models())) {
            storage.initialize();
            var auth = storage.auth();
            auth.addUser("user@example.com", "pw-user-1234", "user");
            auth.addUser("admin@example.com", "pw-admin-1234", "admin");
            var bound = program.withStorage(storage);

            var logOut = new ByteArrayOutputStream();
            var log = new ServerLog(new PrintStream(logOut, true, StandardCharsets.UTF_8), ServerLog.Format.JSON, JSON);
            var ui = new WebUi(bound, "SecApp").withAuditReader((res, rec, lim) -> {
                try { return storage.auditLog(res, rec, lim); } catch (IOException e) { return java.util.List.of(); }
            });
            var server = new LocalServer(bound::evaluate, new Console(false), () -> ui,
                    () -> OpenApi.spec(bound, "SecApp"), JSON, log, null, () -> auth, () -> bound)
                    .withAuditReader((res, rec, lim) -> {
                        try { return storage.auditLog(res, rec, lim); } catch (IOException e) { return java.util.List.of(); }
                    });

            // SEC-01: Percent-encoded /%61pi/items and /%77eb/items/_create cannot bypass auth!
            String encApi = server.handle(req("POST", "/%61pi/%69tems?secret=sentinel-leak",
                    "Content-Type: application/json\r\n", "{\"name\":\"X\"}")).toString();
            assertTrue(encApi.startsWith("HTTP/1.1 401"), encApi);
            assertFalse(encApi.contains("WWW-Authenticate"), "Bearer/cookie 401 must not emit Basic challenge");
            assertTrue(encApi.contains("Cache-Control: no-store") || encApi.contains("Cache-Control:no-store"), encApi);
            assertTrue(encApi.contains("X-Content-Type-Options: nosniff") || encApi.contains("X-Content-Type-Options:nosniff"), encApi);

            assertTrue(server.handle(req("GET", "/%77eb/items/_create?secret=sentinel-leak", null, null))
                    .toString().startsWith("HTTP/1.1 302"));

            // SEC-07 & BUG-04: Auth endpoints enforce Content-Type, Origin/Sec-Fetch-Site, and clean 400/401 on web login
            assertTrue(server.handle(req("POST", "/api/auth/login", "Content-Type: text/plain\r\n",
                    "{\"email\":\"user@example.com\",\"password\":\"pw-user-1234\"}")).toString().startsWith("HTTP/1.1 415"));
            assertTrue(server.handle(req("POST", "/api/auth/login",
                    "Content-Type: application/json\r\nSec-Fetch-Site: cross-site\r\n",
                    "{\"email\":\"user@example.com\",\"password\":\"pw-user-1234\"}")).toString().startsWith("HTTP/1.1 403"));
            assertTrue(server.handle(req("POST", "/web/login",
                    "Content-Type: application/x-www-form-urlencoded\r\nOrigin: https://evil.example\r\nHost: localhost:8443\r\n",
                    "email=user%40example.com&password=pw-user-1234")).toString().startsWith("HTTP/1.1 403"));
            // Blank email & malformed %zz on /web/login return 401 / 400 HTML (never 500!)
            assertTrue(server.handle(req("POST", "/web/login?tok=sentinel-leak",
                    "Content-Type: application/x-www-form-urlencoded\r\n", "email=&password=x")).toString().startsWith("HTTP/1.1 401"));
            assertTrue(server.handle(req("POST", "/web/login?tok=sentinel-leak",
                    "Content-Type: application/x-www-form-urlencoded\r\n", "email=%zz&password=x")).toString().startsWith("HTTP/1.1 400"));

            // Login user & admin
            var userLogin = server.handle(req("POST", "/api/auth/login", "Content-Type: application/json\r\n",
                    "{\"email\":\"user@example.com\",\"password\":\"pw-user-1234\"}"));
            String userToken = JSON.readTree(bodyOf(userLogin)).get("token").asText();
            var adminLogin = server.handle(req("POST", "/api/auth/login", "Content-Type: application/json\r\n",
                    "{\"email\":\"admin@example.com\",\"password\":\"pw-admin-1234\"}"));
            String adminToken = JSON.readTree(bodyOf(adminLogin)).get("token").asText();

            // Create item as user -> records actor = user@example.com in audit log!
            var created = server.handle(req("POST", "/api/items",
                    "Authorization: Bearer " + userToken + "\r\nContent-Type: application/json\r\n", "{\"name\":\"Desk\"}"));
            assertTrue(created.toString().startsWith("HTTP/1.1 201"));
            String itemId = JSON.readTree(bodyOf(created)).get("id").asText();

            // SEC-07: Cookie-only DELETE without Origin or application/json is rejected with 415
            assertTrue(server.handle(req("DELETE", "/api/items/" + itemId,
                    "Cookie: jingle_session=" + adminToken + "\r\n", null)).toString().startsWith("HTTP/1.1 415"));
            // Cross-origin API write rejected with 403 even without SharedAccess
            assertTrue(server.handle(req("DELETE", "/api/items/" + itemId,
                    "Authorization: Bearer " + adminToken + "\r\nSec-Fetch-Site: cross-site\r\n", null)).toString().startsWith("HTTP/1.1 403"));

            // SEC-04: /api/_audit (and /%61pi/_audit) gated to admin, records actor, and returns 400 on bad %zz query
            assertTrue(server.handle(req("GET", "/api/_audit", null, null)).toString().startsWith("HTTP/1.1 401"));
            assertTrue(server.handle(req("GET", "/%61pi/_audit", null, null)).toString().startsWith("HTTP/1.1 401"));
            assertTrue(server.handle(req("GET", "/api/_audit",
                    "Authorization: Bearer " + userToken + "\r\n", null)).toString().startsWith("HTTP/1.1 403"));
            assertTrue(server.handle(req("GET", "/api/_audit?limit=1&limit=2",
                    "Authorization: Bearer " + adminToken + "\r\n", null)).toString().startsWith("HTTP/1.1 400"));
            var auditRes = server.handle(req("GET", "/api/_audit",
                    "Authorization: Bearer " + adminToken + "\r\n", null));
            assertTrue(auditRes.toString().startsWith("HTTP/1.1 200"));
            assertEquals("user@example.com", JSON.readTree(bodyOf(auditRes)).at("/items/0/actor").asText());

            // SEC-05: Brute-force lockout after 10 failed logins for a target account
            for (int i = 0; i < 10; i++) {
                assertTrue(server.handle(req("POST", "/api/auth/login", "Content-Type: application/json\r\n",
                        "{\"email\":\"locked@example.com\",\"password\":\"wrong\"}")).toString().startsWith("HTTP/1.1 401"));
            }
            assertTrue(server.handle(req("POST", "/api/auth/login", "Content-Type: application/json\r\n",
                    "{\"email\":\"locked@example.com\",\"password\":\"wrong\"}")).toString().startsWith("HTTP/1.1 503"));

            // SEC-08: Raw query secrets ("sentinel-leak") never entered ServerLog!
            String logs = logOut.toString(StandardCharsets.UTF_8);
            assertFalse(logs.contains("sentinel-leak"), logs);
        }
    }

    /**
     * Verifies that {@link LiveProgram#scan} skips symbolic links pointing outside the
     * project tree and {@link LiveProgram#sourceFiles} rejects direct symlink arguments.
     *
     * @throws Exception if creating the temporary project layout or symlink fails
     */
    @Test
    void liveProgramIgnoresAndRefusesSymlinks() throws Exception {
        Path project = temp.resolve("proj");
        Path itemsDir = Files.createDirectories(project.resolve("resources/items"));
        Path real = itemsDir.resolve("item.jgl");
        Files.writeString(real, "resource Item\n    endpoint GET \"/\"\n        allow public\n        return {} with 200\n");
        Path outside = temp.resolve("outside.jgl");
        Files.writeString(outside, "let x as Number be 1\n");
        Path symlink = itemsDir.resolve("linked.jgl");
        Files.createSymbolicLink(symlink, outside);

        var scanned = LiveProgram.scan(project);
        assertEquals(1, scanned.size());
        assertThrows(IOException.class, () -> LiveProgram.sourceFiles(symlink));
    }
}
