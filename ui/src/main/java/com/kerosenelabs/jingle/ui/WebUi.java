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
    private static final String CONSOLE_JS = loadAsset("console.js");
    private static final String STYLES_CSS = loadAsset("styles.css");

    /** Changes with the assets, so a browser never pairs new pages with the stylesheet of an older Jingle. */
    static final String ASSET_VERSION = Integer.toHexString(
            31 * (31 * HTMX_JS.hashCode() + CONSOLE_JS.hashCode()) + STYLES_CSS.hashCode());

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
        this.renderer = new HtmlRenderer(console, program);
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
        if (rest.equals("/_assets/console.js")) {
            return get ? new WebResponse(200, WebResponse.Content.JAVASCRIPT, ASSET_HEADERS, CONSOLE_JS) : methodNotAllowed("GET");
        }
        if (rest.equals("/_assets/styles.css")) {
            return get ? new WebResponse(200, WebResponse.Content.CSS, ASSET_HEADERS, STYLES_CSS) : methodNotAllowed("GET");
        }
        if (rest.equals("/_empty")) {
            return get ? html(200, renderer.drawerEmpty(null)) : methodNotAllowed("GET");
        }

        String trimmed = rest.substring(1);
        Console.Section section = null;
        String remainder = "";
        for (var candidate : console.sections()) {
            if (trimmed.equals(candidate.slug())) {
                section = candidate;
                remainder = "";
                break;
            }
            if (trimmed.startsWith(candidate.slug() + "/") && (section == null || candidate.slug().length() > section.slug().length())) {
                if (trimmed.length() == candidate.slug().length() + 1) return notFound();
                section = candidate;
                remainder = trimmed.substring(candidate.slug().length() + 1);
            }
        }
        if (section == null) return notFound();
        if (remainder.isEmpty()) {
            if (!get) return methodNotAllowed("GET");
            return isCollection(section) ? openCollection(section) : open(section, section.first());
        }
        String[] tail = remainder.split("/", -1);
        if (tail[0].equals("_create") && tail.length == 1) {
            var createAction = findAction(section, "POST", false);
            if (createAction == null) return notFound();
            if (get) return html(200, renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            Map.of(), Map.of(), null), null, createAction.noun(), null));
            return method.equals("POST") ? submitCreateDrawer(section, createAction, body, contentType) : methodNotAllowed("GET, POST");
        }
        if (tail[0].equals("_record") && (tail.length == 2 || (tail.length == 3 && tail[2].equals("delete")))) {
            String recordId = tail[1];
            if (recordId.isBlank()) return notFound();
            if (tail.length == 3) {
                var deleteAction = findAction(section, "DELETE", true);
                if (deleteAction == null) return notFound();
                return method.equals("POST") ? submitDeleteDrawer(section, deleteAction, recordId) : methodNotAllowed("POST");
            }
            if (get) return openRecordDrawer(section, recordId);
            var replaceAction = findAction(section, "PUT", true);
            if (replaceAction == null) return methodNotAllowed("GET");
            return method.equals("POST") ? submitReplaceDrawer(section, replaceAction, recordId, body, contentType) : methodNotAllowed("GET, POST");
        }
        if (tail.length > 1) return notFound();
        var action = section.action(tail[0]);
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

    /** Render the built-in sign-in page using the same CSP-safe layout and styling. */
    public WebResponse loginPage(int status, String error) {
        return html(status, renderer.login(error));
    }

    private boolean isCollection(Console.Section section) {
        if (findAction(section, "GET", false) == null) return false;
        String resource = section.actions().getFirst().operation().resource();
        if (resource == null) return false;
        return program.models().stream().anyMatch(m -> m.name().equals(resource));
    }

    private static Console.Action findAction(Console.Section section, String method, boolean withId) {
        String resource = section.actions().isEmpty() ? null : section.actions().getFirst().operation().resource();
        for (var action : section.actions()) {
            var op = action.operation();
            if (!op.method().equals(method)) continue;
            if (resource != null && !resource.equals(op.resource())) continue;
            String expected = withId ? Program.API_PREFIX + "/" + section.slug() + "/{id}"
                    : Program.API_PREFIX + "/" + section.slug();
            if (op.path().equals(expected)) return action;
        }
        return null;
    }

    private WebResponse openCollection(Console.Section section) {
        var listAction = findAction(section, "GET", false);
        var createAction = findAction(section, "POST", false);
        var extraLinks = new java.util.ArrayList<Map<String, Object>>();
        var crudPaths = java.util.Set.of(
                Program.API_PREFIX + "/" + section.slug(),
                Program.API_PREFIX + "/" + section.slug() + "/{id}");
        for (var action : section.actions()) {
            if (!crudPaths.contains(action.operation().path())) {
                extraLinks.add(Map.of("href", action.href(section), "label", action.label()));
            }
        }
        var outcome = program.evaluate(new Program.Input(Program.Method.GET, listAction.operation().path() + "?limit=100", null, "application/json"));
        String tableHtml = renderer.collectionTable(section, outcome, false);
        return html(pageStatus(outcome), renderer.collection(section, tableHtml, createAction, extraLinks));
    }

    private String refreshedTable(Console.Section section) {
        var listAction = findAction(section, "GET", false);
        if (listAction == null) return null;
        var outcome = program.evaluate(new Program.Input(Program.Method.GET, listAction.operation().path() + "?limit=100", null, "application/json"));
        return renderer.collectionTable(section, outcome, true);
    }

    private WebResponse openRecordDrawer(Console.Section section, String recordId) {
        var findAction = findAction(section, "GET", true);
        var replaceAction = findAction(section, "PUT", true);
        var deleteAction = findAction(section, "DELETE", true);
        if (findAction == null) return notFound();
        var outcome = program.evaluate(new Program.Input(
                Program.Method.GET, Program.API_PREFIX + "/" + section.slug() + "/" + recordId, null, "application/json"));
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer("Record not found",
                    HtmlRenderer.problem("We couldn't find that record", "It may have been deleted.", ""), null, null, null));
        }
        var record = outcome.response().body();
        String title = (findAction.noun() == null ? "Record" : Wording.sentence(findAction.noun()))
                + " · " + (recordId.length() > 8 ? recordId.substring(0, 8) : recordId);
        String bodyHtml;
        if (replaceAction != null) {
            var values = new LinkedHashMap<String, String>();
            record.forEach((k, v) -> {
                if (v != null && !"id".equals(k)) values.put(k, String.valueOf(v));
            });
            bodyHtml = renderer.drawerForm(replaceAction, section.href() + "/_record/" + recordId,
                    "Save changes", values, Map.of(), null);
        } else {
            bodyHtml = renderer.details(record);
        }
        String deleteHref = deleteAction == null ? null : section.href() + "/_record/" + recordId + "/delete";
        return html(200, renderer.drawer(title, bodyHtml, deleteHref, findAction.noun(), null));
    }

    private WebResponse submitCreateDrawer(Console.Section section, Console.Action createAction, String body, String contentType) {
        var values = new LinkedHashMap<String, String>();
        try {
            var form = FormDecoder.decode(body, contentType);
            for (var input : createAction.operation().inputs()) {
                var sent = form.get(RequestBuilder.PREFIX + input.name());
                if (sent != null) values.put(input.name(), sent.getFirst());
            }
        } catch (FormDecoder.FormException e) {
            return html(e.status(), renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            Map.of(), Map.of(), HtmlRenderer.problem("We couldn't read that form", "Try again.", "")),
                    null, createAction.noun(), null));
        }
        var built = RequestBuilder.build(createAction.operation(), values);
        if (!built.errors().isEmpty()) {
            return html(400, renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            values, built.errors(), null), null, createAction.noun(), null));
        }
        var outcome = program.evaluate(built.input());
        var failure = outcome.failure();
        var refused = failure == null || failure.field() == null ? null : createAction.operation().inputs().stream()
                .filter(input -> input.name().equals(failure.field())).findFirst().orElse(null);
        if (refused != null) {
            var errors = Map.of(refused.name(), failure.code().equals("missing_input")
                    ? RequestBuilder.required(refused) : RequestBuilder.invalid(refused));
            return html(400, renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            values, errors, null), null, createAction.noun(), null));
        }
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            values, Map.of(), HtmlRenderer.outcome(outcome, createAction)), null, createAction.noun(), null));
        }
        return html(200, renderer.drawerEmpty(refreshedTable(section)));
    }

    private WebResponse submitReplaceDrawer(Console.Section section, Console.Action replaceAction, String recordId,
                                            String body, String contentType) {
        var values = new LinkedHashMap<String, String>();
        values.put("id", recordId);
        try {
            var form = FormDecoder.decode(body, contentType);
            for (var input : replaceAction.operation().inputs()) {
                if (input.name().equals("id")) continue;
                var sent = form.get(RequestBuilder.PREFIX + input.name());
                if (sent != null) values.put(input.name(), sent.getFirst());
            }
        } catch (FormDecoder.FormException e) {
            return html(e.status(), renderer.drawer("Edit",
                    renderer.drawerForm(replaceAction, section.href() + "/_record/" + recordId, "Save changes",
                            values, Map.of(), HtmlRenderer.problem("We couldn't read that form", "Try again.", "")),
                    null, replaceAction.noun(), null));
        }
        var built = RequestBuilder.build(replaceAction.operation(), values);
        if (!built.errors().isEmpty()) {
            return html(400, renderer.drawer("Edit",
                    renderer.drawerForm(replaceAction, section.href() + "/_record/" + recordId, "Save changes",
                            values, built.errors(), null), null, replaceAction.noun(), null));
        }
        var outcome = program.evaluate(built.input());
        var failure = outcome.failure();
        var refused = failure == null || failure.field() == null ? null : replaceAction.operation().inputs().stream()
                .filter(input -> input.name().equals(failure.field())).findFirst().orElse(null);
        if (refused != null) {
            var errors = Map.of(refused.name(), failure.code().equals("missing_input")
                    ? RequestBuilder.required(refused) : RequestBuilder.invalid(refused));
            return html(400, renderer.drawer("Edit",
                    renderer.drawerForm(replaceAction, section.href() + "/_record/" + recordId, "Save changes",
                            values, errors, null), null, replaceAction.noun(), null));
        }
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer("Edit",
                    renderer.drawerForm(replaceAction, section.href() + "/_record/" + recordId, "Save changes",
                            values, Map.of(), HtmlRenderer.outcome(outcome, replaceAction)), null, replaceAction.noun(), null));
        }
        return html(200, renderer.drawerEmpty(refreshedTable(section)));
    }

    private WebResponse submitDeleteDrawer(Console.Section section, Console.Action deleteAction, String recordId) {
        var outcome = program.evaluate(new Program.Input(
                Program.Method.DELETE, Program.API_PREFIX + "/" + section.slug() + "/" + recordId, null, "application/json"));
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer("Could not delete",
                    HtmlRenderer.outcome(outcome, deleteAction), null, deleteAction.noun(), null));
        }
        return html(200, renderer.drawerEmpty(refreshedTable(section)));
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
