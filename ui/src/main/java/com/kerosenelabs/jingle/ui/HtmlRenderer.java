package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ScalarType;
import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.loader.ClasspathLoader;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Renders the console's HTML using Pebble templates under
 * {@code com/kerosenelabs/jingle/ui/templates/}. Auto-escaping is enabled by default and
 * pages contain no inline scripts, styles, or event handlers, satisfying the strict CSP.
 */
final class HtmlRenderer {
    private static final String HTMX_CONFIG = "{\"allowEval\":false,\"selfRequestsOnly\":true,"
            + "\"includeIndicatorStyles\":false,\"responseHandling\":[{\"code\":\".*\",\"swap\":true}]}";

    private static final PebbleEngine PEBBLE = buildEngine();

    private final Console console;

    HtmlRenderer(Console console) {
        this.console = console;
    }

    private static PebbleEngine buildEngine() {
        var loader = new ClasspathLoader(HtmlRenderer.class.getClassLoader());
        loader.setPrefix("com/kerosenelabs/jingle/ui/templates/");
        return new PebbleEngine.Builder()
                .loader(loader)
                .autoEscaping(true)
                .strictVariables(false)
                .build();
    }

    String home() {
        return render("home.peb", baseModel(console.name(), null));
    }

    /** The whole page for one action. The panel is what a submitted form replaces. */
    String action(Console.Section section, Console.Action action, String panel) {
        var model = baseModel(action.label() + " | " + console.name(), section);
        model.put("sectionLabel", section.label());
        model.put("tabs", section.actions().stream()
                .map(other -> Map.<String, Object>of(
                        "href", other.href(section),
                        "label", other.label(),
                        "current", other == action))
                .toList());
        model.put("panel", panel);
        return render("action.peb", model);
    }

    String content(Program.Outcome outcome, Console.Action action) {
        var model = new HashMap<String, Object>();
        model.put("actionLabel", action.label());
        model.put("outcome", outcome(outcome, action));
        return render("content.peb", model);
    }

    String form(Console.Section section, Console.Action action, Map<String, String> values,
                Map<String, String> errors, String outcome) {
        var fields = new ArrayList<Map<String, Object>>();
        boolean focus = true;
        for (var input : action.operation().inputs()) {
            String type = input.type();
            String error = errors.get(input.name());
            String id = "in-" + input.name();
            String label = input.name().equals("id") && action.noun() != null
                    ? Wording.sentence(action.noun()) + " ID" : Wording.label(input.name());
            String hint = RequestBuilder.lineType(type) != null ? "Put each one on its own line."
                    : structured(type) ? "Write this as JSON." : null;
            String described = (hint == null ? "" : id + "-hint")
                    + (error == null ? "" : (hint == null ? "" : " ") + id + "-error");
            var scalar = ScalarType.parse(type);
            String inputType = scalar.map(s -> switch (s) {
                case EMAIL -> "email";
                case URL -> "url";
                case TEXT, INTEGER, BOOLEAN, TIMESTAMP, DECIMAL -> "text";
            }).orElse("text");
            String inputMode = scalar.map(s -> switch (s) {
                case INTEGER -> "numeric";
                case DECIMAL -> "decimal";
                case TEXT, BOOLEAN, EMAIL, URL, TIMESTAMP -> null;
            }).orElse(null);
            String placeholder = scalar.map(s -> switch (s) {
                case EMAIL -> "name@example.com";
                case URL -> "https://example.com";
                case TIMESTAMP -> "2026-12-20T12:00:00Z";
                case DECIMAL -> "0.00";
                case TEXT, INTEGER, BOOLEAN -> null;
            }).orElse(null);
            var field = new HashMap<String, Object>();
            field.put("id", id);
            field.put("name", RequestBuilder.PREFIX + input.name());
            field.put("label", label);
            field.put("value", values.getOrDefault(input.name(), ""));
            field.put("hint", hint);
            field.put("error", error);
            field.put("describedBy", described);
            field.put("isBoolean", type.equals(RequestBuilder.BOOLEAN));
            field.put("multiline", RequestBuilder.lineType(type) != null || structured(type));
            field.put("inputType", inputType);
            field.put("inputMode", inputMode);
            field.put("placeholder", placeholder);
            field.put("focus", focus && error != null);
            fields.add(field);
            if (error != null) focus = false;
        }
        var model = new HashMap<String, Object>();
        model.put("actionHref", action.href(section));
        model.put("actionLabel", action.label());
        model.put("isDelete", action.delete());
        model.put("noun", action.noun());
        model.put("fields", fields);
        model.put("outcome", outcome);
        return render("form.peb", model);
    }

    String message(String heading, String detail) {
        var model = baseModel(heading, null);
        model.put("heading", heading);
        model.put("detail", detail);
        return render("message.peb", model);
    }

