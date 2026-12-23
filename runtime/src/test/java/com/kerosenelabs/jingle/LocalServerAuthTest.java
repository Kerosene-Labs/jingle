package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.orm.JdbcStorage;
import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link LocalServer} authentication, role-based authorization, cookie/bearer login
 * and logout endpoints, and enforcement of the same access rules across {@code /web} drawer routes.
 */
class LocalServerAuthTest {
    /** Shared Jackson mapper for parsing JSON auth and API responses. */
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Temporary directory holding the test SQLite database. */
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
     * Verifies public access, 401/403 enforcement on API and {@code /web} drawer routes,
     * {@code /api/auth/login}, {@code /api/auth/me}, {@code /web/login} GET/POST flows,
     * and session invalidation via {@code /api/auth/logout}.
     *
     * @throws Exception if storage, auth, or HTTP request handling fails unexpectedly
     */
    @Test
    void enforcesAccessRulesAndServesAuthAndWebLoginEndpoints() throws Exception {
        var program = Program.parse("""
                persistent web resource Item
                    has name as Text
                    access
                        public has list
                        has create
                        role "admin" has delete
                """);
        try (var storage = new JdbcStorage(temp.resolve("app.sqlite"), program.models())) {
            storage.initialize();
            var auth = storage.auth();
            auth.initialize();
            auth.addUser("user@example.com", "pw-user", "user");
            auth.addUser("admin@example.com", "pw-admin", "admin");

            var bound = program.withStorage(storage);
            var log = new ServerLog(new PrintStream(new ByteArrayOutputStream()), ServerLog.Format.TEXT, JSON);
            var server = new LocalServer(bound::evaluate, new Console(false), () -> new WebUi(bound, "App"),
                    () -> OpenApi.spec(bound, "App"), JSON, log, null, auth, () -> bound);

            // Public route works unauthenticated
            assertTrue(server.handle(req("GET", "/api/items", null, null)).toString().startsWith("HTTP/1.1 200"));

            // Protected routes reject unauthenticated calls
            assertTrue(server.handle(req("POST", "/api/items", "Content-Type: application/json\r\n", "{\"name\":\"A\"}"))
                    .toString().startsWith("HTTP/1.1 401"));

            // Login as regular user
            var loginRes = server.handle(req("POST", "/api/auth/login", "Content-Type: application/json\r\n",
                    "{\"email\":\"user@example.com\",\"password\":\"pw-user\"}"));
            String loginText = loginRes.toString();
            assertTrue(loginText.startsWith("HTTP/1.1 200"));
            assertTrue(loginText.contains("jingle_session="));
            String userToken = JSON.readTree(bodyOf(loginRes)).get("token").asText();

            // Regular user can call /api/auth/me and create item, but cannot delete (role:admin)
            assertTrue(server.handle(req("GET", "/api/auth/me", "Authorization: Bearer " + userToken + "\r\n", null))
                    .toString().startsWith("HTTP/1.1 200"));
            var created = server.handle(req("POST", "/api/items",
                    "Authorization: Bearer " + userToken + "\r\nContent-Type: application/json\r\n", "{\"name\":\"A\"}"));
            assertTrue(created.toString().startsWith("HTTP/1.1 201"));
            String itemId = JSON.readTree(bodyOf(created)).get("id").asText();
            assertTrue(server.handle(req("DELETE", "/api/items/" + itemId,
                    "Authorization: Bearer " + userToken + "\r\n", null)).toString().startsWith("HTTP/1.1 403"));

            // /web drawer routes enforce the same allow rules (no auth bypass via web UI)
            assertTrue(server.handle(req("GET", "/web/items/_create", null, null))
                    .toString().startsWith("HTTP/1.1 302"));
            assertTrue(server.handle(req("POST", "/web/items/_record/" + itemId + "/delete",
                    "Content-Type: application/x-www-form-urlencoded\r\n", "")).toString().startsWith("HTTP/1.1 401"));
            assertTrue(server.handle(req("POST", "/web/items/_record/" + itemId + "/delete",
                    "Authorization: Bearer " + userToken + "\r\nContent-Type: application/x-www-form-urlencoded\r\n", ""))
                    .toString().startsWith("HTTP/1.1 403"));
            var adminLogin = server.handle(req("POST", "/api/auth/login", "Content-Type: application/json\r\n",
                    "{\"email\":\"admin@example.com\",\"password\":\"pw-admin\"}"));
            String adminToken = JSON.readTree(bodyOf(adminLogin)).get("token").asText();
            assertTrue(server.handle(req("POST", "/web/items/_record/" + itemId + "/delete",
                    "Authorization: Bearer " + adminToken + "\r\nContent-Type: application/x-www-form-urlencoded\r\n", ""))
                    .toString().startsWith("HTTP/1.1 200"));

            // Web login GET & POST
            String loginPage = server.handle(req("GET", "/web/login", null, null)).toString();
            assertTrue(loginPage.startsWith("HTTP/1.1 200"));
            assertTrue(loginPage.contains("Sign in"));
            assertTrue(server.handle(req("POST", "/web/login", "Content-Type: application/x-www-form-urlencoded\r\n",
                    "email=admin%40example.com&password=bad")).toString().startsWith("HTTP/1.1 401"));
            assertTrue(server.handle(req("POST", "/web/login", "Content-Type: application/x-www-form-urlencoded\r\n",
                    "email=admin%40example.com&password=pw-admin")).toString().startsWith("HTTP/1.1 302"));

            // Logout invalidates session
            String logout = server.handle(req("POST", "/api/auth/logout",
                    "Authorization: Bearer " + userToken + "\r\n", null)).toString();
            assertTrue(logout.startsWith("HTTP/1.1 204"), logout);
            assertTrue(server.handle(req("GET", "/api/auth/me",
                    "Authorization: Bearer " + userToken + "\r\n", null)).toString().startsWith("HTTP/1.1 401"));
        }
    }
}
