package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.orm.AuthStore;
import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Handles built-in {@code /api/auth/*} and {@code /web/login|logout} authentication routes plus
 * session token extraction.
 *
 * <p>Enforces same-origin CSRF checks on state-changing requests, bounds concurrent PBKDF2 login
 * verifications via a semaphore ({@value #MAX_CONCURRENT_LOGINS}), applies per-account lockout
 * windows after repeated failures ({@value #MAX_FAILED_ATTEMPTS} failures per 60 seconds), and
 * issues {@code HttpOnly; SameSite=Strict; Secure} session cookies.</p>
 */
final class AuthHandler {
    private static final Duration SESSION_TTL = Duration.ofHours(24);
    static final String SESSION_COOKIE = "jingle_session";
    private static final int MAX_CONCURRENT_LOGINS = 8;
    private static final int MAX_FAILED_ATTEMPTS = 10;
    private static final long LOCKOUT_WINDOW_NANOS = Duration.ofSeconds(60).toNanos();
    private static final int MAX_TRACKED_ACCOUNTS = 4_096;
    private static final Pattern FORM_CONTENT_TYPE = Pattern.compile(
            "(?i)application/x-www-form-urlencoded(?:\\s*;\\s*charset\\s*=\\s*(?:utf-8|\"utf-8\"))?");

    /**
     * Tracks failed login attempts for a single account within a fixed rolling window.
     *
     * @param count            number of consecutive failures in the current window
     * @param windowStartNanos monotonic timestamp when the window started
     */
    private record FailureWindow(int count, long windowStartNanos) {}

    private final Supplier<AuthStore> authSupplier;
    private final ObjectMapper json;
    private final ServerLog log;
    private final boolean sharedMode;
    private final Semaphore loginPermits = new Semaphore(MAX_CONCURRENT_LOGINS);
    private final ConcurrentHashMap<String, FailureWindow> failedLogins = new ConcurrentHashMap<>();

    /**
     * Creates an authentication handler using a fixed {@link AuthStore}.
     *
     * @param auth       user and session store
     * @param json       JSON serializer/parser
     * @param log        structured server logger
     * @param sharedMode {@code true} when deployment-wide shared access is enabled
     */
    AuthHandler(AuthStore auth, ObjectMapper json, ServerLog log, boolean sharedMode) {
        this(() -> auth, json, log, sharedMode);
    }

    /**
     * Creates an authentication handler resolving {@link AuthStore} dynamically per request.
     *
     * @param authSupplier supplier yielding the active {@link AuthStore}
     * @param json         JSON serializer/parser
     * @param log          structured server logger
     * @param sharedMode   {@code true} when deployment-wide shared access is enabled
     */
    AuthHandler(Supplier<AuthStore> authSupplier, ObjectMapper json, ServerLog log, boolean sharedMode) {
        this.authSupplier = authSupplier;
        this.json = json;
        this.log = log;
        this.sharedMode = sharedMode;
    }

    /**
     * Handles {@code /api/auth/{login,logout,me}} JSON API requests.
     *
     * @param id      request ID
     * @param method  HTTP method
     * @param action  auth action segment ({@code "login"}, {@code "logout"}, or {@code "me"})
     * @param request incoming HTTP request
     * @param started request start timestamp from {@link System#nanoTime()}
     * @param hsts    {@code true} to emit Strict-Transport-Security headers
     * @return JSON API response
     */
    HttpResponse handleApi(String id, String method, String action, HttpRequest request, long started, boolean hsts) {
        String route = switch (action) {
            case "login" -> "/api/auth/login";
            case "logout" -> "/api/auth/logout";
            case "me" -> "/api/auth/me";
            default -> null;
        };
        AuthStore auth = authSupplier.get();
        if (auth == null || route == null) {
            log.webRequest(id, method, null, 404, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.NOT_FOUND, "not_found", true, false, hsts);
        }
        try {
            if (!method.equals("GET") && !SharedAccess.allowsWrite(
                    request.getHeader("Sec-Fetch-Site"), request.getHeader("Origin"), request.getHeader("Host"))) {
                log.webRequest(id, method, route, 403, System.nanoTime() - started);
                return LocalServer.failure(id, HttpStatus.FORBIDDEN, "cross_origin_request", true, false, hsts);
            }
            if (action.equals("login")) {
                if (!method.equals("POST")) {
                    return methodNotAllowed(id, method, route, "POST", started, hsts);
                }
                if (!JsonBody.supports(request.getHeader("Content-Type"))) {
                    log.webRequest(id, method, route, 415, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type", true, false, hsts);
                }
                var body = json.readTree(request.getContent() == null ? "{}" : request.getContent());
                String email = body.has("email") && body.get("email").isTextual() ? body.get("email").asText() : null;
                String password = body.has("password") && body.get("password").isTextual() ? body.get("password").asText() : null;
                String rateKey = rateLimitKey(email);
                if (isRateLimited(rateKey)) {
                    log.webRequest(id, method, route, 503, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.SERVICE_UNAVAILABLE, "too_many_attempts", true, false, hsts);
                }
                Optional<AuthStore.User> user = authenticateBounded(auth, email, password);
                if (user == null) {
                    log.webRequest(id, method, route, 503, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.SERVICE_UNAVAILABLE, "too_many_attempts", true, false, hsts);
                }
                if (user.isEmpty()) {
                    recordFailure(rateKey);
                    log.webRequest(id, method, route, 401, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.UNAUTHORIZED, "invalid_credentials", true, false, hsts);
                }
                clearFailures(rateKey);
                String token = auth.createSession(user.get(), SESSION_TTL);
                var headers = LocalServer.responseHeaders(id, true, hsts);
                headers.put("Set-Cookie", sessionCookie(token));
                var payload = Map.of("token", token, "user", Map.of(
                        "id", user.get().id(), "email", user.get().email(), "role", user.get().role()));
                log.webRequest(id, method, route, 200, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.OK)
                        .contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(payload)).build();
            }
            if (action.equals("logout")) {
                if (!method.equals("POST")) {
                    return methodNotAllowed(id, method, route, "POST", started, hsts);
                }
                if ((sharedMode || usesCookieOnly(request))
                        && !hasBrowserOrigin(request)
                        && !JsonBody.supports(request.getHeader("Content-Type"))) {
                    log.webRequest(id, method, route, 415, System.nanoTime() - started);
                    return LocalServer.failure(id, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type", true, false, hsts);
                }
                String token = extractToken(request);
                if (token != null) auth.deleteSession(token);
                var headers = LocalServer.responseHeaders(id, true, hsts);
                headers.put("Set-Cookie", clearedSessionCookie());
                log.webRequest(id, method, route, 204, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.NO_CONTENT).build();
            }
            if (!method.equals("GET")) {
                return methodNotAllowed(id, method, route, "GET", started, hsts);
            }
            String token = extractToken(request);
            var user = auth.findSession(token);
            if (user.isEmpty()) {
                log.webRequest(id, method, route, 401, System.nanoTime() - started);
                return LocalServer.failure(id, HttpStatus.UNAUTHORIZED, "authentication_required", true, false, hsts);
            }
            var headers = LocalServer.responseHeaders(id, true, hsts);
            var payload = Map.of("id", user.get().id(), "email", user.get().email(), "role", user.get().role());
            log.webRequest(id, method, route, 200, System.nanoTime() - started);
            return new HttpResponse.Builder().headers(headers).status(HttpStatus.OK)
                    .contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(payload)).build();
        } catch (IllegalArgumentException invalid) {
            log.webRequest(id, method, route, 400, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.BAD_REQUEST, "invalid_request", true, false, hsts);
        } catch (Exception error) {
            log.requestFailed(id, method, route, error, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", true, false, hsts);
        }
    }

    /**
     * Handles {@code /web/login} and {@code /web/logout} HTML form requests.
     *
     * @param activeUi active web UI renderer
     * @param id       request ID
     * @param method   HTTP method
     * @param action   {@code "login"} or {@code "logout"}
     * @param request  incoming HTTP request
     * @param started  request start timestamp from {@link System#nanoTime()}
     * @param hsts     {@code true} to emit Strict-Transport-Security headers
     * @return HTML or redirect response
     */
    HttpResponse handleWeb(WebUi activeUi, String id, String method, String action, HttpRequest request, long started, boolean hsts) {
        String route = action.equals("login") ? "/web/login" : "/web/logout";
        boolean hxRequest = "true".equalsIgnoreCase(request.getHeader("HX-Request"));
        AuthStore auth = authSupplier.get();
        if (auth == null) {
            var page = activeUi.failure(404, hxRequest, Program.Principal.ANONYMOUS);
            var headers = new HashMap<>(page.headers());
            headers.put(LocalServer.REQUEST_ID, id);
            if (hsts) headers.put("Strict-Transport-Security", "max-age=31536000");
            log.webRequest(id, method, route, 404, System.nanoTime() - started);
            return new HttpResponse.Builder().headers(headers).status(HttpStatus.NOT_FOUND)
                    .contentType(MimeType.TEXT_HTML).content(page.body()).build();
        }
        try {
            if (!method.equals("GET")) {
                boolean allowedOrigin = SharedAccess.allowsWrite(
                        request.getHeader("Sec-Fetch-Site"), request.getHeader("Origin"), request.getHeader("Host"));
                if (!allowedOrigin || (sharedMode && !hasBrowserOrigin(request))) {
                    var page = activeUi.failure(403, hxRequest, Program.Principal.ANONYMOUS);
                    var headers = new HashMap<>(page.headers());
                    headers.put(LocalServer.REQUEST_ID, id);
                    if (hsts) headers.put("Strict-Transport-Security", "max-age=31536000");
                    log.webRequest(id, method, route, 403, System.nanoTime() - started);
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.FORBIDDEN)
                            .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                }
            }
            if (action.equals("login")) {
                if (method.equals("GET")) {
                    var page = activeUi.loginPage(200, null);
                    var headers = LocalServer.responseHeaders(id, true, hsts);
                    headers.putAll(page.headers());
                    log.webRequest(id, method, route, 200, System.nanoTime() - started);
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.OK)
                            .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                }
                if (method.equals("POST")) {
                    String contentType = request.getHeader("Content-Type");
                    if (contentType == null || !FORM_CONTENT_TYPE.matcher(contentType.strip()).matches()) {
                        var page = activeUi.loginPage(415, "Expected form submission.");
                        var headers = LocalServer.responseHeaders(id, true, hsts);
                        headers.putAll(page.headers());
                        log.webRequest(id, method, route, 415, System.nanoTime() - started);
                        return new HttpResponse.Builder().headers(headers).status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                    }
                    Map<String, String> form;
                    try {
                        form = parseForm(request.getContent());
                    } catch (IllegalArgumentException malformed) {
                        var page = activeUi.loginPage(400, "We couldn't read that sign-in form.");
                        var headers = LocalServer.responseHeaders(id, true, hsts);
                        headers.putAll(page.headers());
                        log.webRequest(id, method, route, 400, System.nanoTime() - started);
                        return new HttpResponse.Builder().headers(headers).status(HttpStatus.BAD_REQUEST)
                                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                    }
                    String email = form.get("email");
                    String password = form.get("password");
                    String rateKey = rateLimitKey(email);
                    if (isRateLimited(rateKey)) {
                        var page = activeUi.loginPage(503, "Too many sign-in attempts. Please wait a minute and try again.");
                        var headers = LocalServer.responseHeaders(id, true, hsts);
                        headers.putAll(page.headers());
                        log.webRequest(id, method, route, 503, System.nanoTime() - started);
                        return new HttpResponse.Builder().headers(headers).status(HttpStatus.SERVICE_UNAVAILABLE)
                                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                    }
                    Optional<AuthStore.User> user = authenticateBounded(auth, email, password);
                    if (user == null) {
                        var page = activeUi.loginPage(503, "Sign-in is busy right now. Try again in a moment.");
                        var headers = LocalServer.responseHeaders(id, true, hsts);
                        headers.putAll(page.headers());
                        log.webRequest(id, method, route, 503, System.nanoTime() - started);
                        return new HttpResponse.Builder().headers(headers).status(HttpStatus.SERVICE_UNAVAILABLE)
                                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                    }
                    if (user.isEmpty()) {
                        recordFailure(rateKey);
                        var page = activeUi.loginPage(401, "Invalid email or password.");
                        var headers = LocalServer.responseHeaders(id, true, hsts);
                        headers.putAll(page.headers());
                        log.webRequest(id, method, route, 401, System.nanoTime() - started);
                        return new HttpResponse.Builder().headers(headers).status(HttpStatus.UNAUTHORIZED)
                                .contentType(MimeType.TEXT_HTML).content(page.body()).build();
                    }
                    clearFailures(rateKey);
                    String token = auth.createSession(user.get(), SESSION_TTL);
                    var headers = LocalServer.responseHeaders(id, true, hsts);
                    headers.put("Location", Program.WEB_PREFIX);
                    headers.put("Set-Cookie", sessionCookie(token));
                    log.webRequest(id, method, route, 302, System.nanoTime() - started);
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.FOUND).content("").build();
                }
                return methodNotAllowed(id, method, route, "GET, POST", started, hsts);
            }
            if (method.equals("POST")) {
                String token = extractToken(request);
                if (token != null) auth.deleteSession(token);
                var headers = LocalServer.responseHeaders(id, true, hsts);
                headers.put("Location", Program.WEB_PREFIX + "/login");
                headers.put("Set-Cookie", clearedSessionCookie());
                log.webRequest(id, method, route, 302, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.FOUND).content("").build();
            }
            return methodNotAllowed(id, method, route, "POST", started, hsts);
        } catch (Exception error) {
            log.requestFailed(id, method, route, error, System.nanoTime() - started);
            return LocalServer.failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", true, false, hsts);
        }
    }

    /**
     * Builds a {@code 405 Method Not Allowed} JSON response with an {@code Allow} header.
     *
     * @param id      request ID
     * @param method  disallowed HTTP method
     * @param route   static route label for logging
     * @param allow   value for the HTTP {@code Allow} header
     * @param started request start timestamp from {@link System#nanoTime()}
     * @param hsts    {@code true} to emit Strict-Transport-Security headers
     * @return 405 JSON response
     */
    private HttpResponse methodNotAllowed(String id, String method, String route, String allow, long started, boolean hsts) {
        var headers = LocalServer.responseHeaders(id, true, hsts);
        headers.put("Allow", allow);
        log.webRequest(id, method, route, 405, System.nanoTime() - started);
        return new HttpResponse.Builder().headers(headers).status(HttpStatus.METHOD_NOT_ALLOWED)
                .contentType(MimeType.APPLICATION_JSON)
                .content("{\"code\":\"method_not_allowed\",\"requestId\":\"" + id + "\"}").build();
    }

    /**
     * Runs {@link AuthStore#authenticate(String, String)} only when a login concurrency permit is
     * immediately available, returning {@code null} when saturated to protect CPU from PBKDF2 floods.
     *
     * @param auth     active auth store
     * @param email    supplied email address
     * @param password supplied plaintext password
     * @return authenticated user, empty if invalid credentials, or {@code null} if login is busy
     * @throws Exception if the underlying auth store fails
     */
    private Optional<AuthStore.User> authenticateBounded(AuthStore auth, String email, String password) throws Exception {
        if (!loginPermits.tryAcquire()) return null;
        try {
            return auth.authenticate(email, password);
        } finally {
            loginPermits.release();
        }
    }

    /**
     * Normalizes an email address into a rate-limit bucket key, falling back to {@code _anonymous_}
     * for missing, blank, or oversized inputs.
     *
     * @param email candidate email string
     * @return normalized bucket key
     */
    private static String rateLimitKey(String email) {
        if (email == null || email.isBlank() || email.length() > 254) return "_anonymous_";
        return email.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Checks whether {@code key} has reached the failed-attempt threshold within the active lockout
     * window, evicting expired windows lazily.
     *
     * @param key normalized account bucket key
     * @return {@code true} if login attempts for {@code key} are temporarily locked out
     */
    private boolean isRateLimited(String key) {
        FailureWindow window = failedLogins.get(key);
        if (window == null) return false;
        if (System.nanoTime() - window.windowStartNanos() > LOCKOUT_WINDOW_NANOS) {
            failedLogins.remove(key, window);
            return false;
        }
        return window.count() >= MAX_FAILED_ATTEMPTS;
    }

    /**
     * Increments the failure counter for {@code key}, pruning expired entries when the tracked map
     * reaches {@value #MAX_TRACKED_ACCOUNTS}.
     *
     * @param key normalized account bucket key
     */
    private void recordFailure(String key) {
        if (failedLogins.size() >= MAX_TRACKED_ACCOUNTS && !failedLogins.containsKey(key)) {
            long now = System.nanoTime();
            failedLogins.entrySet().removeIf(e -> now - e.getValue().windowStartNanos() > LOCKOUT_WINDOW_NANOS);
            if (failedLogins.size() >= MAX_TRACKED_ACCOUNTS) return;
        }
        long now = System.nanoTime();
        failedLogins.compute(key, (ignored, prev) -> {
            if (prev == null || now - prev.windowStartNanos() > LOCKOUT_WINDOW_NANOS) {
                return new FailureWindow(1, now);
            }
            return new FailureWindow(prev.count() + 1, prev.windowStartNanos());
        });
    }

    /**
     * Clears any recorded failure window for {@code key} after a successful sign-in.
     *
     * @param key normalized account bucket key
     */
    private void clearFailures(String key) {
        failedLogins.remove(key);
    }

    /**
     * Returns whether {@code request} authenticates solely via the session cookie (without a Bearer header).
     *
     * @param request incoming HTTP request
     * @return {@code true} if no Bearer token is present and a session cookie is set
     */
    static boolean usesCookieOnly(HttpRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ") && !header.substring("Bearer ".length()).strip().isEmpty()) {
            return false;
        }
        return extractCookieToken(request) != null;
    }

    /**
     * Returns whether the request carries an explicit {@code Origin} header or
     * {@code Sec-Fetch-Site: same-origin}.
     *
     * @param request incoming HTTP request
     * @return {@code true} if browser origin metadata is present
     */
    private static boolean hasBrowserOrigin(HttpRequest request) {
        return request.getHeader("Origin") != null || "same-origin".equals(request.getHeader("Sec-Fetch-Site"));
    }

    /**
     * Extracts a session token from the {@code Authorization: Bearer} header or {@code jingle_session} cookie.
     *
     * @param request incoming HTTP request
     * @return raw session token, or {@code null} if none is present
     */
    static String extractToken(HttpRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length()).strip();
            if (!token.isEmpty()) return token;
        }
        return extractCookieToken(request);
    }

    /**
     * Extracts the {@code jingle_session} value from the {@code Cookie} header if present and non-empty.
     *
     * @param request incoming HTTP request
     * @return raw cookie session token, or {@code null}
     */
    private static String extractCookieToken(HttpRequest request) {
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

    /**
     * Formats the {@code Set-Cookie} header establishing a new hardened session cookie.
     *
     * @param token raw opaque session token
     * @return cookie header value with {@code HttpOnly; SameSite=Strict; Secure}
     */
    private static String sessionCookie(String token) {
        return SESSION_COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict; Secure";
    }

    /**
     * Formats the {@code Set-Cookie} header clearing the session cookie immediately ({@code Max-Age=0}).
     *
     * @return clearing cookie header value
     */
    private static String clearedSessionCookie() {
        return SESSION_COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict; Secure";
    }

    /**
     * Parses a bounded {@code application/x-www-form-urlencoded} body into key/value pairs.
     *
     * @param body raw request body
     * @return decoded form parameter map
     * @throws IllegalArgumentException if the body exceeds 16 KiB or contains invalid encoding
     */
    static Map<String, String> parseForm(String body) {
        var result = new HashMap<String, String>();
        if (body == null || body.isEmpty()) return result;
        if (body.getBytes(StandardCharsets.UTF_8).length > 16_384) {
            throw new IllegalArgumentException("Form body too large.");
        }
        for (String pair : body.split("&", -1)) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String rawKey = eq < 0 ? pair : pair.substring(0, eq);
            String rawValue = eq < 0 ? "" : pair.substring(eq + 1);
            String key = decodePercent(rawKey, true);
            String value = decodePercent(rawValue, true);
            result.put(key, value);
        }
        return result;
    }

    /**
     * Strictly percent-decodes a form component as UTF-8, rejecting incomplete escapes, non-ASCII hex
     * digits, invalid UTF-8 byte sequences, and NUL characters.
     *
     * @param raw         raw encoded component
     * @param plusAsSpace whether {@code '+'} decodes to a space character
     * @return decoded text
     * @throws IllegalArgumentException if encoding or decoded content is invalid
     */
    private static String decodePercent(String raw, boolean plusAsSpace) {
        if (raw.isEmpty()) return "";
        if (!raw.contains("%") && (!plusAsSpace || !raw.contains("+"))) return raw;
        var bytes = new ByteArrayOutputStream(raw.length());
        for (int i = 0; i < raw.length();) {
            char ch = raw.charAt(i);
            if (plusAsSpace && ch == '+') {
                bytes.write(' ');
                i++;
            } else if (ch == '%') {
                if (i + 2 >= raw.length()) throw new IllegalArgumentException("Invalid percent-encoding.");
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0 || raw.charAt(i + 1) > 127 || raw.charAt(i + 2) > 127) {
                    throw new IllegalArgumentException("Invalid percent-encoding.");
                }
                bytes.write((hi << 4) | lo);
                i += 3;
            } else {
                int next = i + 1;
                while (next < raw.length()) {
                    char n = raw.charAt(next);
                    if (n == '%' || (plusAsSpace && n == '+')) break;
                    next++;
                }
                bytes.writeBytes(raw.substring(i, next).getBytes(StandardCharsets.UTF_8));
                i = next;
            }
        }
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray()))
                    .toString();
            if (decoded.indexOf('\0') >= 0) throw new IllegalArgumentException("NUL character forbidden.");
            return decoded;
        } catch (CharacterCodingException badUtf8) {
            throw new IllegalArgumentException("Invalid UTF-8 sequence.", badUtf8);
        }
    }
}
