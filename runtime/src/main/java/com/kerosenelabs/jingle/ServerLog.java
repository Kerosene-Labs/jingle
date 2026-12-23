package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.EOFException;
import java.io.IOException;
import java.io.PrintStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Server events, one per line. Entries hold only values from the checked program, the runtime and the server.
 * Request targets, input values, headers, bodies and exception messages never reach this class's output.
 */
final class ServerLog {
    /** Output encoding for server log lines. */
    enum Format { TEXT, JSON }
    /** Severity level emitted on each log line. */
    private enum Level { INFO, WARN, ERROR }

    private final PrintStream out;
    private final Format format;
    private final ObjectMapper json;
    private final Console console;

    /**
     * Creates a server logger without ANSI styling.
     *
     * @param out    destination stream
     * @param format line format ({@link Format#TEXT} or {@link Format#JSON})
     * @param json   JSON serializer used for {@link Format#JSON}
     */
    ServerLog(PrintStream out, Format format, ObjectMapper json) {
        this(out, format, json, new Console(false));
    }

    /**
     * Creates a server logger with optional ANSI terminal styling.
     *
     * @param out     destination stream
     * @param format  line format ({@link Format#TEXT} or {@link Format#JSON})
     * @param json    JSON serializer used for {@link Format#JSON}
     * @param console terminal color helper
     */
    ServerLog(PrintStream out, Format format, ObjectMapper json, Console console) {
        this.out = out;
        this.format = format;
        this.json = json;
        this.console = console;
    }

