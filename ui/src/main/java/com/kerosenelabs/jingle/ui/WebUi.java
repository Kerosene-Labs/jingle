package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Transport-neutral interpreted web UI for any loaded Jingle {@link Program}.
 * Inspects declared resources, types, and routes via {@link Inspection#of(Program)}
 * and executes requests via {@link Program#evaluate(Program.Input)}.
 */
public final class WebUi {
    public static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";

    private static final Map<String, String> HTML_HEADERS = Map.of(
            "Content-Security-Policy", CSP,
            "X-Content-Type-Options", "nosniff",
            "Cache-Control", "no-store"
    );
    private static final Map<String, String> ASSET_HEADERS = Map.of(
            "X-Content-Type-Options", "nosniff",
            "Cache-Control", "public, max-age=3600"
    );

    private static final String ASSETS_DIR = "/com/kerosenelabs/jingle/ui/assets/";
    private static final String HTMX_JS = loadAsset("htmx.min.js");
    private static final String STYLES_CSS = loadAsset("styles.css");

    private final Program program;
    private final Inspection inspection;

    public WebUi(Program program) {
        this.program = Objects.requireNonNull(program, "program");
        this.inspection = Inspection.of(program);
    }

    /** Returns true for {@code /}, {@code /web}, and {@code /web/...} (ignoring query strings). */
    public boolean handles(String target) {
        if (target == null || !target.startsWith("/")) return false;
        String path = stripQuery(target);
        return path.equals("/")
                || path.equals(Program.WEB_PREFIX)
                || path.startsWith(Program.WEB_PREFIX + "/");
    }

    public WebResponse handle(String method, String target, String body, String contentType, boolean hxRequest) {
        String verb = method == null ? "" : method.toUpperCase(Locale.ROOT);
        if (target == null || !target.startsWith("/")) {
            return html(404, HtmlRenderer.errorPage(404, "Not Found", "The requested page does not exist."));
        }
        String path = stripQuery(target);

        if (path.equals("/")) {
            if (!verb.equals("GET")) return methodNotAllowed("GET");
            // Temporary, because browsers remember a permanent redirect for whatever runs on this port next.
            return new WebResponse(302, null, Map.of("Location", Program.WEB_PREFIX, "Cache-Control", "no-store"), null);
        }
        if (path.equals(Program.WEB_PREFIX) || path.equals(Program.WEB_PREFIX + "/")) {
            if (!verb.equals("GET")) return methodNotAllowed("GET");
            return html(200, HtmlRenderer.overview(inspection));
        }
        if (!path.startsWith(Program.WEB_PREFIX + "/")) {
            return html(404, HtmlRenderer.errorPage(404, "Not Found", "The requested page does not exist."));
        }

        String rest = path.substring(Program.WEB_PREFIX.length() + 1);
        if (rest.equals("_assets/htmx.min.js")) {
            if (!verb.equals("GET")) return methodNotAllowed("GET");
            return new WebResponse(200, WebResponse.Content.JAVASCRIPT, ASSET_HEADERS, HTMX_JS);
        }
        if (rest.equals("_assets/styles.css")) {
            if (!verb.equals("GET")) return methodNotAllowed("GET");
            return new WebResponse(200, WebResponse.Content.CSS, ASSET_HEADERS, STYLES_CSS);
        }

        String[] parts = rest.split("/", -1);
        if (parts.length == 2 && parts[0].equals("resources")) {
            return handleResource(verb, parts[1]);
        }
        if (parts.length == 2 && parts[0].equals("types")) {
            return handleType(verb, parts[1]);
        }
        if (parts.length == 2 && parts[0].equals("routes")) {
            return handleRoute(verb, parts[1]);
        }
        if (parts.length == 3 && parts[0].equals("routes") && parts[2].equals("run")) {
            return handleRouteRun(verb, parts[1], body, contentType, hxRequest);
        }
        return html(404, HtmlRenderer.errorPage(404, "Not Found", "The requested page does not exist."));
    }

    private WebResponse handleResource(String verb, String rawName) {
        String name;
        try {
            name = FormDecoder.decodePathSegment(rawName);
        } catch (FormDecoder.FormException e) {
            return html(400, HtmlRenderer.errorPage(400, "Bad Request", e.getMessage()));
        }
        Inspection.Resource resource = inspection.resource(name);
        if (resource == null) {
            return html(404, HtmlRenderer.errorPage(404, "Resource Not Found", "Unknown resource: " + name));
        }
        if (!verb.equals("GET")) return methodNotAllowed("GET");
        return html(200, HtmlRenderer.resourceDetail(inspection, resource));
    }

    private WebResponse handleType(String verb, String rawName) {
        String name;
        try {
            name = FormDecoder.decodePathSegment(rawName);
        } catch (FormDecoder.FormException e) {
            return html(400, HtmlRenderer.errorPage(400, "Bad Request", e.getMessage()));
        }
        Inspection.Shape shape = inspection.types().stream()
                .filter(t -> t.name().equals(name))
                .findFirst()
                .orElse(null);
        if (shape == null) {
            return html(404, HtmlRenderer.errorPage(404, "Type Not Found", "Unknown type: " + name));
        }
        if (!verb.equals("GET")) return methodNotAllowed("GET");
        return html(200, HtmlRenderer.typeDetail(inspection, shape));
    }

    private WebResponse handleRoute(String verb, String rawIndex) {
        int index = parseRouteIndex(rawIndex);
        if (index < 0) {
            return html(404, HtmlRenderer.errorPage(404, "Route Not Found", "Unknown route."));
        }
        if (!verb.equals("GET")) return methodNotAllowed("GET");
        return html(200, HtmlRenderer.routePage(inspection, index, inspection.routes().get(index), null));
    }

    private WebResponse handleRouteRun(String verb, String rawIndex, String body, String contentType, boolean hxRequest) {
        int index = parseRouteIndex(rawIndex);
        if (index < 0) {
            return html(404, HtmlRenderer.errorPage(404, "Route Not Found", "Unknown route."));
        }
        if (!verb.equals("POST")) return methodNotAllowed("POST");
        Inspection.Operation op = inspection.routes().get(index);

        Map<String, List<String>> form;
        try {
            form = FormDecoder.decode(body, contentType);
        } catch (FormDecoder.FormException e) {
            String fragment = HtmlRenderer.errorFragment(e.status(), e.getMessage(), op.path());
            return resultResponse(e.status(), index, op, fragment, hxRequest);
        }

        RequestBuilder.BuiltRequest built = RequestBuilder.build(op, form);
        if (built.error() != null) {
            String fragment = HtmlRenderer.errorFragment(400, built.error(), built.displayTarget());
            return resultResponse(400, index, op, fragment, hxRequest);
        }

        Program.Outcome outcome = program.evaluate(built.input());
        int apiStatus = outcome.response().status();
        // HTTP 204/205/304 forbid a response body; return 200 for the HTML report displaying the API status.
        int httpStatus = (apiStatus == 204 || apiStatus == 205 || apiStatus == 304) ? 200 : apiStatus;
        String fragment = HtmlRenderer.runResultFragment(op.method(), built.displayTarget(), outcome);
        return resultResponse(httpStatus, index, op, fragment, hxRequest);
    }

    private WebResponse resultResponse(int status, int index, Inspection.Operation op,
                                       String fragment, boolean hxRequest) {
        String html = hxRequest ? fragment : HtmlRenderer.routePage(inspection, index, op, fragment);
        return html(status, html);
    }

    private int parseRouteIndex(String raw) {
        if (raw == null || raw.isEmpty() || !raw.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return -1;
        }
        try {
            int idx = Integer.parseInt(raw);
            return idx >= 0 && idx < inspection.routes().size() ? idx : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String stripQuery(String target) {
        int q = target.indexOf('?');
        return q < 0 ? target : target.substring(0, q);
    }

    private static WebResponse html(int status, String body) {
        return new WebResponse(status, WebResponse.Content.HTML, HTML_HEADERS, body);
    }

    private static WebResponse methodNotAllowed(String allow) {
        var headers = new LinkedHashMap<>(HTML_HEADERS);
        headers.put("Allow", allow);
        return new WebResponse(405, WebResponse.Content.HTML, headers,
                HtmlRenderer.errorPage(405, "Method Not Allowed", "Allowed method: " + allow + "."));
    }

    private static String loadAsset(String name) {
        String resource = ASSETS_DIR + name;
        try (InputStream in = WebUi.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled UI asset: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read bundled UI asset: " + resource, e);
        }
    }
}
