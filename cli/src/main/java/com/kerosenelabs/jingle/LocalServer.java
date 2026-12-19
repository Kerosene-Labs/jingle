package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.KindlingServer;
import com.kerosenelabs.kindling.constant.HttpMethod;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;
import com.kerosenelabs.kindling.exception.KindlingException;
import com.kerosenelabs.kindling.handler.RequestHandler;

import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.BindException;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** One Kindling dispatcher for the whole program, restricted to IPv4 loopback. */
final class LocalServer extends RequestHandler {
    static final String REQUEST_ID = "X-Request-Id";
    private final Function<String, Program.Outcome> service;
    private final ObjectMapper json;
    private final ServerLog log;
    private final AtomicLong requests = new AtomicLong();

    LocalServer(Function<String, Program.Outcome> service, ObjectMapper json, ServerLog log) {
        this.service = service;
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

    /**
     * Kindling 0.5.1 prints stack traces, which can quote request text, straight to stderr and has no hook to replace
     * them. While serving, the log keeps the real stderr and everything else written to System.err is dropped.
     * Failures that end a worker still arrive at the uncaught exception handler.
     */
    private void serveLogged(KindlingServer server, SSLServerSocket listener) throws IOException {
        long started = System.nanoTime();
        var stderr = System.err;
        var uncaught = Thread.getDefaultUncaughtExceptionHandler();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> log.stopped(requests.get(), System.nanoTime() - started)));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        Thread.setDefaultUncaughtExceptionHandler((worker, error) -> log.connectionFailed(workerId(worker), error));
        log.started("127.0.0.1:" + listener.getLocalPort());
        try {
            server.serve(listener);
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(uncaught);
            System.setErr(stderr);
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
        Program.Outcome outcome = null;
        try {
            outcome = request.getHttpMethod() == HttpMethod.GET ? service.apply(request.getResource()) : notFound();
            var response = response(id, status(outcome.response().status()), json.writeValueAsString(body(id, outcome)));
            log.request(id, method, outcome, System.nanoTime() - started);
            return response;
        } catch (Exception e) {
            String endpoint = outcome == null ? null : outcome.endpoint();
            log.requestFailed(id, method, endpoint, e, System.nanoTime() - started);
            return response(id, HttpStatus.INTERNAL_SERVER_ERROR,
                    "{\"code\":\"internal_error\",\"requestId\":\"" + id + "\"}");
        }
    }

    private static Program.Outcome notFound() {
        return new Program.Outcome(null, new Program.Failure("not_found", null),
                new Program.Response(404, Map.of("code", "not_found")));
    }

    /** Runtime failures carry the ID in the body. A body returned by Jingle source stays exactly as written. */
    private static Map<String, Object> body(String id, Program.Outcome outcome) {
        if (outcome.failure() == null) return outcome.response().body();
        var body = new LinkedHashMap<>(outcome.response().body());
        body.put("requestId", id);
        return body;
    }

    private static HttpStatus status(int status) {
        return switch (status) {
            case 200 -> HttpStatus.OK;
            case 400 -> HttpStatus.BAD_REQUEST;
            case 404 -> HttpStatus.NOT_FOUND;
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> throw new IllegalStateException("Unsupported response status");
        };
    }

    private static HttpResponse response(String id, HttpStatus status, String content) {
        return new HttpResponse.Builder().headers(new HashMap<>(Map.of(REQUEST_ID, id))).status(status)
                .contentType(MimeType.APPLICATION_JSON).content(content).build();
    }
}
