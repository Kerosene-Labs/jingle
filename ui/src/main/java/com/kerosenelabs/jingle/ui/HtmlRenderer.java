package com.kerosenelabs.jingle.ui;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure server-side HTML renderer for {@link WebUi}.
 * All dynamic values pass through {@link #escape(String)}.
 * No inline scripts, inline styles, style attributes, or event handler attributes are emitted.
 */
final class HtmlRenderer {
    private static final String HTMX_CONFIG = "{\"allowEval\":false,\"selfRequestsOnly\":true,"
            + "\"includeIndicatorStyles\":false,\"responseHandling\":[{\"code\":\".*\",\"swap\":true}]}";
    private static final ObjectMapper PRETTY_JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private HtmlRenderer() {}

    static String escape(String value) {
        if (value == null || value.isEmpty()) return "";
        var out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(ch);
            }
        }
        return out.toString();
    }

    static String page(String title, String activeNav, String content) {
        var html = new StringBuilder(2048);
        html.append("<!doctype html>\n<html lang=\"en\" class=\"dark\">\n<head>\n");
        html.append("  <meta charset=\"utf-8\">\n");
        html.append("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
        html.append("  <meta name=\"htmx-config\" content='").append(HTMX_CONFIG).append("'>\n");
        html.append("  <title>").append(escape(title)).append(" — Jingle</title>\n");
        html.append("  <link rel=\"stylesheet\" href=\"").append(Program.WEB_PREFIX).append("/_assets/styles.css\">\n");
        html.append("  <script src=\"").append(Program.WEB_PREFIX).append("/_assets/htmx.min.js\" defer></script>\n");
        html.append("</head>\n");
        html.append("<body class=\"min-h-screen bg-slate-950 text-slate-100 antialiased\">\n");
        html.append("  <header class=\"border-b border-slate-800 bg-slate-900/80 backdrop-blur\">\n");
        html.append("    <div class=\"mx-auto flex max-w-6xl items-center justify-between px-4 py-3 sm:px-6\">\n");
        html.append("      <div class=\"flex items-center gap-6\">\n");
        html.append("        <a href=\"").append(Program.WEB_PREFIX)
                .append("\" class=\"flex items-center gap-2 text-base font-semibold tracking-tight text-white\">\n");
        html.append("          <span class=\"inline-flex h-7 w-7 items-center justify-center rounded-lg bg-amber-500/20 text-xs font-bold text-amber-400 ring-1 ring-amber-400/30\">J</span>\n");
        html.append("          <span>Jingle Console</span>\n");
        html.append("        </a>\n");
        html.append("        <nav class=\"flex items-center gap-1 text-sm\">\n");
        navLink(html, Program.WEB_PREFIX, "Overview", "overview".equals(activeNav));
        html.append("        </nav>\n");
        html.append("      </div>\n");
        html.append("      <div class=\"hidden items-center gap-2 text-xs text-slate-400 sm:flex\">\n");
        html.append("        <span class=\"rounded-full border border-slate-700 bg-slate-800/80 px-2.5 py-0.5 font-mono text-slate-300\">")
                .append(escape(Program.API_PREFIX)).append("</span>\n");
        html.append("        <span class=\"text-slate-500\">interpreted runtime</span>\n");
        html.append("      </div>\n");
        html.append("    </div>\n");
        html.append("  </header>\n");
        html.append("  <main class=\"mx-auto max-w-6xl px-4 py-8 sm:px-6\">\n");
        html.append(content);
        html.append("  </main>\n");
        html.append("  <footer class=\"mt-12 border-t border-slate-800/80 py-6\">\n");
        html.append("    <div class=\"mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-2 px-4 text-xs text-slate-500 sm:px-6\">\n");
        html.append("      <span>Jingle Web UI &middot; zero-build interpreted console</span>\n");
        html.append("      <span>Strict CSP &middot; local bundled assets</span>\n");
        html.append("    </div>\n");
        html.append("  </footer>\n");
        html.append("</body>\n</html>\n");
        return html.toString();
    }

    private static void navLink(StringBuilder html, String href, String label, boolean active) {
        String cls = active
                ? "rounded-md bg-slate-800 px-3 py-1.5 font-medium text-white"
                : "rounded-md px-3 py-1.5 text-slate-400 hover:bg-slate-800/60 hover:text-slate-100";
        html.append("          <a href=\"").append(escape(href)).append("\" class=\"").append(cls).append("\">")
                .append(escape(label)).append("</a>\n");
    }

    static String overview(Inspection inspection) {
        var html = new StringBuilder(4096);
        html.append("<section class=\"mb-8\">\n");
        html.append("  <h1 class=\"text-2xl font-semibold tracking-tight text-white\">API Overview</h1>\n");
        html.append("  <p class=\"mt-1 text-sm text-slate-400\">Inspect declared resources, response schemas, and live endpoints mounted under ")
                .append("<code class=\"rounded bg-slate-800 px-1.5 py-0.5 font-mono text-xs text-amber-300\">")
                .append(escape(Program.API_PREFIX)).append("</code>.</p>\n");
        html.append("  <div class=\"mt-6 grid grid-cols-1 gap-4 sm:grid-cols-3\">\n");
        statCard(html, "Resources", String.valueOf(inspection.resources().size()), "Declared scopes");
        statCard(html, "Types", String.valueOf(inspection.types().size()), "Exposed schemas");
        statCard(html, "Routes", String.valueOf(inspection.routes().size()), "Mounted under " + Program.API_PREFIX);
        html.append("  </div>\n");
        html.append("</section>\n");

        // Resources section
        if (!inspection.resources().isEmpty()) {
            html.append("<section class=\"mb-10\">\n");
            html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Resources</h2>\n");
            html.append("  <div class=\"grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3\">\n");
            for (String name : inspection.resources()) {
                Inspection.Resource resource = inspection.resource(name);
                int routeCount = resource == null ? 0 : resource.routes().size();
                int typeCount = resource == null ? 0 : resource.types().size();
                html.append("    <a href=\"").append(resourceHref(name))
                        .append("\" class=\"group block rounded-xl border border-slate-800 bg-slate-900/70 p-5 transition hover:border-amber-500/50 hover:bg-slate-900\">\n");
                html.append("      <div class=\"flex items-center justify-between\">\n");
                html.append("        <span class=\"text-base font-semibold text-white group-hover:text-amber-300\">")
                        .append(escape(name)).append("</span>\n");
                html.append("        <span class=\"rounded-full border border-slate-700 bg-slate-800 px-2 py-0.5 text-xs text-slate-400\">")
                        .append(resource != null && resource.persistent() ? "persistent" : "stateless").append("</span>\n");
                html.append("      </div>\n");
                html.append("      <p class=\"mt-2 text-xs text-slate-400\">")
                        .append(routeCount).append(routeCount == 1 ? " route" : " routes")
                        .append(" &middot; ")
                        .append(typeCount).append(typeCount == 1 ? " owned type" : " owned types")
                        .append("</p>\n");
                html.append("    </a>\n");
            }
            html.append("  </div>\n");
            html.append("</section>\n");
        }

        // Routes table
        html.append("<section class=\"mb-10\">\n");
        html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Routes</h2>\n");
        html.append(routesTable(inspection.routes(), inspection.routes(), true));
        html.append("</section>\n");

        // Types grid
        if (!inspection.types().isEmpty()) {
            html.append("<section>\n");
            html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Types</h2>\n");
            html.append("  <div class=\"grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3\">\n");
            for (Inspection.Shape shape : inspection.types()) {
                typeCard(html, shape);
            }
            html.append("  </div>\n");
            html.append("</section>\n");
        }
        return page("Overview", "overview", html.toString());
    }

    static String resourceDetail(Inspection inspection, Inspection.Resource resource) {
        var html = new StringBuilder(3072);
        breadcrumb(html, List.of(new Crumb("Overview", Program.WEB_PREFIX), new Crumb(resource.name(), null)));
        html.append("<section class=\"mb-8\">\n");
        html.append("  <div class=\"flex flex-wrap items-center gap-3\">\n");
        html.append("    <h1 class=\"text-2xl font-semibold tracking-tight text-white\">")
                .append(escape(resource.name())).append("</h1>\n");
        html.append("    <span class=\"rounded-full border border-slate-700 bg-slate-800 px-2.5 py-0.5 text-xs text-slate-300\">")
                .append(resource.persistent() ? "persistent" : "stateless").append("</span>\n");
        html.append("  </div>\n");
        html.append("  <p class=\"mt-1 text-sm text-slate-400\">Resource scope with ")
                .append(resource.routes().size()).append(resource.routes().size() == 1 ? " endpoint" : " endpoints")
                .append(".</p>\n");
        html.append("</section>\n");

        html.append("<section class=\"mb-10\">\n");
        html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Endpoints</h2>\n");
        html.append(routesTable(resource.routes(), inspection.routes(), false));
        html.append("</section>\n");

        // Owned + referenced types
        Set<String> seen = new LinkedHashSet<>();
        html.append("<section>\n");
        html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Owned &amp; Referenced Types</h2>\n");
        var displayed = new StringBuilder();
        for (Inspection.Shape shape : resource.types()) {
            seen.add(shape.name());
            typeCard(displayed, shape);
        }
        for (Inspection.Operation op : resource.routes()) {
            if (op.responseType() != null && seen.add(op.responseType())) {
                findType(inspection, op.responseType()).ifPresent(shape -> typeCard(displayed, shape));
            }
        }
        if (displayed.isEmpty()) {
            html.append("  <p class=\"rounded-xl border border-slate-800 bg-slate-900/50 p-5 text-sm text-slate-400\">No named types attached to this resource.</p>\n");
        } else {
            html.append("  <div class=\"grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3\">\n");
            html.append(displayed);
            html.append("  </div>\n");
        }
        html.append("</section>\n");
        return page("Resource: " + resource.name(), null, html.toString());
    }

    static String typeDetail(Inspection inspection, Inspection.Shape shape) {
        var html = new StringBuilder(2048);
        breadcrumb(html, List.of(new Crumb("Overview", Program.WEB_PREFIX), new Crumb("Types", Program.WEB_PREFIX), new Crumb(shape.name(), null)));
        html.append("<section class=\"mb-8\">\n");
        html.append("  <h1 class=\"text-2xl font-semibold tracking-tight text-white\">")
                .append(escape(shape.name())).append("</h1>\n");
        html.append("  <p class=\"mt-1 font-mono text-xs text-slate-400\">")
                .append(escape(formatLocation(shape.source()))).append("</p>\n");
        html.append("</section>\n");

        html.append("<section class=\"mb-10\">\n");
        html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Fields</h2>\n");
        html.append("  <div class=\"overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/70\">\n");
        html.append("    <table class=\"w-full text-left text-sm\">\n");
        html.append("      <thead class=\"border-b border-slate-800 bg-slate-900 text-xs uppercase tracking-wider text-slate-400\">\n");
        html.append("        <tr><th class=\"px-4 py-3\">Field</th><th class=\"px-4 py-3\">Type</th></tr>\n");
        html.append("      </thead>\n");
        html.append("      <tbody class=\"divide-y divide-slate-800/80\">\n");
        if (shape.fields().isEmpty()) {
            html.append("        <tr><td colspan=\"2\" class=\"px-4 py-4 text-slate-400\">No fields declared.</td></tr>\n");
        } else {
            for (var entry : shape.fields().entrySet()) {
                html.append("        <tr>\n");
                html.append("          <td class=\"px-4 py-3 font-mono text-slate-100\">").append(escape(entry.getKey())).append("</td>\n");
                html.append("          <td class=\"px-4 py-3 font-mono text-xs text-amber-300\">").append(escape(typeLabel(entry.getValue()))).append("</td>\n");
                html.append("        </tr>\n");
            }
        }
        html.append("      </tbody>\n");
        html.append("    </table>\n");
        html.append("  </div>\n");
        html.append("</section>\n");

        List<Inspection.Operation> producers = inspection.routes().stream()
                .filter(op -> shape.name().equals(op.responseType()))
                .toList();
        if (!producers.isEmpty()) {
            html.append("<section>\n");
            html.append("  <h2 class=\"mb-4 text-lg font-medium text-white\">Returned By</h2>\n");
            html.append(routesTable(producers, inspection.routes(), true));
            html.append("</section>\n");
        }
        return page("Type: " + shape.name(), null, html.toString());
    }

    static String routePage(Inspection inspection, int index, Inspection.Operation op, String resultFragment) {
        var html = new StringBuilder(4096);
        if (op.resource() != null) {
            breadcrumb(html, List.of(
                    new Crumb("Overview", Program.WEB_PREFIX),
                    new Crumb(op.resource(), resourceHref(op.resource())),
                    new Crumb(op.method() + " " + op.path(), null)));
        } else {
            breadcrumb(html, List.of(
                    new Crumb("Overview", Program.WEB_PREFIX),
                    new Crumb(op.method() + " " + op.path(), null)));
        }

        html.append("<section class=\"mb-6 rounded-xl border border-slate-800 bg-slate-900/70 p-6\">\n");
        html.append("  <div class=\"flex flex-wrap items-center gap-3\">\n");
        html.append(methodBadge(op.method()));
        html.append("    <h1 class=\"font-mono text-xl font-semibold text-white\">").append(escape(op.path())).append("</h1>\n");
        html.append("    <span class=\"rounded-full border border-slate-700 bg-slate-800 px-2.5 py-0.5 text-xs text-slate-300\">")
                .append(escape(op.access())).append("</span>\n");
        html.append("  </div>\n");
        html.append("  <div class=\"mt-3 flex flex-wrap gap-x-6 gap-y-1 text-xs text-slate-400\">\n");
        html.append("    <span>Source: <code class=\"font-mono text-slate-300\">")
                .append(escape(formatLocation(op.source()))).append("</code></span>\n");
        if (op.responseType() != null) {
            html.append("    <span>Returns: <a href=\"").append(typeHref(op.responseType()))
                    .append("\" class=\"font-mono text-amber-300 hover:underline\">")
                    .append(escape(op.responseType())).append("</a></span>\n");
        } else {
            html.append("    <span>Returns: <code class=\"font-mono text-slate-300\">JSON</code></span>\n");
        }
        html.append("  </div>\n");
        html.append("</section>\n");

        html.append("<div class=\"grid grid-cols-1 gap-6 lg:grid-cols-12\">\n");
        // Left column: interactive form
        html.append("  <section class=\"lg:col-span-6\">\n");
        html.append("    <div class=\"rounded-xl border border-slate-800 bg-slate-900/70 p-6\">\n");
        html.append("      <h2 class=\"text-base font-medium text-white\">Send Request</h2>\n");
        html.append("      <form method=\"post\" action=\"").append(Program.WEB_PREFIX).append("/routes/").append(index)
                .append("/run\" hx-post=\"").append(Program.WEB_PREFIX).append("/routes/").append(index)
                .append("/run\" hx-target=\"#result\" hx-swap=\"innerHTML\" class=\"mt-4 space-y-5\">\n");

        renderInputGroup(html, "Path Parameters", "PATH", op.inputs(), RequestBuilder.PATH_PREFIX);
        renderInputGroup(html, "Query Parameters", "QUERY", op.inputs(), RequestBuilder.QUERY_PREFIX);
        renderInputGroup(html, "Body Fields", "BODY", op.inputs(), RequestBuilder.BODY_PREFIX);

        boolean hasBody = op.inputs().stream().anyMatch(in -> "BODY".equals(in.source()));
        if (op.inputs().isEmpty()) {
            html.append("        <p class=\"rounded-lg border border-slate-800 bg-slate-950/60 p-3 text-sm text-slate-400\">This route takes no declared inputs.</p>\n");
        }
        if (hasBody) {
            html.append("        <details class=\"rounded-lg border border-slate-800 bg-slate-950/50 p-3\">\n");
            html.append("          <summary class=\"cursor-pointer text-xs font-medium text-slate-300\">Raw JSON override (optional)</summary>\n");
            html.append("          <p class=\"mt-2 text-xs text-slate-500\">When non-empty, this JSON payload is sent directly instead of the typed body fields above.</p>\n");
            html.append("          <textarea name=\"").append(RequestBuilder.RAW_JSON_FIELD)
                    .append("\" rows=\"4\" placeholder=\"{&quot;key&quot;: &quot;value&quot;}\" class=\"mt-2 w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-xs text-slate-100 placeholder-slate-600 focus:border-amber-500 focus:outline-none\"></textarea>\n");
            html.append("        </details>\n");
        }

        html.append("        <div class=\"flex items-center gap-3 pt-2\">\n");
        html.append("          <button type=\"submit\" class=\"inline-flex items-center rounded-lg bg-amber-500 px-4 py-2 text-sm font-semibold text-slate-950 transition hover:bg-amber-400 focus:outline-none focus:ring-2 focus:ring-amber-400/60\">Execute ")
                .append(escape(op.method())).append("</button>\n");
        html.append("          <span class=\"htmx-indicator text-xs text-slate-400\">Running...</span>\n");
        html.append("        </div>\n");
        html.append("      </form>\n");
        html.append("    </div>\n");

        if (op.responseType() != null) {
            findType(inspection, op.responseType()).ifPresent(shape -> {
                html.append("    <div class=\"mt-6 rounded-xl border border-slate-800 bg-slate-900/70 p-6\">\n");
                html.append("      <div class=\"flex items-center justify-between\">\n");
                html.append("        <h3 class=\"text-sm font-medium text-white\">Response Schema: ")
                        .append(escape(shape.name())).append("</h3>\n");
                html.append("        <a href=\"").append(typeHref(shape.name()))
                        .append("\" class=\"text-xs text-amber-300 hover:underline\">View type</a>\n");
                html.append("      </div>\n");
                html.append("      <dl class=\"mt-3 divide-y divide-slate-800/80 text-xs\">\n");
                shape.fields().forEach((name, type) -> {
                    html.append("        <div class=\"flex justify-between py-2\">\n");
                    html.append("          <dt class=\"font-mono text-slate-200\">").append(escape(name)).append("</dt>\n");
                    html.append("          <dd class=\"font-mono text-amber-300\">").append(escape(typeLabel(type))).append("</dd>\n");
                    html.append("        </div>\n");
                });
                html.append("      </dl>\n");
                html.append("    </div>\n");
            });
        }
        html.append("  </section>\n");

        // Right column: result panel
        html.append("  <section class=\"lg:col-span-6\">\n");
        html.append("    <div id=\"result\" class=\"rounded-xl border border-slate-800 bg-slate-900/70 p-6\">\n");
        if (resultFragment != null) {
            html.append(resultFragment);
        } else {
            html.append("      <h2 class=\"text-base font-medium text-white\">Response</h2>\n");
            html.append("      <p class=\"mt-2 text-sm text-slate-400\">Submit the form to evaluate this route directly through the Jingle interpreter.</p>\n");
        }
        html.append("    </div>\n");
        html.append("  </section>\n");
        html.append("</div>\n");
        return page(op.method() + " " + op.path(), null, html.toString());
    }

    static String runResultFragment(String method, String target, Program.Outcome outcome) {
        int status = outcome.response().status();
        var html = new StringBuilder(2048);
        html.append("<div class=\"space-y-5\">\n");
        html.append("  <div class=\"flex flex-wrap items-center justify-between gap-3\">\n");
        html.append("    <div class=\"flex flex-wrap items-center gap-2\">\n");
        html.append(statusBadge(status));
        html.append("      <span class=\"font-mono text-xs text-slate-300\">").append(escape(method))
                .append(" ").append(escape(target)).append("</span>\n");
        html.append("    </div>\n");
        html.append("  </div>\n");

        if (outcome.failure() != null) {
            html.append("  <div class=\"rounded-lg border border-rose-500/30 bg-rose-500/10 p-3 text-xs text-rose-200\">\n");
            html.append("    <span class=\"font-semibold\">Failure:</span> <code class=\"font-mono\">")
                    .append(escape(outcome.failure().code())).append("</code>");
            if (outcome.failure().field() != null) {
                html.append(" on field <code class=\"font-mono\">").append(escape(outcome.failure().field())).append("</code>");
            }
            html.append("\n  </div>\n");
        }

        Map<String, Object> body = outcome.response().body();
        html.append("  <div>\n");
        html.append("    <h3 class=\"mb-2 text-xs font-semibold uppercase tracking-wider text-slate-400\">Formatted Response</h3>\n");
        if (body.isEmpty()) {
            html.append("    <p class=\"rounded-lg border border-slate-800 bg-slate-950/60 p-3 text-sm text-slate-400\">")
                    .append(status == 204 ? "No content (204)." : "Empty JSON object ({}).").append("</p>\n");
        } else {
            html.append(renderValue(body, 0));
        }
        html.append("  </div>\n");

        html.append("  <div>\n");
        html.append("    <h3 class=\"mb-2 text-xs font-semibold uppercase tracking-wider text-slate-400\">Raw JSON</h3>\n");
        html.append("    <pre class=\"overflow-x-auto rounded-lg border border-slate-800 bg-slate-950 p-4 font-mono text-xs leading-relaxed text-emerald-300\"><code>")
                .append(escape(prettyJson(body))).append("</code></pre>\n");
        html.append("  </div>\n");
        html.append("</div>\n");
        return html.toString();
    }

    static String errorFragment(int status, String message, String target) {
        var html = new StringBuilder(512);
        html.append("<div class=\"space-y-4\">\n");
        html.append("  <div class=\"flex flex-wrap items-center gap-2\">\n");
        html.append(statusBadge(status));
        if (target != null && !target.isEmpty()) {
            html.append("    <span class=\"font-mono text-xs text-slate-400\">").append(escape(target)).append("</span>\n");
        }
        html.append("  </div>\n");
        html.append("  <div class=\"rounded-lg border border-rose-500/30 bg-rose-500/10 p-4 text-sm text-rose-200\">")
                .append(escape(message)).append("</div>\n");
        html.append("</div>\n");
        return html.toString();
    }

    static String errorPage(int status, String heading, String message) {
        var html = new StringBuilder(512);
        html.append("<section class=\"mx-auto max-w-xl rounded-xl border border-slate-800 bg-slate-900/70 p-8 text-center\">\n");
        html.append("  <div class=\"mb-4 flex justify-center\">").append(statusBadge(status)).append("</div>\n");
        html.append("  <h1 class=\"text-xl font-semibold text-white\">").append(escape(heading)).append("</h1>\n");
        html.append("  <p class=\"mt-2 text-sm text-slate-400\">").append(escape(message)).append("</p>\n");
        html.append("  <a href=\"").append(Program.WEB_PREFIX)
                .append("\" class=\"mt-6 inline-flex items-center rounded-lg bg-slate-800 px-4 py-2 text-sm font-medium text-white hover:bg-slate-700\">Back to overview</a>\n");
        html.append("</section>\n");
        return page(status + " " + heading, null, html.toString());
    }

    private static void renderInputGroup(StringBuilder html, String heading, String source,
                                         List<Inspection.Input> inputs, String prefix) {
        List<Inspection.Input> group = inputs.stream().filter(in -> source.equals(in.source())).toList();
        if (group.isEmpty()) return;
        html.append("        <fieldset class=\"space-y-3\">\n");
        html.append("          <legend class=\"text-xs font-semibold uppercase tracking-wider text-slate-400\">")
                .append(escape(heading)).append("</legend>\n");
        for (Inspection.Input input : group) {
            String fieldName = prefix + input.name();
            String fieldId = "f-" + source.toLowerCase() + "-" + input.name();
            html.append("          <div>\n");
            html.append("            <label for=\"").append(escape(fieldId))
                    .append("\" class=\"mb-1 flex items-center justify-between text-xs\">\n");
            html.append("              <span class=\"font-mono font-medium text-slate-200\">")
                    .append(escape(input.name())).append("</span>\n");
            html.append("              <span class=\"font-mono text-slate-500\">")
                    .append(escape(typeLabel(input.type()))).append("</span>\n");
            html.append("            </label>\n");
            if (RequestBuilder.BOOLEAN.equals(input.type())) {
                html.append("            <select id=\"").append(escape(fieldId)).append("\" name=\"")
                        .append(escape(fieldName))
                        .append("\" class=\"w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-100 focus:border-amber-500 focus:outline-none\">\n");
                html.append("              <option value=\"\">— choose —</option>\n");
                html.append("              <option value=\"true\">true</option>\n");
                html.append("              <option value=\"false\">false</option>\n");
                html.append("            </select>\n");
            } else if (RequestBuilder.INTEGER.equals(input.type())) {
                html.append("            <input id=\"").append(escape(fieldId)).append("\" name=\"")
                        .append(escape(fieldName))
                        .append("\" type=\"number\" step=\"1\" class=\"w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-sm text-slate-100 placeholder-slate-600 focus:border-amber-500 focus:outline-none\">\n");
            } else if (RequestBuilder.TEXT.equals(input.type())) {
                html.append("            <input id=\"").append(escape(fieldId)).append("\" name=\"")
                        .append(escape(fieldName))
                        .append("\" type=\"text\" class=\"w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-100 placeholder-slate-600 focus:border-amber-500 focus:outline-none\">\n");
            } else {
                html.append("            <textarea id=\"").append(escape(fieldId)).append("\" name=\"")
                        .append(escape(fieldName))
                        .append("\" rows=\"3\" placeholder=\"JSON value\" class=\"w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-xs text-slate-100 placeholder-slate-600 focus:border-amber-500 focus:outline-none\"></textarea>\n");
            }
            html.append("          </div>\n");
        }
        html.append("        </fieldset>\n");
    }

    private static String renderValue(Object value, int depth) {
        if (depth > 8) {
            return "<span class=\"font-mono text-xs text-slate-300\">" + escape(String.valueOf(value)) + "</span>";
        }
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                return "<span class=\"font-mono text-xs text-slate-500\">{}</span>";
            }
            var html = new StringBuilder();
            html.append("<div class=\"overflow-x-auto rounded-lg border border-slate-800 bg-slate-950/60\">");
            html.append("<table class=\"w-full text-left text-xs\"><tbody class=\"divide-y divide-slate-800/80\">");
            for (var entry : map.entrySet()) {
                html.append("<tr>");
                html.append("<th class=\"whitespace-nowrap px-3 py-2 align-top font-mono font-medium text-slate-400\">")
                        .append(escape(String.valueOf(entry.getKey()))).append("</th>");
                html.append("<td class=\"px-3 py-2 text-slate-100\">")
                        .append(renderValue(entry.getValue(), depth + 1)).append("</td>");
                html.append("</tr>");
            }
            html.append("</tbody></table></div>");
            return html.toString();
        }
        if (value instanceof Collection<?> items) {
            if (items.isEmpty()) {
                return "<span class=\"font-mono text-xs text-slate-500\">[]</span>";
            }
            var html = new StringBuilder("<ul class=\"space-y-1.5\">");
            for (Object item : items) {
                html.append("<li class=\"rounded border border-slate-800/80 bg-slate-900/60 px-2.5 py-1.5\">")
                        .append(renderValue(item, depth + 1)).append("</li>");
            }
            html.append("</ul>");
            return html.toString();
        }
        if (value instanceof Boolean b) {
            return "<span class=\"rounded bg-sky-500/15 px-1.5 py-0.5 font-mono text-xs text-sky-300\">"
                    + b + "</span>";
        }
        if (value instanceof Number n) {
            return "<span class=\"font-mono text-xs text-violet-300\">" + escape(n.toString()) + "</span>";
        }
        if (value == null) {
            return "<span class=\"font-mono text-xs italic text-slate-500\">null</span>";
        }
        return "<span class=\"break-words text-xs text-slate-100\">" + escape(value.toString()) + "</span>";
    }

    private static String routesTable(List<Inspection.Operation> subset, List<Inspection.Operation> all, boolean showResource) {
        var html = new StringBuilder(2048);
        html.append("  <div class=\"overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/70\">\n");
        html.append("    <table class=\"w-full text-left text-sm\">\n");
        html.append("      <thead class=\"border-b border-slate-800 bg-slate-900 text-xs uppercase tracking-wider text-slate-400\">\n");
        html.append("        <tr><th class=\"px-4 py-3\">Method</th><th class=\"px-4 py-3\">Path</th>");
        if (showResource) html.append("<th class=\"px-4 py-3\">Resource</th>");
        html.append("<th class=\"px-4 py-3\">Returns</th><th class=\"px-4 py-3 text-right\">Action</th></tr>\n");
        html.append("      </thead>\n");
        html.append("      <tbody class=\"divide-y divide-slate-800/80\">\n");
        if (subset.isEmpty()) {
            int cols = showResource ? 5 : 4;
            html.append("        <tr><td colspan=\"").append(cols).append("\" class=\"px-4 py-4 text-slate-400\">No routes declared.</td></tr>\n");
        } else {
            for (Inspection.Operation op : subset) {
                int index = all.indexOf(op);
                html.append("        <tr class=\"hover:bg-slate-800/40\">\n");
                html.append("          <td class=\"whitespace-nowrap px-4 py-3\">").append(methodBadge(op.method())).append("</td>\n");
                html.append("          <td class=\"px-4 py-3 font-mono text-xs text-slate-100\">")
                        .append("<a href=\"").append(routeHref(index)).append("\" class=\"hover:text-amber-300\">")
                        .append(escape(op.path())).append("</a></td>\n");
                if (showResource) {
                    html.append("          <td class=\"px-4 py-3 text-xs\">");
                    if (op.resource() != null) {
                        html.append("<a href=\"").append(resourceHref(op.resource()))
                                .append("\" class=\"text-slate-300 hover:text-amber-300 hover:underline\">")
                                .append(escape(op.resource())).append("</a>");
                    } else {
                        html.append("<span class=\"text-slate-500\">&mdash;</span>");
                    }
                    html.append("</td>\n");
                }
                html.append("          <td class=\"px-4 py-3 font-mono text-xs\">");
                if (op.responseType() != null) {
                    html.append("<a href=\"").append(typeHref(op.responseType()))
                            .append("\" class=\"text-amber-300 hover:underline\">")
                            .append(escape(op.responseType())).append("</a>");
                } else {
                    html.append("<span class=\"text-slate-400\">JSON</span>");
                }
                html.append("</td>\n");
                html.append("          <td class=\"whitespace-nowrap px-4 py-3 text-right\">")
                        .append("<a href=\"").append(routeHref(index))
                        .append("\" class=\"inline-flex items-center rounded-md border border-slate-700 bg-slate-800 px-2.5 py-1 text-xs font-medium text-slate-200 hover:border-amber-500/60 hover:text-amber-300\">Try</a></td>\n");
                html.append("        </tr>\n");
            }
        }
        html.append("      </tbody>\n");
        html.append("    </table>\n");
        html.append("  </div>\n");
        return html.toString();
    }

    private static void statCard(StringBuilder html, String label, String value, String note) {
        html.append("    <div class=\"rounded-xl border border-slate-800 bg-slate-900/70 p-5\">\n");
        html.append("      <div class=\"text-xs font-medium uppercase tracking-wider text-slate-400\">").append(escape(label)).append("</div>\n");
        html.append("      <div class=\"mt-2 text-3xl font-semibold text-white\">").append(escape(value)).append("</div>\n");
        html.append("      <div class=\"mt-1 text-xs text-slate-500\">").append(escape(note)).append("</div>\n");
        html.append("    </div>\n");
    }

    private static void typeCard(StringBuilder html, Inspection.Shape shape) {
        html.append("    <a href=\"").append(typeHref(shape.name()))
                .append("\" class=\"group block rounded-xl border border-slate-800 bg-slate-900/70 p-5 transition hover:border-amber-500/50 hover:bg-slate-900\">\n");
        html.append("      <div class=\"flex items-center justify-between\">\n");
        html.append("        <span class=\"font-mono text-sm font-semibold text-amber-300 group-hover:text-amber-200\">")
                .append(escape(shape.name())).append("</span>\n");
        html.append("        <span class=\"text-xs text-slate-500\">")
                .append(shape.fields().size()).append(shape.fields().size() == 1 ? " field" : " fields")
                .append("</span>\n");
        html.append("      </div>\n");
        html.append("      <div class=\"mt-3 space-y-1\">\n");
        int count = 0;
        for (var entry : shape.fields().entrySet()) {
            if (count++ >= 4) {
                html.append("        <div class=\"text-xs text-slate-500\">&hellip;</div>\n");
                break;
            }
            html.append("        <div class=\"flex justify-between gap-2 font-mono text-xs\">\n");
            html.append("          <span class=\"truncate text-slate-300\">").append(escape(entry.getKey())).append("</span>\n");
            html.append("          <span class=\"truncate text-slate-500\">").append(escape(typeLabel(entry.getValue()))).append("</span>\n");
            html.append("        </div>\n");
        }
        html.append("      </div>\n");
        html.append("    </a>\n");
    }

    private record Crumb(String label, String href) {}

    private static void breadcrumb(StringBuilder html, List<Crumb> crumbs) {
        html.append("<nav class=\"mb-4 flex flex-wrap items-center gap-2 text-xs text-slate-400\" aria-label=\"Breadcrumb\">\n");
        for (int i = 0; i < crumbs.size(); i++) {
            Crumb c = crumbs.get(i);
            if (i > 0) html.append("  <span class=\"text-slate-600\">/</span>\n");
            if (c.href() != null) {
                html.append("  <a href=\"").append(escape(c.href())).append("\" class=\"hover:text-amber-300\">")
                        .append(escape(c.label())).append("</a>\n");
            } else {
                html.append("  <span class=\"font-mono text-slate-200\">").append(escape(c.label())).append("</span>\n");
            }
        }
        html.append("</nav>\n");
    }

    private static String methodBadge(String method) {
        String colors = switch (method) {
            case "GET" -> "border-emerald-500/30 bg-emerald-500/15 text-emerald-300";
            case "POST" -> "border-sky-500/30 bg-sky-500/15 text-sky-300";
            case "PUT" -> "border-amber-500/30 bg-amber-500/15 text-amber-300";
            case "PATCH" -> "border-violet-500/30 bg-violet-500/15 text-violet-300";
            case "DELETE" -> "border-rose-500/30 bg-rose-500/15 text-rose-300";
            default -> "border-slate-700 bg-slate-800 text-slate-300";
        };
        return "<span class=\"inline-flex items-center rounded border px-2 py-0.5 font-mono text-xs font-semibold "
                + colors + "\">" + escape(method) + "</span>";
    }

    private static String statusBadge(int status) {
        String colors = status >= 200 && status < 300
                ? "border-emerald-500/30 bg-emerald-500/15 text-emerald-300"
                : status >= 400 && status < 500
                ? "border-amber-500/30 bg-amber-500/15 text-amber-300"
                : "border-rose-500/30 bg-rose-500/15 text-rose-300";
        return "<span class=\"inline-flex items-center rounded-md border px-2.5 py-0.5 font-mono text-xs font-semibold "
                + colors + "\">HTTP " + status + "</span>";
    }

    private static String prettyJson(Map<String, Object> body) {
        try {
            return PRETTY_JSON.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    /** Shows a type the way it is written in Jingle source. */
    private static String typeLabel(String type) {
        return switch (type) {
            case RequestBuilder.TEXT -> "Text";
            case RequestBuilder.INTEGER -> "Integer";
            case RequestBuilder.BOOLEAN -> "Boolean";
            default -> type;
        };
    }

    private static java.util.Optional<Inspection.Shape> findType(Inspection inspection, String name) {
        return inspection.types().stream().filter(t -> t.name().equals(name)).findFirst();
    }

    private static String resourceHref(String name) {
        return Program.WEB_PREFIX + "/resources/" + FormDecoder.encodePathSegment(name);
    }

    private static String typeHref(String name) {
        return Program.WEB_PREFIX + "/types/" + FormDecoder.encodePathSegment(name);
    }

    private static String routeHref(int index) {
        return Program.WEB_PREFIX + "/routes/" + index;
    }

    private static String formatLocation(Inspection.Location location) {
        if (location == null) return "unknown";
        String file = location.file() == null || location.file().isEmpty() ? "<inline>" : location.file();
        return file + ":" + location.line() + ":" + location.column();
    }
}
