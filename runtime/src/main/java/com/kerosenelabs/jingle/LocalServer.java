package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.orm.AuthStore;
import com.kerosenelabs.jingle.ui.WebResponse;
import com.kerosenelabs.jingle.ui.WebUi;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.KindlingServer;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;
import com.kerosenelabs.kindling.exception.KindlingException;
import com.kerosenelabs.kindling.handler.ErrorHandler;
import com.kerosenelabs.kindling.handler.RequestHandler;

import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.io.PrintStream;
import java.net.BindException;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/** One Kindling dispatcher for the whole program. */
final class LocalServer extends RequestHandler {
    static final String REQUEST_ID = "X-Request-Id";
    private static final int MAX_INFLIGHT = 256;

    private final Function<Program.Input, Program.Outcome> service;
    private final Console console;
    private final Supplier<WebUi> webUi;
    private final Supplier<Map<String, Object>> openApi;
    private final ObjectMapper json;
    private final ServerLog log;
    private final SharedAccess access;
    private final Supplier<AuthStore> authSupplier;
    private final Supplier<Program> programSupplier;
    private final AuthHandler authHandler;
    private final AccessPolicy accessPolicy;
    private final Semaphore inflight = new Semaphore(MAX_INFLIGHT);
    private final AtomicLong requests = new AtomicLong();
    private volatile WebUi.AuditReader auditReader;
    private volatile boolean hsts;

    /**
     * Attaches an {@link WebUi.AuditReader} to enable the {@code /api/_audit} endpoint.
     *
     * @param reader audit log reader
     * @return this server instance
     */
    public LocalServer withAuditReader(WebUi.AuditReader reader) {
        this.auditReader = reader;
        return this;
    }

