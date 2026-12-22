package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ScalarType;
import com.kerosenelabs.jingle.Storage;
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
    private final Program program;
    private final Map<String, Storage.Model> models;
    private volatile boolean hasAudit;

    void setHasAudit(boolean hasAudit) {
        this.hasAudit = hasAudit;
    }

    HtmlRenderer(Console console) {
        this(console, null);
    }

    HtmlRenderer(Console console, Program program) {
        this.console = console;
        this.program = program;
        var map = new LinkedHashMap<String, Storage.Model>();
        if (program != null) {
            for (var model : program.models()) map.put(model.name(), model);
        }
        this.models = map;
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
        return home(Program.Principal.CLI);
    }

    String home(Program.Principal principal) {
        return render("home.peb", baseModel(console.name(), null, principal));
    }

    /** The whole page for one action. The panel is what a submitted form replaces. */
    String action(Console.Section section, Console.Action action, String panel) {
        return action(section, action, panel, Program.Principal.CLI);
    }

    String action(Console.Section section, Console.Action action, String panel, Program.Principal principal) {
        var model = baseModel(action.label() + " | " + console.name(), section, principal);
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
        return form(section, action, values, errors, outcome, Program.Principal.CLI);
    }

    String form(Console.Section section, Console.Action action, Map<String, String> values,
                Map<String, String> errors, String outcome, Program.Principal principal) {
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
            var selectOptions = referenceOptions(action, input.name(), values.getOrDefault(input.name(), ""), principal);
            field.put("isSelect", selectOptions != null);
            field.put("options", selectOptions);
            field.put("selectPrompt", selectOptions == null ? null : "Choose " + Wording.label(input.name().replaceFirst("Id$", "")));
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
        return message(heading, detail, Program.Principal.CLI);
    }

    String message(String heading, String detail, Program.Principal principal) {
        var model = baseModel(heading, null, principal);
        model.put("heading", heading);
        model.put("detail", detail);
        return render("message.peb", model);
    }

    String login(String error) {
        var model = baseModel("Sign in | " + console.name(), null, Program.Principal.ANONYMOUS);
        model.put("error", error);
        return render("login.peb", model);
    }

    String collection(Console.Section section, String tableHtml, Console.Action createAction, List<Map<String, Object>> extraLinks) {
        return collection(section, tableHtml, createAction, extraLinks, Program.Principal.CLI);
    }

    String collection(Console.Section section, String tableHtml, Console.Action createAction,
                      List<Map<String, Object>> extraLinks, Program.Principal principal) {
        var model = baseModel(section.label() + " | " + console.name(), section, principal);
        model.put("sectionLabel", section.label());
        model.put("tableHtml", tableHtml);
        model.put("createHref", createAction == null ? null : section.href() + "/_create");
        model.put("createLabel", createAction == null ? null : createAction.label());
        model.put("extraLinks", extraLinks);
        return render("collection.peb", model);
    }

    String collectionTable(Console.Section section, Program.Outcome listOutcome, boolean oob) {
        var model = new HashMap<String, Object>();
        model.put("oob", oob);
        Object rawItems = listOutcome.response().status() == 200 ? listOutcome.response().body().get("items") : null;
        if (!(rawItems instanceof Collection<?> items) || items.isEmpty()) {
            model.put("columns", List.of());
            model.put("rows", List.of());
            return render("collection_table.peb", model);
        }
        var columns = new LinkedHashSet<Object>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> map) columns.addAll(map.keySet());
        }
        // Put ID first so the clickable drilldown pill is always easy to find.
        var orderedCols = new ArrayList<Object>();
        if (columns.contains("id")) orderedCols.add("id");
        for (Object col : columns) if (!"id".equals(col)) orderedCols.add(col);
        var headers = orderedCols.stream().map(c -> Wording.label(String.valueOf(c))).toList();
        var matrix = new ArrayList<List<Map<String, Object>>>(items.size());
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> map)) continue;
            var cells = new ArrayList<Map<String, Object>>(orderedCols.size());
            for (Object col : orderedCols) {
                Object val = map.get(col);
                if ("id".equals(col) && val != null) {
                    String idStr = String.valueOf(val);
                    String shortId = idStr.length() > 8 ? idStr.substring(0, 8) : idStr;
                    cells.add(Map.of("isId", true, "href", section.href() + "/_record/" + FormDecoder.encodeComponent(idStr), "shortText", shortId));
                } else {
                    cells.add(Map.of("isId", false, "node", valueNode(val)));
                }
            }
            matrix.add(cells);
        }
        model.put("columns", headers);
        model.put("rows", matrix);
        return render("collection_table.peb", model);
    }

    String drawer(String title, String body, String deleteHref, String noun, String oobTable) {
        var model = new HashMap<String, Object>();
        model.put("webPrefix", Program.WEB_PREFIX);
        model.put("title", title);
        model.put("body", body);
        model.put("deleteHref", deleteHref);
        model.put("noun", noun == null ? "item" : noun);
        model.put("oobTable", oobTable);
        return render("drawer.peb", model);
    }

    String drawerEmpty(String oobTable) {
        var model = new HashMap<String, Object>();
        model.put("oobTable", oobTable);
        return render("drawer_empty.peb", model);
    }

    String drawerForm(Console.Action action, String postHref, String submitLabel,
                      Map<String, String> values, Map<String, String> errors, String errorBanner) {
        return drawerForm(action, postHref, submitLabel, values, errors, errorBanner, Program.Principal.CLI);
    }

    String drawerForm(Console.Action action, String postHref, String submitLabel,
                      Map<String, String> values, Map<String, String> errors, String errorBanner,
                      Program.Principal principal) {
        var fields = new ArrayList<Map<String, Object>>();
        for (var input : action.operation().inputs()) {
            if (input.source().equals("PATH")) continue;
            String type = input.type();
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
            field.put("id", "drawer-" + input.name());
            field.put("name", RequestBuilder.PREFIX + input.name());
            field.put("label", Wording.label(input.name()));
            field.put("value", values.getOrDefault(input.name(), ""));
            field.put("error", errors.get(input.name()));
            field.put("isBoolean", type.equals(RequestBuilder.BOOLEAN));
            var selectOptions = referenceOptions(action, input.name(), values.getOrDefault(input.name(), ""), principal);
            field.put("isSelect", selectOptions != null);
            field.put("options", selectOptions);
            field.put("selectPrompt", selectOptions == null ? null : "Choose " + Wording.label(input.name().replaceFirst("Id$", "")));
            field.put("multiline", RequestBuilder.lineType(type) != null || structured(type));
            field.put("inputType", inputType);
            field.put("inputMode", inputMode);
            field.put("placeholder", placeholder);
            fields.add(field);
        }
        var model = new HashMap<String, Object>();
        model.put("postHref", postHref);
        model.put("submitLabel", submitLabel);
        model.put("fields", fields);
        model.put("errorBanner", errorBanner);
        return render("drawer_form.peb", model);
    }

    String details(Map<String, Object> record) {
        var model = new HashMap<String, Object>();
        model.put("node", detailsNode(record));
        return render("value.peb", model);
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

    String audit(List<Storage.AuditEntry> entries, String filterResource) {
        return audit(entries, filterResource, Program.Principal.CLI);
    }

    String audit(List<Storage.AuditEntry> entries, String filterResource, Program.Principal principal) {
        var model = baseModel("Audit log | " + console.name(), null, principal);
        model.put("auditCurrent", true);
        model.put("filterResource", filterResource);
        model.put("entries", entries.stream().map(e -> {
            String rec = e.recordId() == null ? "" : e.recordId();
            String shortId = rec.length() > 8 ? rec.substring(0, 8) : rec;
            String opKey = e.operation().toLowerCase(java.util.Locale.ROOT);
            return Map.<String, Object>of(
                    "createdAt", formatTimestamp(e.createdAt()),
                    "operation", actionPastTense(opKey),
                    "opClass", "jingle-audit-badge jingle-audit-badge-" + opKey,
                    "resource", e.resource(),
                    "shortRecordId", shortId,
                    "actor", e.actor() == null || e.actor().isBlank() ? "System" : e.actor(),
                    "changes", parseChanges(e.changesJson()));
        }).toList());
        return render("audit.peb", model);
    }

    String auditHistory(List<Storage.AuditEntry> entries) {
        var sb = new StringBuilder();
        sb.append("<section class=\"jingle-audit-history\">");
        sb.append("<h3 class=\"jingle-audit-heading\">History</h3>");
        sb.append("<ul class=\"jingle-audit-list\">");
        for (var e : entries) {
            String opKey = e.operation().toLowerCase(java.util.Locale.ROOT);
            String op = escape(actionPastTense(opKey));
            String actor = escape(e.actor() == null || e.actor().isBlank() ? "System" : e.actor());
            String when = escape(formatTimestamp(e.createdAt()));
            sb.append("<li class=\"jingle-audit-item\">");
            sb.append("<div class=\"jingle-audit-meta\">");
            sb.append("<span class=\"jingle-audit-badge jingle-audit-badge-").append(escape(opKey)).append("\">")
                    .append(op).append("</span>");
            sb.append("<span class=\"jingle-audit-by\">by ").append(actor).append("</span>");
            sb.append("<span class=\"jingle-audit-time\">").append(when).append("</span>");
            sb.append("</div>");
            var changes = parseChanges(e.changesJson());
            if (!changes.isEmpty()) {
                sb.append("<div class=\"jingle-audit-chips\">");
                for (var change : changes) {
                    sb.append("<span class=\"jingle-audit-chip\"><span class=\"jingle-audit-chip-key\">")
                            .append(escape(change.get("label"))).append("</span> ")
                            .append(escape(change.get("value"))).append("</span>");
                }
                sb.append("</div>");
            }
            sb.append("</li>");
        }
        sb.append("</ul></section>");
        return sb.toString();
    }

    private static String actionPastTense(String op) {
        return switch (op) {
            case "create" -> "Created";
            case "update" -> "Updated";
            case "replace" -> "Replaced";
            case "delete" -> "Deleted";
            default -> Wording.sentence(op);
        };
    }

    private static final java.time.format.DateTimeFormatter AUDIT_TIME =
            java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm")
                    .withZone(java.time.ZoneOffset.UTC);

    private static String formatTimestamp(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            return AUDIT_TIME.format(java.time.Instant.parse(raw)) + " UTC";
        } catch (Exception ignored) {
            return raw;
        }
    }

    private static final com.fasterxml.jackson.core.JsonFactory AUDIT_JSON = new com.fasterxml.jackson.core.JsonFactory();

    private static List<Map<String, String>> parseChanges(String json) {
        if (json == null || json.isBlank() || json.trim().equals("{}")) return List.of();
        var items = new ArrayList<Map<String, String>>();
        try (var parser = AUDIT_JSON.createParser(json)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) return List.of();
            while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.FIELD_NAME) {
                String key = parser.currentName();
                var token = parser.nextToken();
                if (token == null) break;
                String display = switch (token) {
                    case VALUE_TRUE -> "Yes";
                    case VALUE_FALSE -> "No";
                    case VALUE_NULL -> "None";
                    default -> {
                        String val = parser.getValueAsString("");
                        if (val.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
                            yield val.substring(0, 8);
                        }
                        yield val.length() > 64 ? val.substring(0, 61) + "…" : val;
                    }
                };
                items.add(Map.of("label", Wording.label(key), "value", display));
            }
        } catch (Exception ignored) {
            return List.of();
        }
        return items;
    }

    private static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private Map<String, Object> baseModel(String title, Console.Section current, Program.Principal principal) {
        Program.Principal caller = principal == null ? Program.Principal.CLI : principal;
        var model = new HashMap<String, Object>();
        model.put("title", title);
        model.put("appName", console.name());
        model.put("webPrefix", Program.WEB_PREFIX);
        model.put("assetVersion", WebUi.ASSET_VERSION);
        model.put("htmxConfig", HTMX_CONFIG);
        model.put("hasAudit", hasAudit && caller.allows("role:admin"));
        model.put("auditCurrent", false);
        model.put("currentUserEmail", !caller.bypassAccess() && caller.email() != null && !caller.email().isBlank()
                ? caller.email() : null);
        model.put("sections", console.sections().stream()
                .map(s -> Map.<String, Object>of(
                        "href", s.href(),
                        "label", s.label(),
                        "current", s == current,
                        "actions", s.actions().stream()
                                .map(a -> Map.<String, Object>of("href", a.href(s), "label", a.label()))
                                .toList()))
                .toList());
        boolean hasGroups = console.sections().stream().anyMatch(s -> s.group() != null);
        model.put("hasGroups", hasGroups);
        if (hasGroups) {
            var grouped = new LinkedHashMap<String, List<Map<String, Object>>>();
            for (var s : console.sections()) {
                String label = s.groupLabel() == null ? "General" : s.groupLabel();
                grouped.computeIfAbsent(label, ignored -> new ArrayList<>()).add(Map.of(
                        "href", s.href(),
                        "label", s.label(),
                        "current", s == current,
                        "actions", s.actions().stream()
                                .map(a -> Map.<String, Object>of("href", a.href(s), "label", a.label()))
                                .toList()));
            }
            var groupList = new ArrayList<Map<String, Object>>();
            grouped.forEach((label, items) -> groupList.add(Map.of("label", label, "sections", items)));
            model.put("groups", groupList);
        }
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
            case 401 -> "Please sign in first";
            case 403 -> "You don't have permission to do that";
            case 404 -> "We couldn't find " + noun;
            case 409 -> "This clashes with something already there";
            case 413 -> "That's too much to send at once";
            case 500 -> "Something went wrong on our side";
            default -> "That didn't work";
        };
        if (runtime) {
            String detail = switch (status) {
                case 401 -> "Sign in and try again.";
                case 403 -> "Ask an administrator if you need access.";
                case 500 -> "Nothing you entered caused this. Try again in a moment.";
                default -> "Check what you entered and try again.";
            };
            return problem(heading, detail, "");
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

    private List<Map<String, Object>> referenceOptions(Console.Action action, String inputName,
                                                        String currentValue, Program.Principal principal) {
        if (program == null || action.operation().resource() == null) return null;
        var model = models.get(action.operation().resource());
        if (model == null) return null;
        var column = model.columns().stream()
                .filter(c -> c.name().equals(inputName) && (c.references() != null || !c.choices().isEmpty()))
                .findFirst().orElse(null);
        if (column == null) return null;
        if (!column.choices().isEmpty()) {
            var options = new ArrayList<Map<String, Object>>(column.choices().size());
            for (String choice : column.choices()) {
                options.add(Map.of(
                        "value", choice,
                        "label", Wording.label(choice),
                        "selected", choice.equals(currentValue)));
            }
            return options;
        }
        var target = models.get(column.references());
        if (target == null) return null;
        String listPath = com.kerosenelabs.jingle.Inspection.of(program).routes().stream()
                .filter(r -> r.method().equals("GET") && target.name().equals(r.resource()) && !r.path().contains("{"))
                .map(com.kerosenelabs.jingle.Inspection.Operation::path)
                .findFirst().orElse(Program.API_PREFIX + "/" + target.table());
        try {
            var outcome = program.evaluate(new Program.Input(
                    Program.Method.GET, listPath + "?limit=100", null, "application/json",
                    principal == null ? Program.Principal.CLI : principal));
            if (outcome.response().status() != 200) return null;
            Object rawItems = outcome.response().body().get("items");
            if (!(rawItems instanceof List<?> items)) return null;
            var options = new ArrayList<Map<String, Object>>(items.size());
            for (Object item : items) {
                if (!(item instanceof Map<?, ?> row)) continue;
                Object id = row.get("id");
                if (id == null) continue;
                String value = String.valueOf(id);
                options.add(Map.of(
                        "value", value,
                        "label", displayLabel(row, value),
                        "selected", value.equals(currentValue)));
            }
            return options;
        } catch (Exception unavailable) {
            return null;
        }
    }

    private static String displayLabel(Map<?, ?> row, String fallbackId) {
        for (String preferred : List.of("name", "title", "fullName", "email", "label", "summary")) {
            Object v = row.get(preferred);
            if (v instanceof String s && !s.isBlank()) return s;
        }
        for (var entry : row.entrySet()) {
            if ("id".equals(entry.getKey())) continue;
            if (entry.getValue() instanceof String s && !s.isBlank()) return s;
        }
        return fallbackId;
    }
}