    /**
     * Logs listener startup with the bound address.
     *
     * @param address bound host and port
     */
    void started(String address) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("address", address);
        write(Level.INFO, "server_started", fields);
    }

    /**
     * Logs server shutdown with request count and uptime.
     *
     * @param requests total handled requests
     * @param nanos    server uptime in nanoseconds
     */
    void stopped(long requests, long nanos) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("requests", requests);
        fields.put("uptime_ms", nanos / 1_000_000);
        write(Level.INFO, "server_stopped", fields);
    }

    /**
     * Logs a successful live-reload of project sources.
     *
     * @param files number of scanned source files
     * @param nanos reload duration in nanoseconds
     */
    void reloaded(int files, long nanos) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("files", files);
        fields.put("duration_ms", Math.round(nanos / 1_000.0) / 1_000.0);
        write(Level.INFO, "reloaded", fields);
    }

    /**
     * Logs a failed live-reload attempt without taking down the active program.
     *
     * @param code     diagnostic or exception code
     * @param location source location or component identifier
     */
    void reloadFailed(String code, String location) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("code", code);
        fields.put("at", location);
        write(Level.ERROR, "reload_failed", fields);
    }

    /**
     * Logs a completed API request. Duration covers evaluation and encoding, excluding the TLS
     * handshake, request read, and response write.
     *
     * @param id      request correlation ID
     * @param method  HTTP method name
     * @param outcome evaluated program outcome
     * @param nanos   elapsed evaluation duration in nanoseconds
     */
    void request(String id, String method, Program.Outcome outcome, long nanos) {
        int status = outcome.response().status();
        var fields = requestFields(id, method, outcome.endpoint(), status, nanos);
        var failure = outcome.failure();
        if (failure != null) {
            fields.put("code", failure.code());
            if (failure.field() != null) fields.put("field", failure.field());
        }
        write(status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO, "request", fields);
    }

    /**
     * Logs a built-in web UI request using a safe static route category.
     *
     * @param id     request correlation ID
     * @param method HTTP method name
     * @param route  sanitized static route category (may be {@code null})
     * @param status numeric HTTP response status code
     * @param nanos  elapsed request duration in nanoseconds
     */
    void webRequest(String id, String method, String route, int status, long nanos) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", id);
        fields.put("method", method);
        if (route != null) fields.put("route", route);
        fields.put("status", status);
        fields.put("duration_ms", Math.round(nanos / 1_000.0) / 1_000.0);
        write(status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO, "request", fields);
    }

    /**
     * Logs an unexpected internal error raised while handling a request.
     *
     * @param id       request ID
     * @param method   HTTP method
     * @param endpoint matched static route or {@code null}
     * @param error    thrown exception (type and top frame only are logged)
     * @param nanos    elapsed request duration in nanoseconds
     */
    void requestFailed(String id, String method, String endpoint, Throwable error, long nanos) {
        var fields = requestFields(id, method, endpoint, 500, nanos);
        fields.put("code", "internal_error");
        describe(error, fields);
        write(Level.ERROR, "request", fields);
    }

    /**
     * Logs a malformed request rejected before routing (so no method or route is recorded).
     *
     * @param id     request correlation ID
     * @param status numeric HTTP error status code
     * @param error  rejection or parse exception (type and top frame only)
     */
    void malformedRequest(String id, int status, Throwable error) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", id);
        fields.put("status", status);
        describe(error, fields);
        write(Level.WARN, "malformed_request", fields);
    }

    /**
     * Logs a JVM error that ended request processing outside normal handler dispatch.
     *
     * @param id    request correlation ID
     * @param error uncaught throwable (type and top frame only)
     */
    void workerFailed(String id, Throwable error) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", id);
        fields.put("status", 500);
        fields.put("code", "internal_error");
        describe(error, fields);
        write(Level.ERROR, "worker_failed", fields);
    }

    /**
     * Logs a connection-level I/O failure where no response was delivered (EOF is logged at INFO).
     *
     * @param id    request correlation ID
     * @param phase lowercase connection phase name
     * @param error I/O failure (type and top frame only)
     */
    void connectionFailed(String id, String phase, IOException error) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", id);
        fields.put("phase", phase);
        describe(error, fields);
        write(error instanceof EOFException ? Level.INFO : Level.WARN, "connection_failed", fields);
    }

    /**
     * Builds the common structured field map shared by API request log events.
     *
     * @param id       request correlation ID
     * @param method   HTTP method name
     * @param endpoint matched static {@code "METHOD /path"} route, or {@code null}
     * @param status   numeric HTTP status code
     * @param nanos    elapsed duration in nanoseconds
     * @return mutable field map
     */
    private static Map<String, Object> requestFields(String id, String method, String endpoint, int status, long nanos) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", id);
        fields.put("method", method);
        if (endpoint != null) fields.put("route", endpoint.substring(endpoint.indexOf(' ') + 1));
        fields.put("status", status);
        fields.put("duration_ms", Math.round(nanos / 1_000.0) / 1_000.0);
        return fields;
    }

    /**
     * Appends exception class name and top stack frame to {@code fields}. Messages are intentionally
     * omitted because they can quote client request values.
     *
     * @param error  throwable to summarize
     * @param fields target log field map
     */
    private static void describe(Throwable error, Map<String, Object> fields) {
        fields.put("error", error.getClass().getName());
        var trace = error.getStackTrace();
        if (trace.length > 0) {
            var frame = trace[0];
            fields.put("at", frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
        }
    }

    /**
     * Replaces whitespace and ASCII/C1 control characters with {@code '_'} as defense in depth
     * against log injection in text-mode output.
     *
     * @param raw field value
     * @return sanitized single-token string
     */
    private static String sanitizeTextValue(Object raw) {
        String text = String.valueOf(raw);
        var out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch <= ' ' || ch == 127 || (ch >= 0x80 && ch <= 0x9F)) {
                out.append('_');
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * Formats and flushes a single log line in either {@link Format#TEXT} (plain or ANSI-colored)
     * or {@link Format#JSON}.
     *
     * @param level  severity level
     * @param event  static event name
     * @param fields structured event fields
     */
    private void write(Level level, String event, Map<String, Object> fields) {
        String time = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
        String line = switch (format) {
            // Templates, codes, names and class names cannot contain spaces or control chars; sanitize as defense in depth.
            case TEXT -> console.isColor()
                    ? formatColoredText(time, level, event, fields)
                    : "%s %-5s %s %s".formatted(time, level, event, fields.entrySet().stream()
                    .map(field -> field.getKey() + "=" + sanitizeTextValue(field.getValue())).collect(Collectors.joining(" ")));
            case JSON -> {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("time", time);
                entry.put("level", level.name());
                entry.put("event", event);
                entry.putAll(fields);
                try {
                    yield json.writeValueAsString(entry);
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException("Log fields must be scalar", e);
                }
            }
        };
        out.println(line);
        out.flush();
    }

    /**
     * Formats a text log line with ANSI styling for interactive terminals.
     *
     * @param time   ISO-8601 millisecond timestamp
     * @param level  severity level
     * @param event  static event name
     * @param fields structured event fields
     * @return ANSI-styled log line
     */
    private String formatColoredText(String time, Level level, String event, Map<String, Object> fields) {
        String paddedLevel = String.format("%-5s", level);
        String coloredLevel = switch (level) {
            case INFO -> console.blue(paddedLevel);
            case WARN -> console.bold(console.yellow(paddedLevel));
            case ERROR -> console.bold(console.red(paddedLevel));
        };
        String coloredEvent = switch (event) {
            case "server_started", "reloaded" -> console.bold(console.green(event));
            case "server_stopped" -> console.bold(console.purple(event));
            case "worker_failed", "reload_failed" -> console.bold(console.red(event));
            case "malformed_request" -> console.bold(console.yellow(event));
            default -> console.bold(event);
        };
        String formattedFields = fields.entrySet().stream()
                .map(field -> console.dim(field.getKey() + "=") + colorField(field.getKey(), sanitizeTextValue(field.getValue())))
                .collect(Collectors.joining(" "));
        return "%s %s %s %s".formatted(console.dim(time), coloredLevel, coloredEvent, formattedFields);
    }

    /**
     * Applies semantic ANSI coloring to a single log field value based on its key.
     *
     * @param key   field key name
     * @param value sanitized field value
     * @return colored or unchanged value
     */
    private String colorField(String key, String value) {
        return switch (key) {
            case "status" -> colorStatus(value);
            case "method" -> console.bold(console.gold(value));
            case "route", "address" -> console.cyan(value);
            case "code", "error" -> console.red(value);
            case "id" -> console.dim(value);
            case "duration_ms", "uptime_ms" -> console.purple(value);
            default -> value;
        };
    }

    /**
     * Colors a numeric HTTP status code by status class (2xx green, 3xx cyan, 4xx yellow, 5xx red).
     *
     * @param value sanitized status string
     * @return colored or unchanged status string
     */
    private String colorStatus(String value) {
        try {
            int code = Integer.parseInt(value);
            if (code >= 500) return console.bold(console.red(value));
            if (code >= 400) return console.bold(console.yellow(value));
            if (code >= 300) return console.cyan(value);
            if (code >= 200) return console.green(value);
        } catch (NumberFormatException ignored) {
            // Leave non-numeric values uncolored.
        }
        return value;
    }
}
