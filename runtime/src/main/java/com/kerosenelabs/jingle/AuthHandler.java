package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.orm.AuthStore;
import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Handles {@code /api/auth/*} and {@code /web/login|logout} routes plus session token extraction. */
final class AuthHandler {
    private static final Duration SESSION_TTL = Duration.ofHours(24);
    private static final String SESSION_COOKIE = "jingle_session";

    private final AuthStore auth;
    private final ObjectMapper json;
    private final ServerLog log;
    private final boolean noStore;

    AuthHandler(AuthStore auth, ObjectMapper json, ServerLog log, boolean noStore) {
        this.auth = auth;
        this.json = json;
        this.log = log;
        this.noStore = noStore;
    }

    HttpResponse handleApi(String id, String method, String target, HttpRequest request, long started) {
        try {
            if (method.equals("POST") && target.equals("/api/auth/login")) {
                var body = json.readTree(request.getContent() == null ? "{}" : request.getContent());
                String email = body.has("email") && body.get("email").isTextual() ? body.get("email").asText() : null;
                String password = body.has("password") && body.get("password").isTextual() ? body.get("password").asText() : null;
                var user = auth.authenticate(email, password);
                if (user.isEmpty()) {
                    log.webRequest(id, method, target, 401, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.UNAUTHORIZED, "invalid_credentials", noStore);
                }
                String token = auth.createSession(user.get(), SESSION_TTL);
                var headers = LocalServer.responseHeaders(id, noStore);
                headers.put("Cache-Control", "no-store");
                headers.put("Set-Cookie", sessionCookie(token));
                var payload = Map.of("token", token, "user", Map.of(
                        "id", user.get().id(), "email", user.get().email(), "role", user.get().role()));
                log.webRequest(id, method, target, 200, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.OK)
                        .contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(payload)).build();
            }
            if (method.equals("POST") && target.equals("/api/auth/logout")) {
                String token = extractToken(request);
                if (token != null) auth.deleteSession(token);
                var headers = LocalServer.responseHeaders(id, noStore);
                headers.put("Set-Cookie", clearedSessionCookie());
                log.webRequest(id, method, target, 204, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.NO_CONTENT).build();
            }
            if (method.equals("GET") && target.equals("/api/auth/me")) {
                String token = extractToken(request);
                var user = auth.findSession(token);
                if (user.isEmpty()) {
                    log.webRequest(id, method, target, 401, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.UNAUTHORIZED, "authentication_required", noStore);
                }
                var headers = LocalServer.responseHeaders(id, noStore);
                headers.put("Cache-Control", "no-store");
                var payload = Map.of("id", user.get().id(), "email", user.get().email(), "role", user.get().role());
                log.webRequest(id, method, target, 200, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.OK)
                        .contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(payload)).build();
            }
            return LocalServer.failure(id, HttpStatus.NOT_FOUND, "not_found", noStore);
        } catch (IllegalArgumentException invalid) {
            log.webRequest(id, method, target, 400, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.BAD_REQUEST, "invalid_request", noStore);
        } catch (Exception error) {
            log.requestFailed(id, method, target, error, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", noStore);
        }
    }

    HttpResponse handleWeb(WebUi activeUi, String id, String method, String target, HttpRequest request, long started) {
        try {
            if (target.equals(Program.WEB_PREFIX + "/login")) {
                if (method.equals("GET")) {
                    var page = activeUi.loginPage(200, null);
                    var headers = LocalServer.responseHeaders(id, noStore);
                    headers.putAll(page.headers());
                    log.webRequest(id, method, target, 200, System.nanoTime() - started);
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.OK)
                            .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                }
                if (method.equals("POST")) {
                    var form = parseForm(request.getContent());
                    var user = auth.authenticate(form.get("email"), form.get("password"));
                    if (user.isEmpty()) {
                        var page = activeUi.loginPage(401, "Invalid email or password.");
                        var headers = LocalServer.responseHeaders(id, noStore);
                        headers.putAll(page.headers());
                        log.webRequest(id, method, target, 401, System.nanoTime() - started);
                        return new HttpResponse.Builder().headers(headers).status(HttpStatus.UNAUTHORIZED)
                                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                    }
                    String token = auth.createSession(user.get(), SESSION_TTL);
                    var headers = LocalServer.responseHeaders(id, noStore);
                    headers.put("Location", Program.WEB_PREFIX);
                    headers.put("Cache-Control", "no-store");
                    headers.put("Set-Cookie", sessionCookie(token));
                    log.webRequest(id, method, target, 302, System.nanoTime() - started);
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.FOUND).content("").build();
                }
                return LocalServer.failure(id, HttpStatus.METHOD_NOT_ALLOWED, "method_not_allowed", noStore);
            }
            if (method.equals("POST")) {
                String token = extractToken(request);
                if (token != null) auth.deleteSession(token);
                var headers = LocalServer.responseHeaders(id, noStore);
                headers.put("Location", Program.WEB_PREFIX + "/login");
                headers.put("Cache-Control", "no-store");
                headers.put("Set-Cookie", clearedSessionCookie());
                log.webRequest(id, method, target, 302, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.FOUND).content("").build();
            }
            return LocalServer.failure(id, HttpStatus.METHOD_NOT_ALLOWED, "method_not_allowed", noStore);
        } catch (Exception error) {
            log.requestFailed(id, method, target, error, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", noStore);
        }
    }

    static String extractToken(HttpRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length()).strip();
            if (!token.isEmpty()) return token;
        }
        String cookie = request.getHeader("Cookie");
        if (cookie != null) {
            for (String part : cookie.split(";")) {
                String trimmed = part.strip();
                if (trimmed.startsWith(SESSION_COOKIE + "=")) {
                    String value = trimmed.substring(SESSION_COOKIE.length() + 1).strip();
                    if (!value.isEmpty()) return value;
                }
            }
        }
        return null;
    }

    private static String sessionCookie(String token) {
        return SESSION_COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict; Secure";
    }

    private static String clearedSessionCookie() {
        return SESSION_COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict; Secure";
    }

    private static Map<String, String> parseForm(String body) {
        var result = new HashMap<String, String>();
        if (body == null || body.isEmpty()) return result;
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            result.put(key, value);
        }
        return result;
    }
}
