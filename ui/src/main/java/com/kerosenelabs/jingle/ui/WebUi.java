package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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

    /** Callback for reading persisted audit log entries into the web console. */
    @FunctionalInterface
    public interface AuditReader {
        /**
         * Reads recent audit entries newest-first, optionally filtered by resource and/or record ID.
         *
         * @param resource optional resource name filter
         * @param recordId optional record ID filter
         * @param limit    maximum number of entries to return
         * @return matching audit entries
         */
        List<com.kerosenelabs.jingle.Storage.AuditEntry> read(String resource, String recordId, int limit);
    }

    private final Program program;
    private final Console console;
    private final HtmlRenderer renderer;
    private final boolean hasAnyPublicAction;
    private volatile AuditReader auditReader;

    /**
     * Returns the app name for a project that does not declare one (e.g. {@code order_desk} becomes
     * {@code Order desk}).
     *
     * @param project project root path
     * @return formatted human-readable application name
     */
    public static String nameOf(Path project) {
        return Wording.label(String.valueOf(project.getFileName()));
    }

    /**
     * Builds the web console UI model and renderer from a checked {@link Program}.
     *
     * @param program checked Jingle program
     * @param name    the name of the app as people should read it
     */
    public WebUi(Program program, String name) {
        this.program = Objects.requireNonNull(program, "program");
        this.console = Console.of(Inspection.of(program), name);
        this.renderer = new HtmlRenderer(console, program);
        this.hasAnyPublicAction = console.sections().isEmpty() || console.sections().stream()
                .flatMap(s -> s.actions().stream())
                .anyMatch(a -> "public".equals(a.operation().access()));
    }

    /**
     * Attaches an {@link AuditReader} to enable the {@code /web/_audit} feed and drawer history panels.
     *
     * @param reader audit log reader, or {@code null} to disable audit views
     * @return this {@link WebUi} instance
     */
    public WebUi withAuditReader(AuditReader reader) {
        this.auditReader = reader;
        this.renderer.setHasAudit(reader != null);
        return this;
    }

    /**
     * Returns {@code true} for {@code /}, {@code /web}, and {@code /web/...} (including
     * percent-encoded {@code /web}).
     *
     * @param target raw request target path
     * @return {@code true} if this web UI owns the route
     */
    public boolean handles(String target) {
        if (target == null) return false;
        String path = stripQuery(target);
        if (path.equals("/") || path.equals(Program.WEB_PREFIX) || path.startsWith(Program.WEB_PREFIX + "/")) {
            return true;
        }
        var segments = parseSegments(target);
        return segments != null && !segments.isEmpty() && segments.getFirst().equals("web");
    }

    /**
     * Resolves the declarative access rule ({@code "public"}, {@code "authenticated"}, or
     * {@code "role:..."}) required for a {@code /web} target after canonical percent-decoding.
     *
     * @param method HTTP method name
     * @param target raw request target path
     * @return required access rule string
     */
    public String requiredAccess(String method, String target) {
        var segments = parseSegments(target);
        if (segments == null || segments.isEmpty() || !segments.getFirst().equals("web")) return "public";
        if (segments.size() == 1 || (segments.size() == 2 && segments.get(1).isEmpty())) {
            if (console.sections().size() == 1) {
                var sole = console.sections().getFirst();
                var entry = isCollection(sole) ? findAction(sole, "GET", false) : sole.first();
                return entry == null ? "public" : entry.operation().access();
            }
            return hasAnyPublicAction ? "public" : "authenticated";
        }
        if (segments.size() == 3 && segments.get(1).equals("_assets")) return "public";
        if (segments.size() == 2) {
            String second = segments.get(1);
            if (second.equals("_empty") || second.equals("login") || second.equals("logout")) return "public";
            if (second.equals("_audit")) return "role:admin";
        }
        String trimmed = String.join("/", segments.subList(1, segments.size()));
        var match = matchSection(trimmed);
        if (match == null) return "public";
        var section = match.section();
        String remainder = match.remainder();
        if (remainder.isEmpty()) {
            var entry = isCollection(section) ? findAction(section, "GET", false) : section.first();
            return entry == null ? "public" : entry.operation().access();
        }
        String[] tail = remainder.split("/", -1);
        if (tail[0].equals("_create") && tail.length == 1) {
            var createAction = findAction(section, "POST", false);
            return createAction == null ? "public" : createAction.operation().access();
        }
        if (tail[0].equals("_record") && (tail.length == 2 || (tail.length == 3 && tail[2].equals("delete")))) {
            if (tail[1].isBlank()) return "public";
            if (tail.length == 3) {
                var deleteAction = findAction(section, "DELETE", true);
                return deleteAction == null ? "public" : deleteAction.operation().access();
            }
            if ("GET".equals(method)) {
                var findAction = findAction(section, "GET", true);
                return findAction == null ? "public" : findAction.operation().access();
            }
            var editAction = findEditAction(section);
            return editAction == null ? "public" : editAction.operation().access();
        }
        if (tail.length > 1) return "public";
        var action = section.action(tail[0]);
        return action == null ? "public" : action.operation().access();
    }

    /**
     * Handles a {@code /web} console request using the default CLI principal.
     *
     * @param method      HTTP method
     * @param target      request target path and optional query string
     * @param body        request body, or {@code null}
     * @param contentType request {@code Content-Type} header, or {@code null}
     * @param hxRequest   {@code true} when handling an HTMX partial request
     * @return rendered {@link WebResponse}
     */
    public WebResponse handle(String method, String target, String body, String contentType, boolean hxRequest) {
        return handle(method, target, body, contentType, hxRequest, Program.Principal.CLI);
    }

    /**
     * Handles a {@code /web} console request on behalf of {@code principal}.
     *
     * @param method      HTTP method
     * @param target      request target path and optional query string
     * @param body        request body, or {@code null}
     * @param contentType request {@code Content-Type} header, or {@code null}
     * @param hxRequest   {@code true} when handling an HTMX partial request
     * @param principal   authenticated caller, or {@code null} to default to CLI
     * @return rendered {@link WebResponse}
     */
    public WebResponse handle(String method, String target, String body, String contentType, boolean hxRequest,
                              Program.Principal principal) {
        Program.Principal caller = principal == null ? Program.Principal.CLI : principal;
        boolean get = method.equals("GET");
        var segments = parseSegments(target);
        if (segments == null) return notFound(caller);
        if (segments.isEmpty()) return get ? redirect(Program.WEB_PREFIX) : methodNotAllowed("GET", caller);
        if (!segments.getFirst().equals("web")) return notFound(caller);

        if (segments.size() == 1 || (segments.size() == 2 && segments.get(1).isEmpty())) {
            if (!get) return methodNotAllowed("GET", caller);
            if (console.sections().size() == 1) return redirect(console.sections().getFirst().href());
            if (!hasAnyPublicAction && !caller.allows("authenticated")) return authFailure(caller, hxRequest);
            return html(200, renderer.home(caller));
        }
        if (segments.size() == 3 && segments.get(1).equals("_assets")) {
            return switch (segments.get(2)) {
                case "htmx.min.js" -> get ? new WebResponse(200, WebResponse.Content.JAVASCRIPT, ASSET_HEADERS, HTMX_JS) : methodNotAllowed("GET", caller);
                case "console.js" -> get ? new WebResponse(200, WebResponse.Content.JAVASCRIPT, ASSET_HEADERS, CONSOLE_JS) : methodNotAllowed("GET", caller);
                case "styles.css" -> get ? new WebResponse(200, WebResponse.Content.CSS, ASSET_HEADERS, STYLES_CSS) : methodNotAllowed("GET", caller);
                default -> notFound(caller);
            };
        }
        if (segments.size() == 2 && segments.get(1).equals("_empty")) {
            return get ? html(200, renderer.drawerEmpty(null)) : methodNotAllowed("GET", caller);
        }
        if (segments.size() == 2 && segments.get(1).equals("_audit")) {
            if (!get) return methodNotAllowed("GET", caller);
            if (!caller.allows("role:admin")) return authFailure(caller, hxRequest);
            if (auditReader == null) return notFound(caller);
            Map<String, String> query;
            try {
                query = queryParams(target);
            } catch (FormDecoder.FormException badQuery) {
                return html(400, renderer.message("We couldn't read that address",
                        "Check the address and try again.", caller));
            }
            String resource = query.get("resource");
            String recordId = query.get("recordId");
            int limit = parseLimit(query.get("limit"), 100);
            var entries = auditReader.read(resource, recordId, limit);
            return html(200, renderer.audit(entries, resource, caller));
        }

        String trimmed = String.join("/", segments.subList(1, segments.size()));
        var matched = matchSection(trimmed);
        if (matched == null) return notFound(caller);
        var section = matched.section();
        String remainder = matched.remainder();

        if (remainder.isEmpty()) {
            if (!get) return methodNotAllowed("GET", caller);
            return isCollection(section) ? openCollection(section, caller, hxRequest) : open(section, section.first(), caller, hxRequest);
        }
        String[] tail = remainder.split("/", -1);
        if (tail[0].equals("_create") && tail.length == 1) {
            var createAction = findAction(section, "POST", false);
            if (createAction == null) return notFound(caller);
            if (!caller.allows(createAction.operation().access())) return authFailure(caller, hxRequest);
            if (get) return html(200, renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            Map.of(), Map.of(), null, caller), null, createAction.noun(), null));
            return method.equals("POST") ? submitCreateDrawer(section, createAction, body, contentType, caller)
                    : methodNotAllowed("GET, POST", caller);
        }
        if (tail[0].equals("_record") && (tail.length == 2 || (tail.length == 3 && tail[2].equals("delete")))) {
            String recordId = tail[1];
            if (recordId.isBlank()) return notFound(caller);
            if (tail.length == 3) {
                var deleteAction = findAction(section, "DELETE", true);
                if (deleteAction == null) return notFound(caller);
                if (!method.equals("POST")) return methodNotAllowed("POST", caller);
                if (!caller.allows(deleteAction.operation().access())) return authFailure(caller, hxRequest);
                return submitDeleteDrawer(section, deleteAction, recordId, caller);
            }
            if (get) return openRecordDrawer(section, recordId, caller, hxRequest);
            var editAction = findEditAction(section);
            if (editAction == null) return methodNotAllowed("GET", caller);
            if (!method.equals("POST")) return methodNotAllowed("GET, POST", caller);
            if (!caller.allows(editAction.operation().access())) return authFailure(caller, hxRequest);
            return submitEditDrawer(section, editAction, recordId, body, contentType, caller);
        }
        if (tail.length > 1) return notFound(caller);
        var action = section.action(tail[0]);
        if (action == null) return notFound(caller);
        if (get) return open(section, action, caller, hxRequest);
        if (action.view()) return methodNotAllowed("GET", caller);
        if (!method.equals("POST")) return methodNotAllowed("GET, POST", caller);
        if (!caller.allows(action.operation().access())) return authFailure(caller, hxRequest);
        return submit(section, action, body, contentType, hxRequest, caller);
    }

    /**
     * Returns the HTML answer when the transport refuses or fails a console request before this
     * class can respond, using the anonymous principal.
     *
     * @param status    HTTP status code
     * @param hxRequest {@code true} when responding to an HTMX partial request
     * @return formatted HTML error response
     */
    public WebResponse failure(int status, boolean hxRequest) {
        return failure(status, hxRequest, Program.Principal.ANONYMOUS);
    }

    /**
     * Renders an HTML error page (or HTMX fragment) scoped to the caller's principal so navigation
     * never leaks unauthorized sections or the admin Audit log link.
     *
     * @param status    HTTP status code ({@code 401}, {@code 403}, {@code 404}, or {@code 500})
     * @param hxRequest {@code true} when responding to an HTMX partial request
     * @param principal authenticated caller, or {@code null} for anonymous
     * @return formatted HTML error response
     */
    public WebResponse failure(int status, boolean hxRequest, Program.Principal principal) {
        Program.Principal caller = principal == null ? Program.Principal.ANONYMOUS : principal;
        String heading = switch (status) {
            case 401 -> "Please sign in first";
            case 403 -> caller.isAuthenticated() ? "You don't have permission to do that" : "This form was sent from another site";
            case 404 -> "We couldn't find that page";
            default -> "Something went wrong on our side";
        };
        String detail = switch (status) {
            case 401 -> "Sign in to continue.";
            case 403 -> caller.isAuthenticated() ? "Ask an administrator if you need access." : "Open the page here and fill it in again.";
            case 404 -> "Check the address and try again.";
            default -> "Reload the page and try again.";
        };
        return html(status, hxRequest ? HtmlRenderer.problemPanel(heading, detail) : renderer.message(heading, detail, caller));
    }

    /**
     * Builds a {@code 401} or {@code 403} HTML response (or HTMX panel fragment) based on whether
     * {@code caller} is authenticated.
     *
     * @param caller    caller principal
     * @param hxRequest {@code true} for HTMX partial responses
     * @return unauthorized or forbidden HTML response
     */
    private WebResponse authFailure(Program.Principal caller, boolean hxRequest) {
        int status = caller.isAuthenticated() ? 403 : 401;
        String heading = status == 401 ? "Please sign in first" : "You don't have permission to do that";
        String detail = status == 401 ? "Sign in to continue." : "Ask an administrator if you need access.";
        return html(status, hxRequest ? HtmlRenderer.problemPanel(heading, detail) : renderer.message(heading, detail, caller));
    }

    /**
     * Pairs a matched {@link Console.Section} with the remaining subpath beneath it.
     *
     * @param section   matched console section
     * @param remainder trailing subpath after the section slug (empty string for exact match)
     */
    private record SectionMatch(Console.Section section, String remainder) {}

    /**
     * Matches the longest section slug prefix in {@code trimmed}.
     *
     * @param trimmed path under {@code /web/} without leading or trailing slash
     * @return matched section and remainder, or {@code null} if no section matches
     */
    private SectionMatch matchSection(String trimmed) {
        Console.Section section = null;
        String remainder = "";
        for (var candidate : console.sections()) {
            if (trimmed.equals(candidate.slug())) {
                section = candidate;
                remainder = "";
                break;
            }
            if (trimmed.startsWith(candidate.slug() + "/") && (section == null || candidate.slug().length() > section.slug().length())) {
                if (trimmed.length() == candidate.slug().length() + 1) return null;
                section = candidate;
                remainder = trimmed.substring(candidate.slug().length() + 1);
            }
        }
        return section == null ? null : new SectionMatch(section, remainder);
    }

    /**
     * Canonically splits and percent-decodes a request target path into safe segments, rejecting
     * empty interior segments, dot segments, slashes, backslashes, and NUL bytes.
     *
     * @param target raw request target
     * @return decoded segment list, or {@code null} if malformed or unsafe
     */
    private static List<String> parseSegments(String target) {
        if (target == null || target.isEmpty() || !target.startsWith("/")) return null;
        String path = stripQuery(target);
        if (path.equals("/")) return List.of();
        String[] rawParts = path.substring(1).split("/", -1);
        var out = new ArrayList<String>(rawParts.length);
        for (int i = 0; i < rawParts.length; i++) {
            String raw = rawParts[i];
            if (raw.isEmpty()) {
                if (i == 1 && rawParts.length == 2 && !out.isEmpty() && out.getFirst().equals("web")) {
                    out.add("");
                    continue;
                }
                return null;
            }
            try {
                String decoded = FormDecoder.decodePathSegment(raw);
                if (decoded.isEmpty() || decoded.equals(".") || decoded.equals("..")
                        || decoded.contains("/") || decoded.contains("\\") || decoded.indexOf('\0') >= 0) {
                    return null;
                }
                out.add(decoded);
            } catch (FormDecoder.FormException bad) {
                return null;
            }
        }
        return out;
    }

    /**
     * Opens a single console action page (or executes it immediately if it is a no-input view).
     *
     * @param section   owning section
     * @param action    target action
     * @param caller    authenticated or anonymous principal
     * @param hxRequest {@code true} for HTMX partial requests
     * @return rendered HTML response
     */
    private WebResponse open(Console.Section section, Console.Action action, Program.Principal caller, boolean hxRequest) {
        if (!caller.allows(action.operation().access())) return authFailure(caller, hxRequest);
        if (!action.view()) {
            return html(200, renderer.action(section, action, renderer.form(section, action, Map.of(), Map.of(), null, caller), caller));
        }
        var outcome = program.evaluate(new Program.Input(Program.Method.GET, action.operation().path(), null, null, caller));
        return html(pageStatus(outcome), renderer.action(section, action, renderer.content(outcome, action), caller));
    }

    /**
     * Decodes a submitted action form, validates inputs via {@link RequestBuilder}, evaluates the
     * action through {@link Program#evaluate(Program.Input)}, and renders either field errors or
     * the formatted outcome panel.
     *
     * @param section     owning section
     * @param action      target action
     * @param body        raw form body
     * @param contentType request {@code Content-Type} header
     * @param hxRequest   {@code true} for HTMX partial requests
     * @param caller      caller principal
     * @return rendered HTML response
     */
    private WebResponse submit(Console.Section section, Console.Action action, String body, String contentType,
                               boolean hxRequest, Program.Principal caller) {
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
            return answer(e.status(), section, action, renderer.form(section, action, Map.of(), Map.of(), problem, caller), hxRequest, caller);
        }

        var built = RequestBuilder.build(action.operation(), values);
        if (!built.errors().isEmpty()) {
            return answer(400, section, action, renderer.form(section, action, values, built.errors(), null, caller), hxRequest, caller);
        }
        var outcome = program.evaluate(built.input().withPrincipal(caller));
        // The interpreter has the final say on input. Show what it names beside the field.
        var failure = outcome.failure();
        var refused = failure == null || failure.field() == null ? null : action.operation().inputs().stream()
                .filter(input -> input.name().equals(failure.field())).findFirst().orElse(null);
        if (refused != null) {
            var errors = Map.of(refused.name(), failure.code().equals("missing_input")
                    ? RequestBuilder.required(refused) : RequestBuilder.invalid(refused));
            return answer(400, section, action, renderer.form(section, action, values, errors, null, caller), hxRequest, caller);
        }
        boolean added = action.operation().method().equals("POST") && outcome.response().status() < 400;
        return answer(pageStatus(outcome), section, action, renderer.form(section, action, added ? Map.of() : values,
                Map.of(), HtmlRenderer.outcome(outcome, action), caller), hxRequest, caller);
    }

    /**
     * Returns either the bare panel fragment (for HTMX requests) or the full action page wrapper.
     *
     * @param status    HTTP status code
     * @param section   owning section
     * @param action    target action
     * @param panel     rendered inner panel HTML
     * @param hxRequest {@code true} to return only {@code panel}
     * @param caller    caller principal
     * @return HTML {@link WebResponse}
     */
    private WebResponse answer(int status, Console.Section section, Console.Action action, String panel,
                               boolean hxRequest, Program.Principal caller) {
        return html(status, hxRequest ? panel : renderer.action(section, action, panel, caller));
    }

    /**
     * Converts {@code 204 No Content} to {@code 200 OK} because HTML responses cannot carry a body
     * with status 204.
     *
     * @param outcome evaluated program outcome
     * @return HTTP status code suitable for an HTML response
     */
    private static int pageStatus(Program.Outcome outcome) {
        int status = outcome.response().status();
        return status == 204 ? 200 : status;
    }

    /**
     * Renders a {@code 404 Not Found} HTML page scoped to {@code caller}.
     *
     * @param caller caller principal
     * @return 404 HTML response
     */
    private WebResponse notFound(Program.Principal caller) {
        return html(404, renderer.message("We couldn't find that page",
                "The address may be wrong, or the page may have moved.", caller));
    }

    /**
     * Builds a temporary {@code 302 Found} redirect with {@code Cache-Control: no-store} so
     * browsers never cache a permanent redirect for whatever runs on this port next.
     *
     * @param location redirect target URL
     * @return bodyless 302 redirect response
     */
    private static WebResponse redirect(String location) {
        return new WebResponse(302, null, Map.of("Location", location, "Cache-Control", "no-store"), null);
    }

    /**
     * Strips any {@code ?query} suffix from {@code target}.
     *
     * @param target raw request target
     * @return path portion only
     */
    private static String stripQuery(String target) {
        int q = target.indexOf('?');
        return q < 0 ? target : target.substring(0, q);
    }

    /**
     * Wraps an HTML body with the console's strict CSP, {@code nosniff}, and {@code no-store} headers.
     *
     * @param status HTTP status code
     * @param body   rendered HTML document or fragment
     * @return HTML {@link WebResponse}
     */
    private static WebResponse html(int status, String body) {
        return new WebResponse(status, WebResponse.Content.HTML, HTML_HEADERS, body);
    }

    /**
     * Renders the built-in sign-in page using the same CSP-safe layout and styling.
     *
     * @param status HTTP status code (e.g. {@code 200}, {@code 401}, {@code 503})
     * @param error  optional error message banner
     * @return rendered login page {@link WebResponse}
     */
    public WebResponse loginPage(int status, String error) {
        return html(status, renderer.login(error));
    }

    /**
     * Returns whether {@code section} backs a persistent resource collection with a list endpoint.
     *
     * @param section console section
     * @return {@code true} if the section renders the collection table/drawer view
     */
    private boolean isCollection(Console.Section section) {
        if (findAction(section, "GET", false) == null) return false;
        String resource = section.actions().getFirst().operation().resource();
        if (resource == null) return false;
        return program.models().stream().anyMatch(m -> m.name().equals(resource));
    }

    /**
     * Finds the standard CRUD action matching {@code method} on the section's root or {@code /{id}} path.
     *
     * @param section console section
     * @param method  HTTP method name
     * @param withId  {@code true} to match {@code /{id}}, {@code false} for the collection root
     * @return matching action, or {@code null} if absent
     */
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

    /**
     * Finds the edit action ({@code PUT} preferred, otherwise {@code PATCH}) for {@code section}.
     *
     * @param section console section
     * @return edit action, or {@code null} if neither exists
     */
    private static Console.Action findEditAction(Console.Section section) {
        var replace = findAction(section, "PUT", true);
        return replace != null ? replace : findAction(section, "PATCH", true);
    }

    /**
     * Finds the best edit action ({@code PUT} or {@code PATCH}) permitted for {@code caller},
     * falling back to the declared edit action if neither is allowed.
     *
     * @param section console section
     * @param caller  caller principal
     * @return edit action, or {@code null} if none exists
     */
    private static Console.Action findEditAction(Console.Section section, Program.Principal caller) {
        var replace = findAction(section, "PUT", true);
        if (replace != null && caller.allows(replace.operation().access())) return replace;
        var update = findAction(section, "PATCH", true);
        if (update != null && caller.allows(update.operation().access())) return update;
        return replace != null ? replace : update;
    }

    /**
     * Loads and renders the collection index page with records fetched as {@code caller}.
     *
     * @param section   collection section
     * @param caller    caller principal
     * @param hxRequest {@code true} for HTMX partial requests
     * @return rendered collection HTML response
     */
    private WebResponse openCollection(Console.Section section, Program.Principal caller, boolean hxRequest) {
        var listAction = findAction(section, "GET", false);
        if (!caller.allows(listAction.operation().access())) return authFailure(caller, hxRequest);
        var rawCreate = findAction(section, "POST", false);
        var createAction = rawCreate != null && caller.allows(rawCreate.operation().access()) ? rawCreate : null;
        var extraLinks = new ArrayList<Map<String, Object>>();
        var crudPaths = java.util.Set.of(
                Program.API_PREFIX + "/" + section.slug(),
                Program.API_PREFIX + "/" + section.slug() + "/{id}");
        for (var action : section.actions()) {
            if (!crudPaths.contains(action.operation().path()) && caller.allows(action.operation().access())) {
                extraLinks.add(Map.of("href", action.href(section), "label", action.label()));
            }
        }
        var findAction = findAction(section, "GET", true);
        boolean canFind = findAction != null && caller.allows(findAction.operation().access());
        var outcome = program.evaluate(new Program.Input(
                Program.Method.GET, listAction.operation().path() + "?limit=100", null, "application/json", caller));
        String tableHtml = renderer.collectionTable(section, outcome, false, canFind);
        return html(pageStatus(outcome), renderer.collection(section, tableHtml, createAction, extraLinks, caller));
    }

    /**
     * Re-queries the collection list to emit an out-of-band HTMX table refresh after a drawer write.
     *
     * @param section collection section
     * @param caller  caller principal
     * @return OOB-wrapped table HTML fragment, or {@code null} if unavailable
     */
    private String refreshedTable(Console.Section section, Program.Principal caller) {
        var listAction = findAction(section, "GET", false);
        if (listAction == null) return null;
        var outcome = program.evaluate(new Program.Input(
                Program.Method.GET, listAction.operation().path() + "?limit=100", null, "application/json", caller));
        if (outcome.response().status() != 200) return null;
        return renderer.collectionTable(section, outcome, true);
    }

    /**
     * Fetches a single record and renders its slide-over drawer (edit form when permitted,
     * otherwise read-only details), appending admin-only audit history when available.
     *
     * @param section   collection section
     * @param recordId  record identifier
     * @param caller    caller principal
     * @param hxRequest {@code true} for HTMX partial requests
     * @return rendered drawer HTML fragment
     */
    private WebResponse openRecordDrawer(Console.Section section, String recordId, Program.Principal caller, boolean hxRequest) {
        var findAction = findAction(section, "GET", true);
        var editAction = findEditAction(section, caller);
        var deleteAction = findAction(section, "DELETE", true);
        if (findAction == null) return notFound(caller);
        if (!caller.allows(findAction.operation().access())) return authFailure(caller, hxRequest);
        String encodedId = FormDecoder.encodeComponent(recordId);
        var outcome = program.evaluate(new Program.Input(
                Program.Method.GET, Program.API_PREFIX + "/" + section.slug() + "/" + encodedId, null, "application/json", caller));
        if (outcome.response().status() >= 400) {
            int st = pageStatus(outcome);
            String title = st == 404 ? "Record not found" : "Couldn't load record";
            String heading = st == 404 ? "We couldn't find that record" : "We couldn't load that record";
            String detail = st == 404 ? "It may have been deleted." : (st == 403 ? "Ask an administrator if you need access." : "Try again in a moment.");
            return html(st, renderer.drawer(title, HtmlRenderer.problem(heading, detail, ""), null, null, null));
        }
        var record = outcome.response().body();
        String title = (findAction.noun() == null ? "Record" : Wording.sentence(findAction.noun()))
                + " · " + (recordId.length() > 8 ? recordId.substring(0, 8) : recordId);
        String bodyHtml;
        if (editAction != null && caller.allows(editAction.operation().access())) {
            var values = new LinkedHashMap<String, String>();
            record.forEach((k, v) -> {
                if (v != null && !"id".equals(k)) values.put(k, String.valueOf(v));
            });
            bodyHtml = renderer.drawerForm(editAction, section.href() + "/_record/" + encodedId,
                    "Save changes", values, Map.of(), null, caller);
        } else {
            bodyHtml = renderer.details(record);
        }
        if (auditReader != null && findAction.operation().resource() != null && caller.allows("role:admin")) {
            var history = auditReader.read(findAction.operation().resource(), recordId, 10);
            if (!history.isEmpty()) {
                bodyHtml += renderer.auditHistory(history);
            }
        }
        String deleteHref = deleteAction != null && caller.allows(deleteAction.operation().access())
                ? section.href() + "/_record/" + encodedId + "/delete" : null;
        return html(200, renderer.drawer(title, bodyHtml, deleteHref, findAction.noun(), null));
    }

    /**
     * Parses query-string parameters from {@code target} into a last-value-wins map.
     *
     * @param target raw request target
     * @return decoded query parameter map
     * @throws FormDecoder.FormException if the query string contains invalid encoding
     */
    private static Map<String, String> queryParams(String target) {
        int q = target.indexOf('?');
        if (q < 0 || q == target.length() - 1) return Map.of();
        var raw = FormDecoder.decode(target.substring(q + 1), "application/x-www-form-urlencoded");
        var map = new LinkedHashMap<String, String>();
        raw.forEach((k, values) -> {
            if (!values.isEmpty()) map.put(k, values.getLast());
        });
        return map;
    }

    /**
     * Parses a numeric {@code limit} query parameter, clamping valid values to {@code 1..200}.
     *
     * @param raw      raw parameter string
     * @param fallback default value when {@code raw} is missing or non-numeric
     * @return bounded limit integer
     */
    private static int parseLimit(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Math.max(1, Math.min(Integer.parseInt(raw), 200));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /**
     * Handles {@code POST /web/{section}/_create}, returning validation errors in the drawer or
     * closing the drawer with an OOB table refresh on success.
     *
     * @param section      collection section
     * @param createAction POST create action
     * @param body         raw form body
     * @param contentType  request {@code Content-Type} header
     * @param caller       caller principal
     * @return rendered drawer HTML response
     */
    private WebResponse submitCreateDrawer(Console.Section section, Console.Action createAction,
                                           String body, String contentType, Program.Principal caller) {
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
                            Map.of(), Map.of(), HtmlRenderer.problem("We couldn't read that form", "Try again.", ""), caller),
                    null, createAction.noun(), null));
        }
        var built = RequestBuilder.build(createAction.operation(), values);
        if (!built.errors().isEmpty()) {
            return html(400, renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            values, built.errors(), null, caller), null, createAction.noun(), null));
        }
        var outcome = program.evaluate(built.input().withPrincipal(caller));
        var failure = outcome.failure();
        var refused = failure == null || failure.field() == null ? null : createAction.operation().inputs().stream()
                .filter(input -> input.name().equals(failure.field())).findFirst().orElse(null);
        if (refused != null) {
            var errors = Map.of(refused.name(), failure.code().equals("missing_input")
                    ? RequestBuilder.required(refused) : RequestBuilder.invalid(refused));
            return html(400, renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            values, errors, null, caller), null, createAction.noun(), null));
        }
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer(createAction.label(),
                    renderer.drawerForm(createAction, section.href() + "/_create", createAction.label(),
                            values, Map.of(), HtmlRenderer.outcome(outcome, createAction), caller), null, createAction.noun(), null));
        }
        return html(200, renderer.drawerEmpty(refreshedTable(section, caller)));
    }

    /**
     * Handles {@code POST /web/{section}/_record/{id}}, applying edits via {@code editAction} and
     * returning either validation errors in the drawer or an empty drawer with OOB table refresh.
     *
     * @param section     collection section
     * @param editAction  PUT or PATCH edit action
     * @param recordId    target record ID
     * @param body        raw form body
     * @param contentType request {@code Content-Type} header
     * @param caller      caller principal
     * @return rendered drawer HTML response
     */
    private WebResponse submitEditDrawer(Console.Section section, Console.Action editAction, String recordId,
                                         String body, String contentType, Program.Principal caller) {
        String encodedId = FormDecoder.encodeComponent(recordId);
        var values = new LinkedHashMap<String, String>();
        values.put("id", recordId);
        try {
            var form = FormDecoder.decode(body, contentType);
            for (var input : editAction.operation().inputs()) {
                if (input.name().equals("id")) continue;
                var sent = form.get(RequestBuilder.PREFIX + input.name());
                if (sent != null) values.put(input.name(), sent.getFirst());
            }
        } catch (FormDecoder.FormException e) {
            return html(e.status(), renderer.drawer("Edit",
                    renderer.drawerForm(editAction, section.href() + "/_record/" + encodedId, "Save changes",
                            values, Map.of(), HtmlRenderer.problem("We couldn't read that form", "Try again.", ""), caller),
                    null, editAction.noun(), null));
        }
        var built = RequestBuilder.build(editAction.operation(), values);
        if (!built.errors().isEmpty()) {
            return html(400, renderer.drawer("Edit",
                    renderer.drawerForm(editAction, section.href() + "/_record/" + encodedId, "Save changes",
                            values, built.errors(), null, caller), null, editAction.noun(), null));
        }
        var outcome = program.evaluate(built.input().withPrincipal(caller));
        var failure = outcome.failure();
        var refused = failure == null || failure.field() == null ? null : editAction.operation().inputs().stream()
                .filter(input -> input.name().equals(failure.field())).findFirst().orElse(null);
        if (refused != null) {
            var errors = Map.of(refused.name(), failure.code().equals("missing_input")
                    ? RequestBuilder.required(refused) : RequestBuilder.invalid(refused));
            return html(400, renderer.drawer("Edit",
                    renderer.drawerForm(editAction, section.href() + "/_record/" + encodedId, "Save changes",
                            values, errors, null, caller), null, editAction.noun(), null));
        }
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer("Edit",
                    renderer.drawerForm(editAction, section.href() + "/_record/" + encodedId, "Save changes",
                            values, Map.of(), HtmlRenderer.outcome(outcome, editAction), caller), null, editAction.noun(), null));
        }
        return html(200, renderer.drawerEmpty(refreshedTable(section, caller)));
    }

    /**
     * Handles {@code POST /web/{section}/_record/{id}/delete}, executing the DELETE action and
     * closing the drawer with an OOB table refresh on success.
     *
     * @param section      collection section
     * @param deleteAction DELETE action
     * @param recordId     target record ID
     * @param caller       caller principal
     * @return rendered drawer HTML response
     */
    private WebResponse submitDeleteDrawer(Console.Section section, Console.Action deleteAction,
                                           String recordId, Program.Principal caller) {
        String encodedId = FormDecoder.encodeComponent(recordId);
        var outcome = program.evaluate(new Program.Input(
                Program.Method.DELETE, Program.API_PREFIX + "/" + section.slug() + "/" + encodedId, null, "application/json", caller));
        if (outcome.response().status() >= 400) {
            return html(pageStatus(outcome), renderer.drawer("Could not delete",
                    HtmlRenderer.outcome(outcome, deleteAction), null, deleteAction.noun(), null));
        }
        return html(200, renderer.drawerEmpty(refreshedTable(section, caller)));
    }

    /**
     * Builds a {@code 405 Method Not Allowed} HTML response with an {@code Allow} header.
     *
     * @param allow  permitted HTTP methods header value
     * @param caller caller principal
     * @return 405 HTML response
     */
    private WebResponse methodNotAllowed(String allow, Program.Principal caller) {
        var headers = new LinkedHashMap<>(HTML_HEADERS);
        headers.put("Allow", allow);
        return new WebResponse(405, WebResponse.Content.HTML, headers,
                renderer.message("This page can't do that", "Go back and use the form on the page.", caller));
    }

    /**
     * Loads a bundled static web asset (HTMX, console JS, or CSS) from the classpath as UTF-8.
     *
     * @param name asset file name under {@value #ASSETS_DIR}
     * @return UTF-8 asset contents
     * @throws IllegalStateException if the resource is missing from the classpath
     * @throws UncheckedIOException  if reading the resource stream fails
     */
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
