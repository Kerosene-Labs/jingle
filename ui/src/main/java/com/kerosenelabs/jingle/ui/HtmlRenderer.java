package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Writes the console's HTML. Every name and value passes through {@link #escape(String)}. Pages contain no inline
 * scripts, styles or event handlers, which the Content-Security-Policy would block.
 */
final class HtmlRenderer {
    private static final String HTMX_CONFIG = "{\"allowEval\":false,\"selfRequestsOnly\":true,"
            + "\"includeIndicatorStyles\":false,\"responseHandling\":[{\"code\":\".*\",\"swap\":true}]}";
    private static final String FIELD = "block w-full rounded border bg-page px-3 py-2.5 text-ink";

    private final Console console;

    HtmlRenderer(Console console) {
        this.console = console;
    }

    static String escape(String value) {
        if (value == null) return "";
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

    String home() {
        if (console.sections().isEmpty()) {
            return page(console.name(), null, "<h1 class=\"text-4xl font-bold\">There's nothing to do here yet</h1>\n");
        }
        var html = new StringBuilder("<h1 class=\"text-4xl font-bold\">What would you like to do?</h1>\n");
        html.append("<ul class=\"mt-8 divide-y divide-line border-y border-line\">\n");
        for (var section : console.sections()) {
            html.append("<li class=\"grid gap-x-8 gap-y-2 py-5 sm:grid-cols-3\">")
                    .append(link(section.href(), section.label(), "text-xl font-bold text-brand hover:underline"))
                    .append("<ul class=\"flex flex-wrap gap-x-6 gap-y-2 sm:col-span-2\">");
            for (var action : section.actions()) {
                html.append("<li>").append(link(action.href(section), action.label(), "text-ink underline hover:text-brand"))
                        .append("</li>");
            }
            html.append("</ul></li>\n");
        }
        return page(console.name(), null, html.append("</ul>\n").toString());
    }

    /** The whole page for one action. The panel is what a submitted form replaces. */
    String action(Console.Section section, Console.Action action, String panel) {
        var html = new StringBuilder("<h1 class=\"text-4xl font-bold\">").append(escape(section.label())).append("</h1>\n");
        if (section.actions().size() > 1) {
            html.append("<nav aria-label=\"").append(escape(section.label()))
                    .append("\" class=\"mt-5 flex flex-wrap gap-x-6 gap-y-1 border-b border-line\">\n");
            for (var other : section.actions()) {
                html.append(tab(other.href(section), other.label(), other == action,
                        "border-brand font-bold text-brand", "border-transparent text-soft hover:text-ink"));
            }
            html.append("</nav>\n");
        }
        return page(action.label() + " | " + console.name(), section, html.append(panel).toString());
    }

    String content(Program.Outcome outcome, Console.Action action) {
        return panel("<h2 class=\"sr-only\">" + escape(action.label()) + "</h2>" + outcome(outcome, action));
    }

    String form(Console.Section section, Console.Action action, Map<String, String> values,
                Map<String, String> errors, String outcome) {
        String href = escape(action.href(section));
        var html = new StringBuilder("<div class=\"grid gap-10 lg:grid-cols-2\">\n<form method=\"post\" action=\"").append(href)
                .append("\" hx-post=\"").append(href).append("\" hx-target=\"#action\" hx-swap=\"outerHTML\"")
                .append(" hx-disabled-elt=\"find button\"");
        if (action.delete()) {
            html.append(" hx-confirm=\"Delete this ").append(escape(action.noun())).append("?\"");
        }
        html.append(" class=\"max-w-md space-y-6\" novalidate>\n<h2 class=\"text-2xl font-bold\">")
                .append(escape(action.label())).append("</h2>\n");
        boolean focus = true;
        for (var input : action.operation().inputs()) {
            String error = errors.get(input.name());
            html.append(field(action, input, values.getOrDefault(input.name(), ""), error, focus && error != null));
            if (error != null) focus = false;
        }
        html.append("<div class=\"flex items-center gap-4\"><button type=\"submit\" class=\"cursor-pointer rounded px-5 py-2.5 font-bold disabled:opacity-60 ")
                .append(action.delete() ? "bg-bad text-on-bad" : "bg-brand text-on-brand").append("\">")
                .append(escape(action.label())).append("</button>")
                .append("<span class=\"htmx-indicator text-soft\">Working…</span></div>\n</form>\n");
        if (outcome != null) html.append("<div role=\"status\" class=\"order-first lg:order-none\">").append(outcome).append("</div>\n");
        return panel(html.append("</div>\n").toString());
    }

    String message(String heading, String detail) {
        return page(heading, null, "<h1 class=\"text-4xl font-bold\">" + escape(heading) + "</h1>\n<p class=\"mt-4 text-soft\">"
                + escape(detail) + "</p>\n<p class=\"mt-6\">"
                + link(Program.WEB_PREFIX, "Go to the start page", "text-brand underline") + "</p>\n");
    }

    /** A problem with no form to return to, as the replacement for the panel of an open page. */
    static String problemPanel(String heading, String detail) {
        return panel(problem(heading, detail, ""));
    }

    static String problem(String heading, String detail, String extra) {
        return "<div role=\"alert\" class=\"rounded bg-bad-panel p-6\"><p class=\"text-xl font-bold text-bad\">" + escape(heading)
                + "</p>" + (detail == null ? "" : "<p class=\"mt-2\">" + escape(detail) + "</p>") + extra + "</div>\n";
    }

    static String outcome(Program.Outcome outcome, Console.Action action) {
        int status = outcome.response().status();
        Map<String, Object> body = outcome.response().body();
        if (status >= 400) return refusal(status, outcome.failure() != null, body, action);
        String heading = action.done() == null ? "" : "<p class=\"text-xl font-bold text-brand\">" + escape(action.done()) + "</p>";
        if (body.isEmpty()) {
            return heading.isEmpty() ? "<p class=\"text-soft\">There's nothing to show.</p>\n"
                    : "<div class=\"rounded bg-panel p-6\">" + heading + "</div>\n";
        }
        return "<div class=\"overflow-x-auto rounded bg-panel p-6\">" + heading
                + (heading.isEmpty() ? "" : "<div class=\"mt-4\">") + body(body) + (heading.isEmpty() ? "" : "</div>") + "</div>\n";
    }

    private static String refusal(int status, boolean runtime, Map<String, Object> body, Console.Action action) {
        String noun = action.noun() == null ? "that" : "that " + action.noun();
        String heading = switch (status) {
            case 404 -> "We couldn't find " + noun;
            case 409 -> "This clashes with something already there";
            case 413 -> "That's too much to send at once";
            case 500 -> "Something went wrong on our side";
            default -> "That didn't work";
        };
        // Runtime codes are for API callers. The app's own message is for this person.
        if (runtime) {
            return problem(heading, status == 500 ? "Nothing you entered caused this. Try again in a moment."
                    : "Check what you entered and try again.", "");
        }
        String detail = null;
        var rest = new java.util.LinkedHashMap<>(body);
        for (String key : List.of("error", "message")) {
            if (detail == null && rest.get(key) instanceof String text) {
                detail = text;
                rest.remove(key);
            }
        }
        if (detail == null && rest.isEmpty()) detail = "Check what you entered and try again.";
        return problem(heading, detail, rest.isEmpty() ? "" : "<div class=\"mt-4\">" + body(rest) + "</div>");
    }

    /** A response with one list is that list. Its key would only repeat the section name. */
    private static String body(Map<String, Object> body) {
        if (body.size() == 1 && body.values().iterator().next() instanceof Collection<?> items) return list(items);
        return details(body);
    }

    private static String value(Object value) {
        if (value instanceof Map<?, ?> map) return map.isEmpty() ? none() : details(map);
        if (value instanceof Collection<?> items) return list(items);
        if (value instanceof Boolean flag) return flag ? "Yes" : "No";
        if (value == null || value.toString().isEmpty()) return none();
        return "<span class=\"whitespace-pre-wrap wrap-anywhere\">" + escape(value.toString()) + "</span>";
    }

    private static String none() {
        return "<span class=\"text-soft\">None</span>";
    }

    private static String details(Map<?, ?> map) {
        var html = new StringBuilder("<dl class=\"space-y-3\">");
        map.forEach((key, value) -> html.append("<div class=\"grid gap-x-6 sm:grid-cols-3\"><dt class=\"text-soft\">")
                .append(escape(Wording.label(String.valueOf(key)))).append("</dt><dd class=\"sm:col-span-2\">")
                .append(value(value)).append("</dd></div>"));
        return html.append("</dl>").toString();
    }

    private static String list(Collection<?> items) {
        if (items.isEmpty()) return "<p class=\"text-soft\">Nothing here yet.</p>";
        if (items.stream().allMatch(item -> item instanceof Map<?, ?> map && !map.isEmpty())) return table(items);
        var html = new StringBuilder("<ul class=\"divide-y divide-line\">");
        items.forEach(item -> html.append("<li class=\"py-2 first:pt-0 last:pb-0\">").append(value(item)).append("</li>"));
        return html.append("</ul>").toString();
    }

    private static String table(Collection<?> rows) {
        var columns = new LinkedHashSet<Object>();
        rows.forEach(row -> columns.addAll(((Map<?, ?>) row).keySet()));
        var html = new StringBuilder("<table class=\"w-full text-left\"><thead><tr class=\"border-b border-edge\">");
        for (var column : columns) {
            html.append("<th scope=\"col\" class=\"py-2 pr-6 font-bold\">")
                    .append(escape(Wording.label(String.valueOf(column)))).append("</th>");
        }
        html.append("</tr></thead><tbody class=\"divide-y divide-line\">");
        for (var item : rows) {
            html.append("<tr>");
            for (var column : columns) {
                html.append("<td class=\"py-2 pr-6 align-top tabular-nums\">").append(value(((Map<?, ?>) item).get(column))).append("</td>");
            }
            html.append("</tr>");
        }
        return html.append("</tbody></table>").toString();
    }

    private static String field(Console.Action action, Inspection.Input input, String value, String error, boolean focus) {
        String id = "in-" + input.name();
        String label = input.name().equals("id") && action.noun() != null
                ? Wording.sentence(action.noun()) + " ID" : Wording.label(input.name());
        String hint = RequestBuilder.lineType(input.type()) != null ? "Put each one on its own line."
                : structured(input.type()) ? "Write this as JSON." : null;
        String described = (hint == null ? "" : id + "-hint") + (error == null ? "" : (hint == null ? "" : " ") + id + "-error");
        String attributes = " name=\"" + escape(RequestBuilder.PREFIX + input.name()) + "\""
                + (described.isEmpty() ? "" : " aria-describedby=\"" + escape(described) + "\"")
                + (error == null ? "" : " aria-invalid=\"true\"");
        String notes = (hint == null ? "" : "<p id=\"" + escape(id) + "-hint\" class=\"mb-1.5 text-soft\">" + hint + "</p>")
                + (error == null ? "" : "<p id=\"" + escape(id) + "-error\" class=\"mb-1.5 font-bold text-bad\">" + escape(error) + "</p>");
        if (input.type().equals(RequestBuilder.BOOLEAN)) {
            return "<fieldset><legend class=\"mb-1.5 font-bold\">" + escape(label) + "</legend>" + notes
                    + "<div class=\"flex gap-6\">" + choice(attributes, "true", "Yes", value, focus)
                    + choice(attributes, "false", "No", value, false) + "</div></fieldset>\n";
        }
        String control = attributes + " id=\"" + escape(id) + "\"" + (focus ? " autofocus" : "") + " class=\"" + FIELD
                + (error == null ? " border-edge" : " border-bad") + "\"";
        boolean lines = RequestBuilder.lineType(input.type()) != null || structured(input.type());
        // A browser drops the first line break inside a textarea, so write one for it to drop.
        String element = lines ? "<textarea rows=\"4\"" + control + ">\n" + escape(value) + "</textarea>"
                : "<input type=\"text\" autocomplete=\"off\"" + (input.type().equals(RequestBuilder.INTEGER) ? " inputmode=\"numeric\"" : "")
                + " value=\"" + escape(value) + "\"" + control + ">";
        return "<div><label for=\"" + escape(id) + "\" class=\"mb-1.5 block font-bold\">" + escape(label) + "</label>"
                + notes + element + "</div>\n";
    }

    private static String choice(String attributes, String value, String label, String current, boolean focus) {
        return "<label class=\"flex items-center gap-2 py-1.5\"><input type=\"radio\" value=\"" + value + "\"" + attributes
                + (value.equals(current) ? " checked" : "") + (focus ? " autofocus" : "")
                + " class=\"size-5 accent-brand\">" + label + "</label>";
    }

    private static boolean structured(String type) {
        return RequestBuilder.lineType(type) == null && !type.equals(RequestBuilder.TEXT)
                && !type.equals(RequestBuilder.INTEGER) && !type.equals(RequestBuilder.BOOLEAN);
    }

    private static String panel(String content) {
        return "<div id=\"action\" class=\"mt-8\">" + content + "</div>\n";
    }

    private static String link(String href, String label, String classes) {
        return "<a href=\"" + escape(href) + "\" class=\"" + classes + "\">" + escape(label) + "</a>";
    }

    private static String tab(String href, String label, boolean current, String on, String off) {
        return "<a href=\"" + escape(href) + "\"" + (current ? " aria-current=\"page\"" : "") + " class=\"border-b-4 py-2 "
                + (current ? on : off) + "\">" + escape(label) + "</a>\n";
    }

    private static final String LOGO_SVG = "<svg width=\"30\" height=\"30\" viewBox=\"0 0 64 64\" aria-hidden=\"true\" focusable=\"false\">"
            + "<rect width=\"64\" height=\"64\" rx=\"16\" fill=\"#28067e\" stroke=\"#ffaa00\" stroke-opacity=\"0.35\" stroke-width=\"2\"/>"
            + "<path d=\"M33 17h14v24c0 9-6.5 14-15.5 14S16 50 16 42h8.5c0 3.5 2.7 6 7 6 4.2 0 7-2.5 7-7V25H33z\" fill=\"#ffaa00\"/>"
            + "<path d=\"M24 23c-4 0-6.5 3-6.5 6.8v3.4L15 36.2c-.6.7-.1 1.8.8 1.8h16.4c.9 0 1.4-1.1.8-1.8l-2.5-3v-3.4c0-3.8-2.5-6.8-6.5-6.8z\" fill=\"#ffaa00\"/>"
            + "<circle cx=\"24\" cy=\"21.5\" r=\"2\" fill=\"#ffaa00\"/>"
            + "<circle cx=\"24\" cy=\"40.5\" r=\"2.6\" fill=\"#ffaa00\"/>"
            + "<path d=\"M13 24c0-4 3-7.5 7-8.5\" fill=\"none\" stroke=\"#ffaa00\" stroke-width=\"2.6\" stroke-linecap=\"round\"/>"
            + "<path d=\"M9 24c0-6.2 4.6-11.2 10.6-12.5\" fill=\"none\" stroke=\"#ffaa00\" stroke-width=\"2.4\" stroke-linecap=\"round\" opacity=\"0.8\"/>"
            + "</svg>";

    private String page(String title, Console.Section current, String content) {
        var sections = new StringBuilder();
        for (var section : console.sections()) {
            sections.append(tab(section.href(), section.label(), section == current,
                    "border-mark font-bold", "border-transparent hover:border-on-band"));
        }
        return "<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
                + "<meta name=\"htmx-config\" content='" + HTMX_CONFIG + "'>\n"
                + "<title>" + escape(title) + "</title>\n"
                + "<link rel=\"stylesheet\" href=\"" + Program.WEB_PREFIX + "/_assets/styles.css?v=" + WebUi.ASSET_VERSION + "\">\n"
                + "<script src=\"" + Program.WEB_PREFIX + "/_assets/htmx.min.js?v=" + WebUi.ASSET_VERSION + "\" defer></script>\n</head>\n"
                + "<body class=\"min-h-screen bg-page font-sans text-lg text-ink\">\n"
                + "<header class=\"bg-band text-on-band\"><div class=\"mx-auto flex max-w-5xl flex-wrap items-center gap-x-10 gap-y-1 px-5 pt-3\">\n"
                + "<a href=\"" + escape(Program.WEB_PREFIX) + "\" class=\"jingle-brand border-b-4 border-transparent py-2 text-2xl font-bold\">"
                + LOGO_SVG + "<span>" + escape(console.name()) + "</span></a>"
                + "\n<nav aria-label=\"Main\" class=\"flex flex-wrap gap-x-6\">\n" + sections + "</nav>\n</div></header>\n"
                + "<main class=\"mx-auto max-w-5xl px-5 py-10\">\n" + content + "</main>\n"
                + "<footer class=\"jingle-footer\"><div class=\"mx-auto max-w-5xl px-5\">"
                + "<span class=\"jingle-dot\" aria-hidden=\"true\"></span> Powered by <strong>Jingle</strong>"
                + "</div></footer>\n</body>\n</html>\n";
    }
}