    /**
     * Creates a server without a web UI, OpenAPI spec, shared access, or user auth store.
     *
     * @param service program evaluator
     * @param json    JSON mapper
     * @param log     structured server logger
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, ObjectMapper json, ServerLog log) {
        this(service, new Console(false), () -> null, () -> null, json, log, null, () -> null, null);
    }

    /**
     * Creates a server with a static {@link WebUi} and no shared access or user auth store.
     *
     * @param service program evaluator
     * @param webUi   web console UI
     * @param json    JSON mapper
     * @param log     structured server logger
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, WebUi webUi, ObjectMapper json, ServerLog log) {
        this(service, new Console(false), () -> webUi, () -> null, json, log, null, () -> null, null);
    }

    /**
     * Creates a server with a static {@link WebUi} and optional {@link SharedAccess}.
     *
     * @param service program evaluator
     * @param console terminal color helper
     * @param webUi   web console UI
     * @param json    JSON mapper
     * @param log     structured server logger
     * @param access  optional shared password guard
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, WebUi webUi, ObjectMapper json,
                ServerLog log, SharedAccess access) {
        this(service, console, () -> webUi, () -> null, json, log, access, () -> null, null);
    }

    /**
     * Creates a server with dynamic {@link WebUi} and OpenAPI suppliers.
     *
     * @param service program evaluator
     * @param console terminal color helper
     * @param webUi   supplier for the active web UI
     * @param openApi supplier for the OpenAPI specification map
     * @param json    JSON mapper
     * @param log     structured server logger
     * @param access  optional shared password guard
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access) {
        this(service, console, webUi, openApi, json, log, access, () -> null, null);
    }

    /**
     * Creates a server with a fixed {@link AuthStore}.
     *
     * @param service program evaluator
     * @param console terminal color helper
     * @param webUi   supplier for the active web UI
     * @param openApi supplier for the OpenAPI specification map
     * @param json    JSON mapper
     * @param log     structured server logger
     * @param access  optional shared password guard
     * @param auth    user and session store
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access,
                AuthStore auth) {
        this(service, console, webUi, openApi, json, log, access, () -> auth, null);
    }

    /**
     * Creates a server with a fixed {@link AuthStore} and {@link Program} supplier.
     *
     * @param service         program evaluator
     * @param console         terminal color helper
     * @param webUi           supplier for the active web UI
     * @param openApi         supplier for the OpenAPI specification map
     * @param json            JSON mapper
     * @param log             structured server logger
     * @param access          optional shared password guard
     * @param auth            user and session store
     * @param programSupplier supplier for the active {@link Program}
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access,
                AuthStore auth, Supplier<Program> programSupplier) {
        this(service, console, webUi, openApi, json, log, access, () -> auth, programSupplier);
    }

    /**
     * Creates a server with suppliers for {@link WebUi}, OpenAPI, {@link AuthStore}, and {@link Program}.
     *
     * @param service         program evaluator
     * @param console         terminal color helper
     * @param webUi           supplier for the active web UI
     * @param openApi         supplier for the OpenAPI specification map
     * @param json            JSON mapper
     * @param log             structured server logger
     * @param access          optional shared password guard
     * @param authSupplier    supplier for the active {@link AuthStore}
     * @param programSupplier supplier for the active {@link Program}
     */
    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access,
                Supplier<AuthStore> authSupplier, Supplier<Program> programSupplier) {
        this.service = service;
        this.console = console;
        this.webUi = webUi;
        this.openApi = openApi;
        this.json = json;
        this.log = log;
        this.access = access;
        this.authSupplier = authSupplier == null ? () -> null : authSupplier;
        this.programSupplier = programSupplier;
        this.authHandler = new AuthHandler(this.authSupplier, json, log, access != null);
        this.accessPolicy = new AccessPolicy(log);
    }

    /**
     * Binds an HTTPS listener on {@code address:port} with {@code "dev"} banner version and serves requests until stopped.
     *
     * @param address bind address
     * @param port    TCP port ({@code 0} for ephemeral)
     * @param tls     TLS identity
     * @param out     startup banner stream
     * @throws IOException if binding or installing the Kindling handler fails
     */
    void serve(InetAddress address, int port, LocalTls tls, PrintStream out) throws IOException {
        serve(address, port, tls, out, "dev");
    }

    /**
     * Binds an HTTPS listener on {@code address:port} and serves requests until stopped.
     *
     * @param address bind address
     * @param port    TCP port ({@code 0} for ephemeral)
     * @param tls     TLS identity
     * @param out     startup banner stream
     * @param version version label printed in the startup banner
     * @throws IOException if validation, binding, or installing the Kindling handler fails
     */
    void serve(InetAddress address, int port, LocalTls tls, PrintStream out, String version) throws IOException {
        if (!address.isLoopbackAddress() && (tls.certificate() != null || access == null)) {
            throw new IOException("A non-loopback listener requires a configured TLS identity and shared access.");
        }
        this.hsts = tls.certificate() == null;
        var server = KindlingServer.getInstance();
        try {
            server.installRequestHandler(this);
        } catch (KindlingException e) {
            throw new IOException("Cannot install Kindling handler", e);
        }
        String host = address.getHostAddress();
        if (host.contains(":")) host = "[" + host + "]";
        try (var listener = (SSLServerSocket) tls.context().getServerSocketFactory()
                .createServerSocket(port, 32, address)) {
            listener.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            if (console.isColor()) {
                console.printBanner(out, version, "Write less. Get some REST.");
            }
            if (tls.certificate() != null) {
                out.println(console.dim("Certificate: ") + console.cyan(tls.certificate().toString()));
            }
            String bound = host + ":" + listener.getLocalPort();
            out.println(console.green("Listening on ") + console.bold(console.cyan("https://" + bound)));
            if (webUi.get() != null) {
                out.println(console.purple("Web UI: ") + console.bold(console.gold("https://" + bound + Program.WEB_PREFIX)));
            }
            if (console.isColor()) out.println();
            out.flush();
            serveLogged(server, listener, bound);
        } catch (BindException e) {
            String message = port == 0 ? "Cannot bind an available port on " + host + "."
                    : "Cannot bind " + host + ":" + port + ". Try --port 0.";
            throw new IOException(message, e);
        }
    }

    /**
     * Accepts all incoming HTTP requests for dispatch.
     *
     * @param request incoming Kindling HTTP request
     * @return always {@code true}
     */
    @Override
    public boolean accepts(HttpRequest request) {
        return true;
    }

    /**
     * Installs the transport error handler, registers the JVM shutdown hook, logs listener startup,
     * and blocks inside {@code KindlingServer.serve(SSLServerSocket)}.
     *
     * @param server   active Kindling server instance
     * @param listener bound TLS server socket
     * @param bound    formatted {@code host:port} string for logging
     * @throws IOException if the underlying socket accept loop fails
     */
    private void serveLogged(KindlingServer server, SSLServerSocket listener, String bound) throws IOException {
        long started = System.nanoTime();
        server.setErrorHandler(new TransportErrors());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> log.stopped(requests.get(), System.nanoTime() - started)));
        log.started(bound);
        server.serve(listener);
    }

    /** Failures outside {@link #handle}. Their messages can quote the client, so only the log's safe fields are kept. */
    private final class TransportErrors implements ErrorHandler {
        /**
         * Logs a malformed HTTP request rejected before routing and returns a structured JSON error.
         *
         * @param error rejection or parse exception
         * @return JSON error response matching the rejected HTTP status
         */
        @Override
        public HttpResponse onMalformedRequest(Exception error) {
            String id = workerId(Thread.currentThread());
            HttpStatus status = error instanceof HttpRequest.Rejected rejected ? rejected.status() : HttpStatus.BAD_REQUEST;
            log.malformedRequest(id, status.getNumber(), error);
            return failure(id, status, status == HttpStatus.BAD_REQUEST ? "malformed_request"
                    : status.name().toLowerCase(Locale.ROOT), status == HttpStatus.UNAUTHORIZED && access != null);
        }

        /**
         * Logs an uncaught failure thrown outside normal handler dispatch and returns a generic 500 JSON error.
         *
         * @param request incoming HTTP request (may be partially populated)
         * @param error   uncaught throwable
         * @return 500 JSON error response
         */
        @Override
        public HttpResponse onHandlerFailure(HttpRequest request, Throwable error) {
            String id = workerId(Thread.currentThread());
            log.workerFailed(id, error);
            return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", false);
        }

        /**
         * Logs a connection-level I/O failure occurring during TLS handshake, read, or write.
         *
         * @param phase transport connection phase where the failure occurred
         * @param error I/O failure
         */
        @Override
        public void onConnectionFailure(ConnectionPhase phase, IOException error) {
            log.connectionFailed(workerId(Thread.currentThread()), phase.name().toLowerCase(Locale.ROOT), error);
        }
    }

    /**
     * Extracts the request correlation ID from a Kindling worker thread name ({@code req:UUID}).
     *
     * @param worker active worker thread
     * @return extracted UUID suffix, or the raw thread name if unprefixed
     */
    private static String workerId(Thread worker) {
        String name = worker.getName();
        return name.startsWith("req:") ? name.substring(4) : name;
    }

    /**
     * Handles an incoming HTTP request under the inflight concurrency bound.
     *
     * @param request incoming Kindling HTTP request
     * @return HTTP response to send to the client
     */
    @Override
    public HttpResponse handle(HttpRequest request) {
        long started = System.nanoTime();
        requests.incrementAndGet();
        String id = workerId(Thread.currentThread());
        String method = request.getHttpMethod().name();
        if (!inflight.tryAcquire()) {
            log.webRequest(id, method, null, 503, System.nanoTime() - started);
            return failure(id, HttpStatus.SERVICE_UNAVAILABLE, "server_busy", false);
        }
        try {
            return dispatch(request, id, method, started);
        } finally {
            inflight.release();
        }
    }

    /**
     * Routes an incoming request across shared-access checks, built-in {@code /api/auth/*},
     * {@code /api/_audit}, {@code /openapi.json}, {@code /web/*}, and the Jingle JSON API.
     *
     * @param request incoming HTTP request
     * @param id      request correlation ID
     * @param method  HTTP method name
     * @param started monotonic start timestamp from {@link System#nanoTime()}
     * @return dispatched HTTP response
     */
    private HttpResponse dispatch(HttpRequest request, String id, String method, long started) {
        if (access != null && !access.accepts(request.getHeader("Authorization"))) {
            log.webRequest(id, method, null, 401, System.nanoTime() - started);
            return failure(id, HttpStatus.UNAUTHORIZED, "authentication_required", true);
        }
        String target = request.getResource();
        List<String> segments = decodedPathSegments(target);

        if (segments != null && segments.size() >= 2 && segments.get(0).equals("api") && segments.get(1).equals("auth")
                && authSupplier.get() != null) {
            String action = segments.size() == 3 ? segments.get(2) : "";
            return authHandler.handleApi(id, method, action, request, started, hsts);
        }

        Program.Principal principal;
        try {
            principal = resolvePrincipal(request);
        } catch (IOException authUnavailable) {
            log.requestFailed(id, method, null, authUnavailable, System.nanoTime() - started);
            return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", false);
        }

        if (segments != null && segments.equals(List.of("api", "_audit")) && auditReader != null) {
            if (!method.equals("GET")) {
                var headers = responseHeaders(id);
                headers.put("Allow", "GET");
                log.webRequest(id, method, "/api/_audit", 405, System.nanoTime() - started);
                return new HttpResponse.Builder().headers(headers).status(HttpStatus.METHOD_NOT_ALLOWED)
                        .contentType(MimeType.APPLICATION_JSON)
                        .content("{\"code\":\"method_not_allowed\",\"requestId\":\"" + id + "\"}").build();
            }
            if (!principal.allows("role:admin")) {
                int code = principal.isAuthenticated() ? 403 : 401;
                log.webRequest(id, method, "/api/_audit", code, System.nanoTime() - started);
                return failure(id, code == 401 ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN,
                        code == 401 ? "authentication_required" : "forbidden", false);
            }
            Request parsed;
            try {
                parsed = Request.parse(target);
            } catch (Request.BadInput badQuery) {
                log.webRequest(id, method, "/api/_audit", 400, System.nanoTime() - started);
                return failure(id, HttpStatus.BAD_REQUEST, badQuery.failure().code(), false);
            }
            try {
                String resource = parsed.query().get("resource");
                String recordId = parsed.query().get("recordId");
                int limit = 50;
                String rawLimit = parsed.query().get("limit");
                if (rawLimit != null) {
                    try {
                        limit = Math.max(1, Math.min(Integer.parseInt(rawLimit), 200));
                    } catch (NumberFormatException ignored) {}
                }
                var items = auditReader.read(resource, recordId, limit);
                var response = new HttpResponse.Builder().headers(responseHeaders(id)).status(HttpStatus.OK)
                        .contentType(MimeType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("items", items))).build();
                log.webRequest(id, method, "/api/_audit", 200, System.nanoTime() - started);
                return response;
            } catch (Exception e) {
                log.requestFailed(id, method, "/api/_audit", e, System.nanoTime() - started);
                return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", false);
            }
        }

        if (segments != null && segments.equals(List.of("openapi.json"))) {
            Map<String, Object> spec = openApi.get();
            if (spec != null) {
                if (!method.equals("GET")) {
                    var headers = responseHeaders(id);
                    headers.put("Allow", "GET");
                    log.webRequest(id, method, "/openapi.json", 405, System.nanoTime() - started);
                    return new HttpResponse.Builder().headers(headers).status(HttpStatus.METHOD_NOT_ALLOWED)
                            .contentType(MimeType.APPLICATION_JSON)
                            .content("{\"code\":\"method_not_allowed\",\"requestId\":\"" + id + "\"}").build();
                }
                if (allRoutesProtected() && !principal.allows("authenticated")) {
                    log.webRequest(id, method, "/openapi.json", 401, System.nanoTime() - started);
                    return failure(id, HttpStatus.UNAUTHORIZED, "authentication_required", false);
                }
                try {
                    var response = new HttpResponse.Builder().headers(responseHeaders(id)).status(HttpStatus.OK)
                            .contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(spec)).build();
                    log.webRequest(id, method, "/openapi.json", 200, System.nanoTime() - started);
                    return response;
                } catch (Exception e) {
                    log.requestFailed(id, method, "/openapi.json", e, System.nanoTime() - started);
                    return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", false);
                }
            }
        }

        WebUi activeUi = webUi.get();
        if (activeUi != null && authSupplier.get() != null && segments != null && segments.size() == 2
                && segments.get(0).equals("web") && (segments.get(1).equals("login") || segments.get(1).equals("logout"))) {
            return authHandler.handleWeb(activeUi, id, method, segments.get(1), request, started, hsts);
        }
        if (activeUi != null && activeUi.handles(target)) {
            HttpResponse denied = accessPolicy.enforceWeb(activeUi, id, method, target, request,
                    principal, authSupplier.get() != null, hsts, started);
            if (denied != null) return denied;
            return handleWeb(activeUi, id, method, target, request, principal, started);
        }

        if (!method.equals("GET")) {
            if (!allowsSharedWrite(request)) {
                log.webRequest(id, method, null, 403, System.nanoTime() - started);
                return failure(id, HttpStatus.FORBIDDEN, "cross_origin_request", false);
            }
            // Enforce JSON media type when SharedAccess is active or when authenticating solely via browser cookie without Origin/Fetch-Metadata.
            if ((access != null || (AuthHandler.usesCookieOnly(request) && !hasBrowserOrigin(request)))
                    && !JsonBody.supports(request.getHeader("Content-Type"))) {
                log.webRequest(id, method, null, 415, System.nanoTime() - started);
                return failure(id, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type", false);
            }
        }

        Program.Outcome outcome = null;
        try {
            outcome = service.apply(new Program.Input(Program.Method.valueOf(method), target,
                    request.getContent(), request.getHeader("Content-Type"), principal));
            var headers = responseHeaders(id);
            if (!outcome.allowed().isEmpty()) {
                headers.put("Allow", String.join(", ", outcome.allowed().stream().map(Enum::name).toList()));
            }
            var builder = new HttpResponse.Builder().headers(headers).status(status(outcome.response().status()));
            if (outcome.response().status() != 204) {
                builder.contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(body(id, outcome)));
            }
            var response = builder.build();
            log.request(id, method, outcome, System.nanoTime() - started);
            return response;
        } catch (Exception e) {
            String endpoint = outcome == null ? null : outcome.endpoint();
            log.requestFailed(id, method, endpoint, e, System.nanoTime() - started);
            return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", false);
        }
    }

    /**
     * Resolves the caller {@link Program.Principal} from a session token, falling back to an
     * implicit {@code admin} principal when {@link SharedAccess} is enabled with zero configured users.
     *
     * @param request incoming HTTP request
     * @return authenticated or anonymous principal
     * @throws IOException if session lookup fails
     */
    private Program.Principal resolvePrincipal(HttpRequest request) throws IOException {
        AuthStore auth = authSupplier.get();
        String token = AuthHandler.extractToken(request);
        if (auth != null && token != null) {
            var user = auth.findSession(token);
            if (user.isPresent()) {
                return new Program.Principal(user.get().id(), user.get().email(), user.get().role());
            }
        }
        if (access != null && (auth == null || !auth.hasUsers())) {
            return new Program.Principal("jingle", null, "admin", true);
        }
        return Program.Principal.ANONYMOUS;
    }

    /**
     * Returns whether every declared API route requires authentication (used to decide whether
     * {@code /openapi.json} requires a signed-in caller).
     *
     * @return {@code true} if at least one route exists and none are marked {@code public}
     */
    private boolean allRoutesProtected() {
        if (programSupplier == null) return false;
        Program current = programSupplier.get();
        if (current == null) return false;
        var routes = Inspection.of(current).routes();
        return !routes.isEmpty() && routes.stream().noneMatch(r -> "public".equals(r.access()));
    }

    /**
     * Canonically parses and percent-decodes the path portion of {@code target} into segments.
     *
     * @param target raw request target (may include query string)
     * @return decoded segment list, or {@code null} if {@code target} is null or malformed
     */
    private static List<String> decodedPathSegments(String target) {
        if (target == null) return null;
        int q = target.indexOf('?');
        String pathOnly = q < 0 ? target : target.substring(0, q);
        try {
            return Request.parse(pathOnly).segments();
        } catch (Request.BadInput invalid) {
            return null;
        }
    }

    /**
     * Dispatches an authorized {@code /web} request after verifying same-origin CSRF rules on
     * non-GET requests.
     *
     * @param activeUi  active web console UI
     * @param id        request correlation ID
     * @param method    HTTP method name
     * @param target    raw request target
     * @param request   incoming HTTP request
     * @param principal resolved caller principal
     * @param started   monotonic start timestamp from {@link System#nanoTime()}
     * @return HTTP response produced for the web UI
     */
    private HttpResponse handleWeb(WebUi activeUi, String id, String method, String target,
                                   HttpRequest request, Program.Principal principal, long started) {
        String route = webRoute(target);
        boolean hxRequest = "true".equalsIgnoreCase(request.getHeader("HX-Request"));
        try {
            // HTML forms can post across sites without a CORS preflight; always verify Sec-Fetch-Site and Origin/Host.
            boolean refused = !method.equals("GET")
                    && (!allowsSharedWrite(request) || (access != null && !hasBrowserOrigin(request)));
            var response = webResponse(id, refused ? activeUi.failure(403, hxRequest, principal)
                    : activeUi.handle(method, target, request.getContent(), request.getHeader("Content-Type"), hxRequest, principal));
            log.webRequest(id, method, route, response.status(), System.nanoTime() - started);
            return response.http();
        } catch (Exception e) {
            log.requestFailed(id, method, route, e, System.nanoTime() - started);
            return webResponse(id, activeUi.failure(500, hxRequest, principal)).http();
        }
    }

    /**
     * Pairs an HTTP numeric status code with the materialized Kindling {@link HttpResponse}.
     *
     * @param status numeric HTTP status code
     * @param http   materialized Kindling response
     */
    private record Sent(int status, HttpResponse http) {}

    /**
     * Converts a transport-neutral {@link WebResponse} into a Kindling {@link HttpResponse} with
     * request ID, {@code nosniff}, and optional {@code no-store} and HSTS headers.
     *
     * @param id  request correlation ID
     * @param web response emitted by {@link WebUi}
     * @return paired status code and HTTP response
     */
    private Sent webResponse(String id, WebResponse web) {
        var headers = new HashMap<>(web.headers());
        headers.put(REQUEST_ID, id);
        headers.putIfAbsent("X-Content-Type-Options", "nosniff");
        if (access != null) headers.put("Cache-Control", "no-store");
        if (hsts) headers.put("Strict-Transport-Security", "max-age=31536000");
        var builder = new HttpResponse.Builder().headers(headers).status(status(web.status()));
        if (web.body() != null) {
            builder.contentType(mimeType(web.content())).content(web.body());
        }
        return new Sent(web.status(), builder.build());
    }

    /**
     * Checks {@code Sec-Fetch-Site}, {@code Origin}, and {@code Host} via {@link SharedAccess#allowsWrite}.
     *
     * @param request incoming HTTP request
     * @return {@code true} if the write request is permitted
     */
    private static boolean allowsSharedWrite(HttpRequest request) {
        return SharedAccess.allowsWrite(request.getHeader("Sec-Fetch-Site"), request.getHeader("Origin"),
                request.getHeader("Host"));
    }

    /**
     * Returns whether the request includes browser origin metadata ({@code Origin} or
     * {@code Sec-Fetch-Site: same-origin}).
     *
     * @param request incoming HTTP request
     * @return {@code true} if browser origin metadata is present
     */
    private static boolean hasBrowserOrigin(HttpRequest request) {
        return request.getHeader("Origin") != null || "same-origin".equals(request.getHeader("Sec-Fetch-Site"));
    }

    /**
     * Maps a web UI request target to a static category so raw paths, parameters, and queries never enter logs.
     *
     * @param target raw request target
     * @return sanitized static route label
     */
    static String webRoute(String target) {
        if (target == null) return "/web/*";
        int query = target.indexOf('?');
        String path = query >= 0 ? target.substring(0, query) : target;
        if (path.equals("/")) return "/";
        if (path.equals(Program.WEB_PREFIX) || path.equals(Program.WEB_PREFIX + "/")) return Program.WEB_PREFIX;
        if (path.equals(Program.WEB_PREFIX + "/_assets/htmx.min.js")) return "/web/_assets/htmx.min.js";
        if (path.equals(Program.WEB_PREFIX + "/_assets/console.js")) return "/web/_assets/console.js";
        if (path.equals(Program.WEB_PREFIX + "/_assets/styles.css")) return "/web/_assets/styles.css";
        if (path.equals(Program.WEB_PREFIX + "/_audit")) return "/web/_audit";
        if (path.equals(Program.WEB_PREFIX + "/_empty")) return "/web/_empty";
        if (!path.startsWith(Program.WEB_PREFIX + "/")) return "/web/*";
        return switch (path.substring(Program.WEB_PREFIX.length() + 1).split("/", -1).length) {
            case 1 -> "/web/{section}";
            case 2 -> "/web/{section}/{action}";
            default -> "/web/*";
        };
    }

    /**
     * Returns the JSON response body for {@code outcome}, attaching {@code requestId} only on
     * runtime failures so user-defined response bodies stay untouched.
     *
     * @param id      request correlation ID
     * @param outcome evaluated program outcome
     * @return response body map
     */
    private static Map<String, Object> body(String id, Program.Outcome outcome) {
        if (outcome.failure() == null) return outcome.response().body();
        var body = new LinkedHashMap<>(outcome.response().body());
        body.put("requestId", id);
        return body;
    }

    /**
     * Maps a {@link WebResponse.Content} enum value to Kindling's {@link MimeType}.
     *
     * @param content web response content category
     * @return matching Kindling MIME type
     */
    private static MimeType mimeType(WebResponse.Content content) {
        return switch (content) {
            case HTML -> MimeType.TEXT_HTML;
            case CSS -> MimeType.TEXT_CSS;
            case JAVASCRIPT -> MimeType.TEXT_JAVASCRIPT;
        };
    }

    /**
     * Maps a numeric HTTP status code to Kindling's {@link HttpStatus}.
     *
     * @param status numeric HTTP status code
     * @return matching Kindling status enum
     * @throws IllegalStateException if {@code status} is not in the supported set
     */
    private static HttpStatus status(int status) {
        return switch (status) {
            case 200 -> HttpStatus.OK;
            case 201 -> HttpStatus.CREATED;
            case 204 -> HttpStatus.NO_CONTENT;
            case 302 -> HttpStatus.FOUND;
            case 400 -> HttpStatus.BAD_REQUEST;
            case 401 -> HttpStatus.UNAUTHORIZED;
            case 403 -> HttpStatus.FORBIDDEN;
            case 404 -> HttpStatus.NOT_FOUND;
            case 405 -> HttpStatus.METHOD_NOT_ALLOWED;
            case 409 -> HttpStatus.CONFLICT;
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            case 415 -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> throw new IllegalStateException("Unsupported response status: " + status);
        };
    }

    /**
     * Builds standard {@code no-store} security headers for this server's current HSTS mode.
     *
     * @param id request correlation ID
     * @return mutable response header map
     */
    private HashMap<String, String> responseHeaders(String id) {
        return responseHeaders(id, true, hsts);
    }

    /**
     * Builds standard security and request-tracking response headers without HSTS.
     *
     * @param id      request ID
     * @param noStore {@code true} to include {@code Cache-Control: no-store}
     * @return mutable header map
     */
    static HashMap<String, String> responseHeaders(String id, boolean noStore) {
        return responseHeaders(id, noStore, false);
    }

    /**
     * Builds standard security and request-tracking response headers.
     *
     * @param id      request ID
     * @param noStore {@code true} to include {@code Cache-Control: no-store}
     * @param hsts    {@code true} to include {@code Strict-Transport-Security}
     * @return mutable header map
     */
    static HashMap<String, String> responseHeaders(String id, boolean noStore, boolean hsts) {
        var headers = new HashMap<String, String>();
        headers.put(REQUEST_ID, id);
        headers.put("X-Content-Type-Options", "nosniff");
        if (noStore) headers.put("Cache-Control", "no-store");
        if (hsts) headers.put("Strict-Transport-Security", "max-age=31536000");
        return headers;
    }

    /**
     * Builds a structured JSON error response using this server's current HSTS mode.
     *
     * @param id             request correlation ID
     * @param status         HTTP error status
     * @param code           machine-readable error code
     * @param basicChallenge {@code true} to emit {@code WWW-Authenticate} on 401 responses
     * @return JSON error response
     */
    private HttpResponse failure(String id, HttpStatus status, String code, boolean basicChallenge) {
        return failure(id, status, code, true, basicChallenge, hsts);
    }

    /**
     * Builds a structured JSON error response with standard security headers.
     *
     * @param id             request ID
     * @param status         HTTP error status
     * @param code           machine-readable error code
     * @param noStore        {@code true} to include {@code Cache-Control: no-store}
     * @param basicChallenge {@code true} to emit {@code WWW-Authenticate} on 401 responses
     * @param hsts           {@code true} to include {@code Strict-Transport-Security}
     * @return JSON error response
     */
    static HttpResponse failure(String id, HttpStatus status, String code, boolean noStore,
                                boolean basicChallenge, boolean hsts) {
        var headers = responseHeaders(id, noStore, hsts);
        if (status == HttpStatus.UNAUTHORIZED && basicChallenge) {
            headers.put("WWW-Authenticate", SharedAccess.CHALLENGE);
        }
        return new HttpResponse.Builder().headers(headers).status(status).contentType(MimeType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"requestId\":\"" + id + "\"}").build();
    }
}
