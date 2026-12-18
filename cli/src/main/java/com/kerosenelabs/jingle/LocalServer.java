package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonProcessingException;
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
import java.io.PrintStream;
import java.net.BindException;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.util.Map;

/** One Kindling dispatcher for the whole program, restricted to IPv4 loopback. */
final class LocalServer extends RequestHandler {
    private final Program program;
    private final ObjectMapper json;

    LocalServer(Program program, ObjectMapper json) {
        this.program = program;
        this.json = json;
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
            server.serve(listener);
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

    @Override
    public HttpResponse handle(HttpRequest request) {
        var result = request.getHttpMethod() == HttpMethod.GET
                ? program.get(request.getResource())
                : new Program.Response(404, Map.of("code", "not_found"));
        HttpStatus status = switch (result.status()) {
            case 200 -> HttpStatus.OK;
            case 400 -> HttpStatus.BAD_REQUEST;
            case 404 -> HttpStatus.NOT_FOUND;
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> throw new IllegalStateException("Unsupported response status");
        };
        try {
            return response(status, json.writeValueAsString(result.body()));
        } catch (JsonProcessingException e) {
            return handleError(e);
        }
    }

    @Override
    public HttpResponse handleError(Throwable error) {
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "{\"code\":\"internal_error\"}");
    }

    private static HttpResponse response(HttpStatus status, String content) {
        return new HttpResponse.Builder().status(status).contentType(MimeType.APPLICATION_JSON)
                .content(content).build();
    }
}
