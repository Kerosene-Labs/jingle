package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** One Kindling dispatcher for the whole program, restricted to IPv4 loopback. */
final class LocalServer extends RequestHandler {
    static final String REQUEST_ID = "X-Request-Id";
    private final Function<Program.Input, Program.Outcome> service;
    private final WebUi webUi;
    private final ObjectMapper json;
    private final ServerLog log;
    private final AtomicLong requests = new AtomicLong();

    LocalServer(Function<Program.Input, Program.Outcome> service, ObjectMapper json, ServerLog log) {
        this(service, null, json, log);
    }

    LocalServer(Function<Program.Input, Program.Outcome> service, WebUi webUi, ObjectMapper json, ServerLog log) {
        this.service = service;
        this.webUi = webUi;
        this.json = json;
        this.log = log;
    }

    void serve(int port, PrintStream out) throws IOException, GeneralSecurityException, InterruptedException {
        var server = KindlingServer.getInstance();
        try {
            server.installRequestHandler(this);
        } catch (KindlingException e) {
            throw new IOException("Cannot install Kindling handler", e);
        }
        var tls = LocalTls.create();
        try (var listener = (SSLServerSocket) tls.context().getServerSocketFactory()
                .createServerSocket(port, 32, InetAddress.getByName("127.0.0.1"))) {
            out.println("Certificate: " + tls.certificate());
            out.println("Listening on https://127.0.0.1:" + listener.getLocalPort());
            if (webUi != null) {
                out.println("Web UI: https://127.0.0.1:" + listener.getLocalPort() + Program.WEB_PREFIX);
            }
            out.flush();
            serveLogged(server, listener);
        } catch (BindException e) {
            String message = port == 0 ? "Cannot bind an available port on 127.0.0.1."
                    : "Cannot bind 127.0.0.1:" + port + ". Try --port 0.";
            throw new IOException(message, e);
        }
    }

    @Override
    public boolean accepts(HttpRequest request) {
        return true;
    }

    private void serveLogged(KindlingServer server, SSLServerSocket listener) throws IOException {
        long started = System.nanoTime();
        server.setErrorHandler(new TransportErrors());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> log.stopped(requests.get(), System.nanoTime() - started)));
        log.started("127.0.0.1:" + listener.getLocalPort());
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
        String target = request.getResource();
        if (webUi != null && webUi.handles(target)) {
            return handleWeb(id, method, target, request, started);
        }
        Program.Outcome outcome = null;
        try {
            outcome = service.apply(new Program.Input(Program.Method.valueOf(method), target,
                    request.getContent(), request.getHeader("Content-Type")));
            var headers = new HashMap<>(Map.of(REQUEST_ID, id));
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

    private HttpResponse handleWeb(String id, String method, String target, HttpRequest request, long started) {
        String route = webRoute(target);
        // HTML forms can post across sites without a CORS preflight, which the JSON-only API routes require.
        if (!method.equals("GET") && crossSite(request.getHeader("Sec-Fetch-Site"))) {
            log.webRequest(id, method, route, 403, System.nanoTime() - started);
            return failure(id, HttpStatus.FORBIDDEN, "cross_site_request");
        }
        try {
            boolean hxRequest = "true".equalsIgnoreCase(request.getHeader("HX-Request"));
            WebResponse web = webUi.handle(method, target, request.getContent(), request.getHeader("Content-Type"), hxRequest);
            var headers = new HashMap<String, String>(web.headers());
            headers.put(REQUEST_ID, id);
            var builder = new HttpResponse.Builder().headers(headers).status(status(web.status()));
            if (web.body() != null) {
                builder.contentType(mimeType(web.content())).content(web.body());
            }
            var response = builder.build();
            log.webRequest(id, method, route, web.status(), System.nanoTime() - started);
            return response;
        } catch (Exception e) {
            log.requestFailed(id, method, route, e, System.nanoTime() - started);
            return failure(id, HttpStatus.INTERNAL_SERVER_ERROR, "internal_error");
        }
    }

    /** Browsers always send this header to HTTPS origins. Other clients omit it and are not subject to CSRF. */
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
        if (path.startsWith(Program.WEB_PREFIX + "/_assets/")) return "/web/_assets";
        if (path.startsWith(Program.WEB_PREFIX + "/resources/")) {
            String rest = path.substring((Program.WEB_PREFIX + "/resources/").length());
            return !rest.isEmpty() && rest.indexOf('/') < 0 ? "/web/resources/{name}" : "/web/*";
        }
        if (path.startsWith(Program.WEB_PREFIX + "/types/")) {
            String rest = path.substring((Program.WEB_PREFIX + "/types/").length());
            return !rest.isEmpty() && rest.indexOf('/') < 0 ? "/web/types/{name}" : "/web/*";
        }
        if (path.startsWith(Program.WEB_PREFIX + "/routes/")) {
            String rest = path.substring((Program.WEB_PREFIX + "/routes/").length());
            if (rest.matches("[0-9]+")) return "/web/routes/{index}";
            if (rest.matches("[0-9]+/run")) return "/web/routes/{index}/run";
        }
        return "/web/*";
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
            case 405 -> HttpStatus.METHOD_NOT_ALLOWED;
            case 409 -> HttpStatus.CONFLICT;
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            case 415 -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case 400 -> HttpStatus.BAD_REQUEST;
            case 404 -> HttpStatus.NOT_FOUND;
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> throw new IllegalStateException("Unsupported response status");
        };
    }

    private static HttpResponse failure(String id, HttpStatus status, String code) {
        return response(id, status, "{\"code\":\"" + code + "\",\"requestId\":\"" + id + "\"}");
    }

    private static HttpResponse response(String id, HttpStatus status, String content) {
        return new HttpResponse.Builder().headers(new HashMap<>(Map.of(REQUEST_ID, id))).status(status)
                .contentType(MimeType.APPLICATION_JSON).content(content).build();
    }
}
