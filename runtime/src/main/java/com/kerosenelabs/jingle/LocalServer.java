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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/** One Kindling dispatcher for the whole program. */
final class LocalServer extends RequestHandler {
    static final String REQUEST_ID = "X-Request-Id";
    private final Function<Program.Input, Program.Outcome> service;
    private final Console console;
    private final Supplier<WebUi> webUi;
    private final Supplier<Map<String, Object>> openApi;
    private final ObjectMapper json;
    private final ServerLog log;
    private final SharedAccess access;
    private final AuthHandler authHandler;
    private final AccessPolicy accessPolicy;
    private final AtomicLong requests = new AtomicLong();

    LocalServer(Function<Program.Input, Program.Outcome> service, ObjectMapper json, ServerLog log) {
        this(service, new Console(false), () -> null, () -> null, json, log, null, null, null);
    }

    LocalServer(Function<Program.Input, Program.Outcome> service, WebUi webUi, ObjectMapper json, ServerLog log) {
        this(service, new Console(false), () -> webUi, () -> null, json, log, null, null, null);
    }

    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, WebUi webUi, ObjectMapper json,
                ServerLog log, SharedAccess access) {
        this(service, console, () -> webUi, () -> null, json, log, access, null, null);
    }

    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access) {
        this(service, console, webUi, openApi, json, log, access, null, null);
    }

    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access,
                AuthStore auth) {
        this(service, console, webUi, openApi, json, log, access, auth, null);
    }

    LocalServer(Function<Program.Input, Program.Outcome> service, Console console, Supplier<WebUi> webUi,
                Supplier<Map<String, Object>> openApi, ObjectMapper json, ServerLog log, SharedAccess access,
                AuthStore auth, Supplier<Program> programSupplier) {
        this.service = service;
        this.console = console;
        this.webUi = webUi;
        this.openApi = openApi;
        this.json = json;
        this.log = log;
        this.access = access;
        this.authHandler = auth == null ? null : new AuthHandler(auth, json, log, access != null);
        this.accessPolicy = (auth == null || programSupplier == null) ? null
                : new AccessPolicy(auth, programSupplier, log, access != null);
    }

    void serve(InetAddress address, int port, LocalTls tls, PrintStream out) throws IOException {
        serve(address, port, tls, out, "dev");
    }

    void serve(InetAddress address, int port, LocalTls tls, PrintStream out, String version) throws IOException {
        if (!address.isLoopbackAddress() && (tls.certificate() != null || access == null)) {
            throw new IOException("A non-loopback listener requires a configured TLS identity and shared access.");
        }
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

    @Override
    public boolean accepts(HttpRequest request) {
        return true;
    }

    private void serveLogged(KindlingServer server, SSLServerSocket listener, String bound) throws IOException {
        long started = System.nanoTime();
        server.setErrorHandler(new TransportErrors());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> log.stopped(requests.get(), System.nanoTime() - started)));
        log.started(bound);
        server.serve(listener);
    }

    /** Failures outside {@link #handle}. Their messages can quote the client, so only the log's safe fields are kept. */
    private final class TransportErrors implements ErrorHandler {
        @Override
        public HttpResponse onMalformedRequest(Exception error) {
            String id = workerId(Thread.currentThread());
            HttpStatus status = error instanceof HttpRequest.Rejected rejected ? rejected.status() : HttpStatus.BAD_REQUEST;
            log.malformedRequest(id, status.getNumber(), error);
            return failure(id, status, status == HttpStatus.BAD_REQUEST ? "malformed_request"
                    : status.name().toLowerCase(Locale.ROOT));
        }

        @Override
        public HttpResponse onHandlerFailure(HttpRequest request, Throwable error) {
            String id = workerId(Thread.currentThread());
            log.workerFailed(id, error);
            return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error");
        }

        @Override
        public void onConnectionFailure(ConnectionPhase phase, IOException error) {
            log.connectionFailed(workerId(Thread.currentThread()), phase.name().toLowerCase(Locale.ROOT), error);
        }
    }

    /** Kindling names each worker req:UUID. Sharing that ID ties a failed response write to its request. */
    private static String workerId(Thread worker) {
        String name = worker.getName();
        return name.startsWith("req:") ? name.substring(4) : name;
    }

    @Override
    public HttpResponse handle(HttpRequest request) {
        long started = System.nanoTime();
        requests.incrementAndGet();
        String id = workerId(Thread.currentThread());
        String method = request.getHttpMethod().name();
        if (access != null && !access.accepts(request.getHeader("Authorization"))) {
            log.webRequest(id, method, null, 401, System.nanoTime() - started);
            return failure(id, HttpStatus.UNAUTHORIZED, "authentication_required");
        }
        String target = request.getResource();
        if (authHandler != null && target.startsWith("/api/auth/")) {
            return authHandler.handleApi(id, method, target, request, started);
        }
        if (method.equals("GET") && target.equals("/openapi.json")) {
            Map<String, Object> spec = openApi.get();
            if (spec != null) {
                try {
                    var response = new HttpResponse.Builder().headers(responseHeaders(id)).status(HttpStatus.OK)
                            .contentType(MimeType.APPLICATION_JSON).content(json.writeValueAsString(spec)).build();
                    log.webRequest(id, method, "/openapi.json", 200, System.nanoTime() - started);
                    return response;
                } catch (Exception e) {
                    log.requestFailed(id, method, "/openapi.json", e, System.nanoTime() - started);
                    return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error");
                }
            }
        }
        WebUi activeUi = webUi.get();
        if (activeUi != null && authHandler != null && (target.equals(Program.WEB_PREFIX + "/login") || target.equals(Program.WEB_PREFIX + "/logout"))) {
            return authHandler.handleWeb(activeUi, id, method, target, request, started);
        }
        if (activeUi != null && activeUi.handles(target)) {
            if (accessPolicy != null) {
                HttpResponse denied = accessPolicy.enforceWeb(id, method, target, request, started);
                if (denied != null) return denied;
            }
            return handleWeb(activeUi, id, method, target, request, started);
        }
        if (accessPolicy != null) {
            HttpResponse denied = accessPolicy.enforceApi(id, method, target, request, started);
            if (denied != null) return denied;
        }
        if (access != null && !method.equals("GET")) {
            if (!allowsSharedWrite(request)) {
                log.webRequest(id, method, null, 403, System.nanoTime() - started);
                return failure(id, HttpStatus.FORBIDDEN, "cross_origin_request");
            }
            // An ordinary cross-origin HTML form cannot send an application/json request.
            if (!JsonBody.supports(request.getHeader("Content-Type"))) {
                log.webRequest(id, method, null, 415, System.nanoTime() - started);
                return failure(id, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type");
            }
        }
        Program.Outcome outcome = null;
        try {
            outcome = service.apply(new Program.Input(Program.Method.valueOf(method), target,
                    request.getContent(), request.getHeader("Content-Type")));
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
            return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error");
        }
    }

    private HttpResponse handleWeb(WebUi activeUi, String id, String method, String target, HttpRequest request, long started) {
        String route = webRoute(target);
        boolean hxRequest = "true".equalsIgnoreCase(request.getHeader("HX-Request"));
        try {
            // HTML forms can post across sites without a CORS preflight, which the JSON-only API routes require.
            boolean refused = !method.equals("GET") && (access == null
                    ? crossSite(request.getHeader("Sec-Fetch-Site"))
                    : !allowsSharedWrite(request) || !hasBrowserOrigin(request));
            var response = webResponse(id, refused ? activeUi.failure(403, hxRequest)
                    : activeUi.handle(method, target, request.getContent(), request.getHeader("Content-Type"), hxRequest));
            log.webRequest(id, method, route, response.status(), System.nanoTime() - started);
            return response.http();
        } catch (Exception e) {
            log.requestFailed(id, method, route, e, System.nanoTime() - started);
            return webResponse(id, activeUi.failure(500, hxRequest)).http();
        }
    }

    private record Sent(int status, HttpResponse http) {}

    private Sent webResponse(String id, WebResponse web) {
        var headers = new HashMap<>(web.headers());
        headers.putAll(responseHeaders(id));
        var builder = new HttpResponse.Builder().headers(headers).status(status(web.status()));
        if (web.body() != null) {
            builder.contentType(mimeType(web.content())).content(web.body());
        }
        return new Sent(web.status(), builder.build());
    }

    private static boolean allowsSharedWrite(HttpRequest request) {
        return SharedAccess.allowsWrite(request.getHeader("Sec-Fetch-Site"), request.getHeader("Origin"),
                request.getHeader("Host"));
    }

    private static boolean hasBrowserOrigin(HttpRequest request) {
        return request.getHeader("Origin") != null || "same-origin".equals(request.getHeader("Sec-Fetch-Site"));
    }

    /** Reject cross-site forms when the browser supplies Fetch Metadata. */
    private static boolean crossSite(String fetchSite) {
        return fetchSite != null && !fetchSite.equals("same-origin") && !fetchSite.equals("none");
    }

    /** Maps a web UI request target to a static category so raw paths, parameters and queries never enter logs. */
    private static String webRoute(String target) {
        if (target == null) return "/web/*";
        int query = target.indexOf('?');
        String path = query >= 0 ? target.substring(0, query) : target;
        if (path.equals("/")) return "/";
        if (path.equals(Program.WEB_PREFIX) || path.equals(Program.WEB_PREFIX + "/")) return Program.WEB_PREFIX;
        if (path.equals(Program.WEB_PREFIX + "/_assets/htmx.min.js")) return "/web/_assets/htmx.min.js";
        if (path.equals(Program.WEB_PREFIX + "/_assets/styles.css")) return "/web/_assets/styles.css";
        return switch (path.substring(Program.WEB_PREFIX.length() + 1).split("/", -1).length) {
            case 1 -> "/web/{section}";
            case 2 -> "/web/{section}/{action}";
            default -> "/web/*";
        };
    }

    /** Runtime failures carry the ID in the body. A body returned by Jingle source stays exactly as written. */
    private static Map<String, Object> body(String id, Program.Outcome outcome) {
        if (outcome.failure() == null) return outcome.response().body();
        var body = new LinkedHashMap<>(outcome.response().body());
        body.put("requestId", id);
        return body;
    }

    private static MimeType mimeType(WebResponse.Content content) {
        return switch (content) {
            case HTML -> MimeType.TEXT_HTML;
            case CSS -> MimeType.TEXT_CSS;
            case JAVASCRIPT -> MimeType.TEXT_JAVASCRIPT;
        };
    }

    private static HttpStatus status(int status) {
        return switch (status) {
            case 200 -> HttpStatus.OK;
            case 201 -> HttpStatus.CREATED;
            case 204 -> HttpStatus.NO_CONTENT;
            case 302 -> HttpStatus.FOUND;
            case 403 -> HttpStatus.FORBIDDEN;
            case 405 -> HttpStatus.METHOD_NOT_ALLOWED;
            case 409 -> HttpStatus.CONFLICT;
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            case 415 -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case 400 -> HttpStatus.BAD_REQUEST;
            case 404 -> HttpStatus.NOT_FOUND;
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> throw new IllegalStateException("Unsupported response status");
        };
    }

    private HashMap<String, String> responseHeaders(String id) {
        return responseHeaders(id, access != null);
    }

    static HashMap<String, String> responseHeaders(String id, boolean noStore) {
        var headers = new HashMap<>(Map.of(REQUEST_ID, id));
        if (noStore) headers.put("Cache-Control", "no-store");
        return headers;
    }

    private HttpResponse failure(String id, HttpStatus status, String code) {
        return failure(id, status, code, access != null);
    }

    static HttpResponse failure(String id, HttpStatus status, String code, boolean noStore) {
        var headers = responseHeaders(id, noStore);
        if (status == HttpStatus.UNAUTHORIZED) headers.put("WWW-Authenticate", SharedAccess.CHALLENGE);
        return new HttpResponse.Builder().headers(headers).status(status).contentType(MimeType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"requestId\":\"" + id + "\"}").build();
    }
}