    /** A problem with no form to return to, as the replacement for the panel of an open page. */
    static String problemPanel(String heading, String detail) {
        var model = new HashMap<String, Object>();
        model.put("problem", problem(heading, detail, ""));
        return render("problem_panel.peb", model);
    }

    static String problem(String heading, String detail, String extra) {
        var model = new HashMap<String, Object>();
        model.put("heading", heading);
        model.put("detail", detail);
        model.put("extra", extra == null ? "" : extra);
        return render("problem.peb", model);
    }

    static String outcome(Program.Outcome outcome, Console.Action action) {
        int status = outcome.response().status();
        Map<String, Object> body = outcome.response().body();
        if (status >= 400) return refusal(status, outcome.failure() != null, body, action);
        var model = new HashMap<String, Object>();
        model.put("heading", action.done() == null ? "" : action.done());
        model.put("bodyEmpty", body.isEmpty());
        if (!body.isEmpty()) model.put("root", bodyNode(body));
        return render("outcome.peb", model);
    }

    private Map<String, Object> baseModel(String title, Console.Section current) {
        var model = new HashMap<String, Object>();
        model.put("title", title);
        model.put("appName", console.name());
        model.put("webPrefix", Program.WEB_PREFIX);
        model.put("assetVersion", WebUi.ASSET_VERSION);
        model.put("htmxConfig", HTMX_CONFIG);
        model.put("sections", console.sections().stream()
                .map(s -> Map.<String, Object>of(
                        "href", s.href(),
                        "label", s.label(),
                        "current", s == current,
                        "actions", s.actions().stream()
                                .map(a -> Map.<String, Object>of("href", a.href(s), "label", a.label()))
                                .toList()))
                .toList());
        return model;
    }

    private static String render(String template, Map<String, Object> model) {
        try {
            var writer = new StringWriter();
            PEBBLE.getTemplate(template).evaluate(writer, model);
            return writer.toString();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render template: " + template, e);
        }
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
        if (runtime) {
            return problem(heading, status == 500 ? "Nothing you entered caused this. Try again in a moment."
                    : "Check what you entered and try again.", "");
        }
        String detail = null;
        var rest = new LinkedHashMap<>(body);
        for (String key : List.of("error", "message")) {
            if (detail == null && rest.get(key) instanceof String text) {
                detail = text;
                rest.remove(key);
            }
        }
        if (detail == null && rest.isEmpty()) detail = "Check what you entered and try again.";
        String extra = rest.isEmpty() ? "" : render("extra.peb", Map.of("root", bodyNode(rest)));
        return problem(heading, detail, extra);
    }

    /** A response with one list is that list. Its key would only repeat the section name. */
    private static Map<String, Object> bodyNode(Map<?, ?> body) {
        if (body.size() == 1 && body.values().iterator().next() instanceof Collection<?> items) return listNode(items);
        return detailsNode(body);
    }

    private static Map<String, Object> valueNode(Object value) {
        if (value instanceof Map<?, ?> map) return map.isEmpty() ? noneNode() : detailsNode(map);
        if (value instanceof Collection<?> items) return listNode(items);
        if (value instanceof Boolean flag) return Map.of("kind", "plain", "text", flag ? "Yes" : "No");
        if (value == null || value.toString().isEmpty()) return noneNode();
        return Map.of("kind", "text", "text", value.toString());
    }

    private static Map<String, Object> noneNode() {
        return Map.of("kind", "none");
    }

    private static Map<String, Object> detailsNode(Map<?, ?> map) {
        var rows = new ArrayList<Map<String, Object>>(map.size());
        map.forEach((key, value) -> rows.add(Map.of(
                "label", Wording.label(String.valueOf(key)),
                "value", valueNode(value))));
        return Map.of("kind", "details", "rows", rows);
    }

    private static Map<String, Object> listNode(Collection<?> items) {
        if (items.isEmpty()) return Map.of("kind", "emptyList");
        if (items.stream().allMatch(item -> item instanceof Map<?, ?> map && !map.isEmpty())) return tableNode(items);
        return Map.of("kind", "list", "items", items.stream().map(HtmlRenderer::valueNode).toList());
    }

    private static Map<String, Object> tableNode(Collection<?> rows) {
        var columns = new LinkedHashSet<Object>();
        rows.forEach(row -> columns.addAll(((Map<?, ?>) row).keySet()));
        var headers = columns.stream().map(col -> Wording.label(String.valueOf(col))).toList();
        var matrix = new ArrayList<List<Map<String, Object>>>(rows.size());
        for (var item : rows) {
            var map = (Map<?, ?>) item;
            var cells = new ArrayList<Map<String, Object>>(columns.size());
            for (var column : columns) cells.add(valueNode(map.get(column)));
            matrix.add(cells);
        }
        return Map.of("kind", "table", "columns", headers, "rows", matrix);
    }

    private static boolean structured(String type) {
        return RequestBuilder.lineType(type) == null && ScalarType.parse(type).isEmpty();
    }
}
