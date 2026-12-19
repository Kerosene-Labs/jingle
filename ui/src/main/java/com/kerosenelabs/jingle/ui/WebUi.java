package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The console that people use to work with a Jingle app, built from the checked {@link Program} on each start.
 * Forms run through {@link Program#evaluate(Program.Input)}, so they follow the same rules as the API.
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

    /** Changes with the assets, so a browser never pairs new pages with the stylesheet of an older Jingle. */
    static final String ASSET_VERSION = Integer.toHexString(31 * HTMX_JS.hashCode() + STYLES_CSS.hashCode());

    private final Program program;
    private final Console console;
    private final HtmlRenderer renderer;

    /** The app name for a project that does not declare one: order_desk becomes Order desk. */
    public static String nameOf(Path project) {
        return Wording.label(String.valueOf(project.getFileName()));
    }

    /** @param name the name of the app as people should read it */
    public WebUi(Program program, String name) {
        this.program = Objects.requireNonNull(program, "program");
        this.console = Console.of(Inspection.of(program), name);
        this.renderer = new HtmlRenderer(console);
    }

    /** Returns true for {@code /}, {@code /web}, and {@code /web/...} (ignoring query strings). */
    public boolean handles(String target) {
        if (target == null) return false;
        String path = stripQuery(target);
        return path.equals("/") || path.equals(Program.WEB_PREFIX) || path.startsWith(Program.WEB_PREFIX + "/");
    }

    public WebResponse handle(String method, String target, String body, String contentType, boolean hxRequest) {
        boolean get = method.equals("GET");
        String path = stripQuery(target);
        if (path.equals("/")) return get ? redirect(Program.WEB_PREFIX) : methodNotAllowed("GET");

        String rest = path.substring(Program.WEB_PREFIX.length());
        if (rest.isEmpty() || rest.equals("/")) {
            if (!get) return methodNotAllowed("GET");
            if (console.sections().size() == 1) return redirect(console.sections().getFirst().href());
            return html(200, renderer.home());
        }
        if (rest.equals("/_assets/htmx.min.js")) {
            return get ? new WebResponse(200, WebResponse.Content.JAVASCRIPT, ASSET_HEADERS, HTMX_JS) : methodNotAllowed("GET");
        }
        if (rest.equals("/_assets/styles.css")) {
            return get ? new WebResponse(200, WebResponse.Content.CSS, ASSET_HEADERS, STYLES_CSS) : methodNotAllowed("GET");
        }

        String[] parts = rest.substring(1).split("/", -1);
        var section = parts.length > 2 ? null : console.section(parts[0]);
        if (section == null) return notFound();
        if (parts.length == 1) return get ? open(section, section.first()) : methodNotAllowed("GET");
        var action = section.action(parts[1]);
        if (action == null) return notFound();
        if (get) return open(section, action);
        if (action.view()) return methodNotAllowed("GET");
        return method.equals("POST") ? submit(section, action, body, contentType, hxRequest) : methodNotAllowed("GET, POST");
    }

    /** The answer when the transport refuses or fails a console request before this class can respond. */
    public WebResponse failure(int status, boolean hxRequest) {
        String heading = status == 403 ? "This form was sent from another site" : "Something went wrong on our side";
        String detail = status == 403 ? "Open the page here and fill it in again." : "Reload the page and try again.";
        return html(status, hxRequest ? HtmlRenderer.problemPanel(heading, detail) : renderer.message(heading, detail));
    }

    private WebResponse open(Console.Section section, Console.Action action) {
        if (!action.view()) {
            return html(200, renderer.action(section, action, renderer.form(section, action, Map.of(), Map.of(), null)));
        }
        var outcome = program.evaluate(action.operation().path());
        return html(pageStatus(outcome), renderer.action(section, action, renderer.content(outcome, action)));
    }

    private WebResponse submit(Console.Section section, Console.Action action, String body, String contentType, boolean hxRequest) {
        var values = new LinkedHashMap<String, String>();
        try {
            var form = FormDecoder.decode(body, contentType);
            for (var input : action.operation().inputs()) {
                var sent = form.get(RequestBuilder.PREFIX + input.name());
                if (sent != null) values.put(input.name(), sent.getFirst());
            }
        } catch (FormDecoder.FormException e) {
            String heading = e.status() == 413 ? "That's too much to send at once" : "We couldn't read that form";
            String problem = HtmlRenderer.problem(heading, e.status() == 413 ? "Shorten it and try again."
                    : "Reload the page and try again.", "");
            return answer(e.status(), section, action, renderer.form(section, action, Map.of(), Map.of(), problem), hxRequest);
        }

        var built = RequestBuilder.build(action.operation(), values);
        if (!built.errors().isEmpty()) {
            return answer(400, section, action, renderer.form(section, action, values, built.errors(), null), hxRequest);
        }
        var outcome = program.evaluate(built.input());
        // The interpreter has the final say on input. Show what it names beside the field.
        var failure = outcome.failure();
        var refused = failure == null || failure.field() == null ? null : action.operation().inputs().stream()
                .filter(input -> input.name().equals(failure.field())).findFirst().orElse(null);
        if (refused != null) {
            var errors = Map.of(refused.name(), failure.code().equals("missing_input")
                    ? RequestBuilder.required(refused) : RequestBuilder.invalid(refused));
            return answer(400, section, action, renderer.form(section, action, values, errors, null), hxRequest);
        }
        boolean added = action.operation().method().equals("POST") && outcome.response().status() < 400;
        return answer(pageStatus(outcome), section, action, renderer.form(section, action, added ? Map.of() : values,
                Map.of(), HtmlRenderer.outcome(outcome, action)), hxRequest);
    }

    private WebResponse answer(int status, Console.Section section, Console.Action action, String panel, boolean hxRequest) {
        return html(status, hxRequest ? panel : renderer.action(section, action, panel));
    }

    /** A 204 cannot carry the page that reports it. */
    private static int pageStatus(Program.Outcome outcome) {
        int status = outcome.response().status();
        return status == 204 ? 200 : status;
    }

    private WebResponse notFound() {
        return html(404, renderer.message("We couldn't find that page", "The address may be wrong, or the page may have moved."));
    }

    // Temporary, because browsers remember a permanent redirect for whatever runs on this port next.
    private static WebResponse redirect(String location) {
        return new WebResponse(302, null, Map.of("Location", location, "Cache-Control", "no-store"), null);
    }

    private static String stripQuery(String target) {
        int q = target.indexOf('?');
        return q < 0 ? target : target.substring(0, q);
    }

    private static WebResponse html(int status, String body) {
        return new WebResponse(status, WebResponse.Content.HTML, HTML_HEADERS, body);
    }

    private WebResponse methodNotAllowed(String allow) {
        var headers = new LinkedHashMap<>(HTML_HEADERS);
        headers.put("Allow", allow);
        return new WebResponse(405, WebResponse.Content.HTML, headers,
                renderer.message("This page can't do that", "Go back and use the form on the page."));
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
