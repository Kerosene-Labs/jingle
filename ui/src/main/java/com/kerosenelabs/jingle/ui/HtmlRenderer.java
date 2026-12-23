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

    /**
     * Enables or disables rendering of the admin audit-log navigation link.
     *
     * @param hasAudit {@code true} when an audit reader is configured
     */
    void setHasAudit(boolean hasAudit) {
        this.hasAudit = hasAudit;
    }

    /**
     * Creates a renderer without reference-field lookups.
     *
     * @param console console navigation model
     */
    HtmlRenderer(Console console) {
        this(console, null);
    }

    /**
     * Creates a renderer backed by {@code program} for model reference option lookups.
     *
     * @param console console navigation model
     * @param program checked Jingle program, or {@code null}
     */
    HtmlRenderer(Console console, Program program) {
        this.console = console;
        this.program = program;
        var map = new LinkedHashMap<String, Storage.Model>();
        if (program != null) {
            for (var model : program.models()) map.put(model.name(), model);
        }
        this.models = map;
    }

    /**
     * Builds the shared Pebble template engine with classpath loading and HTML auto-escaping enabled.
     *
     * @return configured {@link PebbleEngine}
     */
    private static PebbleEngine buildEngine() {
        var loader = new ClasspathLoader(HtmlRenderer.class.getClassLoader());
        loader.setPrefix("com/kerosenelabs/jingle/ui/templates/");
        return new PebbleEngine.Builder()
                .loader(loader)
                .autoEscaping(true)
                .strictVariables(false)
                .build();
    }

    /**
     * Renders the console home page using the CLI principal.
     *
     * @return rendered HTML page
     */
    String home() {
        return home(Program.Principal.CLI);
    }

    /**
     * Renders the console home page scoped to {@code principal}.
     *
     * @param principal caller principal controlling visible navigation
     * @return rendered HTML page
     */
    String home(Program.Principal principal) {
        return render("home.peb", baseModel(console.name(), null, principal));
    }

    /**
     * Renders the whole page for one action using the CLI principal. The panel is what a submitted
     * form replaces via HTMX.
     *
     * @param section active console section
     * @param action  active action within {@code section}
     * @param panel   pre-rendered inner panel HTML
     * @return rendered HTML page
     */
    String action(Console.Section section, Console.Action action, String panel) {
        return action(section, action, panel, Program.Principal.CLI);
    }

    /**
     * Renders the full action page with navigation tabs filtered for {@code principal}.
     *
     * @param section   active console section
     * @param action    active action within {@code section}
     * @param panel     pre-rendered inner panel HTML
     * @param principal caller principal controlling visible tabs and navigation
     * @return rendered HTML page
     */
    String action(Console.Section section, Console.Action action, String panel, Program.Principal principal) {
        var model = baseModel(action.label() + " | " + console.name(), section, principal);
        model.put("sectionLabel", section.label());
        model.put("tabs", section.actions().stream()
                .filter(other -> principal == null || principal.allows(other.operation().access()))
                .map(other -> Map.<String, Object>of(
                        "href", other.href(section),
                        "label", other.label(),
                        "current", other == action))
                .toList());
        model.put("panel", panel);
        return render("action.peb", model);
    }

    /**
     * Renders the content panel for a no-input view action outcome.
     *
     * @param outcome evaluated program outcome
     * @param action  action metadata
     * @return rendered HTML fragment
     */
    String content(Program.Outcome outcome, Console.Action action) {
        var model = new HashMap<String, Object>();
        model.put("actionLabel", action.label());
        model.put("outcome", outcome(outcome, action));
        return render("content.peb", model);
    }

    /**
     * Renders an action input form panel using the CLI principal.
     *
     * @param section owning section
     * @param action  target action
     * @param values  current field values
     * @param errors  field validation errors
     * @param outcome rendered outcome HTML, or {@code null}
     * @return rendered HTML fragment
     */
    String form(Console.Section section, Console.Action action, Map<String, String> values,
                Map<String, String> errors, String outcome) {
        return form(section, action, values, errors, outcome, Program.Principal.CLI);
    }

    /**
     * Renders an action input form panel with reference-select options evaluated as {@code principal}.
     *
     * @param section   owning section
     * @param action    target action
     * @param values    current field values
     * @param errors    field validation errors
     * @param outcome   rendered outcome HTML, or {@code null}
     * @param principal caller principal used when loading reference dropdown options
     * @return rendered HTML fragment
     */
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

    /**
     * Renders a standalone message page for an anonymous caller.
     *
     * @param heading page heading
     * @param detail  explanatory detail text
     * @return rendered HTML page
     */
    String message(String heading, String detail) {
        return message(heading, detail, Program.Principal.ANONYMOUS);
    }

    /**
     * Renders a standalone message page scoped to {@code principal}.
     *
     * @param heading   page heading
     * @param detail    explanatory detail text
     * @param principal caller principal controlling visible navigation
     * @return rendered HTML page
     */
    String message(String heading, String detail, Program.Principal principal) {
        var model = baseModel(heading, null, principal);
        model.put("heading", heading);
        model.put("detail", detail);
        return render("message.peb", model);
    }

    /**
     * Renders the built-in sign-in page.
     *
     * @param error optional authentication error banner message
     * @return rendered HTML page
     */
    String login(String error) {
        var model = baseModel("Sign in | " + console.name(), null, Program.Principal.ANONYMOUS);
        model.put("error", error);
        return render("login.peb", model);
    }

    /**
     * Renders a resource collection page using the CLI principal.
     *
     * @param section      collection section
     * @param tableHtml    pre-rendered collection table HTML
     * @param createAction create action if allowed, or {@code null}
     * @param extraLinks   additional non-CRUD action links
     * @return rendered HTML page
     */
    String collection(Console.Section section, String tableHtml, Console.Action createAction, List<Map<String, Object>> extraLinks) {
        return collection(section, tableHtml, createAction, extraLinks, Program.Principal.CLI);
    }

    /**
     * Renders a resource collection page scoped to {@code principal}.
     *
     * @param section      collection section
     * @param tableHtml    pre-rendered collection table HTML
     * @param createAction create action if allowed, or {@code null}
     * @param extraLinks   additional non-CRUD action links
     * @param principal    caller principal controlling visible navigation
     * @return rendered HTML page
     */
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

    /**
     * Renders the collection records table with drilldown ID links enabled.
     *
     * @param section     collection section
     * @param listOutcome list query outcome
     * @param oob         {@code true} to emit an HTMX out-of-band swap wrapper
     * @return rendered table HTML fragment
     */
    String collectionTable(Console.Section section, Program.Outcome listOutcome, boolean oob) {
        return collectionTable(section, listOutcome, oob, true);
    }

    /**
     * Renders the collection records table from a list outcome.
     *
     * @param section     collection section
     * @param listOutcome list query outcome
     * @param oob         {@code true} to emit an HTMX out-of-band swap wrapper
     * @param canFind     {@code true} to render clickable record drawer links on IDs
     * @return rendered table HTML fragment
     */
    String collectionTable(Console.Section section, Program.Outcome listOutcome, boolean oob, boolean canFind) {
        var model = new HashMap<String, Object>();
        model.put("oob", oob);
        if (listOutcome.response().status() != 200) {
            model.put("columns", List.of());
            model.put("rows", List.of());
            return problem("We couldn't load these records",
                    listOutcome.response().status() == 403
                            ? "Ask an administrator if you need access."
                            : "Reload the page and try again.",
                    "");
        }
        Object rawItems = listOutcome.response().body().get("items");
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
                if ("id".equals(col) && val != null && canFind) {
                    String idStr = String.valueOf(val);
                    String shortId = idStr.length() > 8 ? idStr.substring(0, 8) : idStr;
                    cells.add(Map.of("isId", true, "href", section.href() + "/_record/" + FormDecoder.encodeComponent(idStr), "shortText", shortId));
                } else {
                    cells.add(Map.of("isId", false, "node", ValueNodeMapper.valueNode(val)));
                }
            }
            matrix.add(cells);
        }
        model.put("columns", headers);
        model.put("rows", matrix);
        return render("collection_table.peb", model);
    }

    /**
     * Renders the slide-over record drawer fragment.
     *
     * @param title      drawer title
     * @param body       drawer body HTML
     * @param deleteHref delete POST target, or {@code null} if deletion is unavailable
     * @param noun       resource noun for delete confirmation
     * @param oobTable   optional out-of-band refreshed table HTML
     * @return rendered drawer HTML fragment
     */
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

    /**
     * Renders an empty drawer shell, optionally accompanied by an out-of-band table update.
     *
     * @param oobTable optional out-of-band refreshed table HTML
     * @return rendered empty drawer HTML fragment
     */
    String drawerEmpty(String oobTable) {
        var model = new HashMap<String, Object>();
        model.put("oobTable", oobTable);
        return render("drawer_empty.peb", model);
    }

    /**
     * Renders a drawer create/edit form using the CLI principal.
     *
     * @param action      target create or edit action
     * @param postHref    form submission URL
     * @param submitLabel submit button label
     * @param values      current field values
     * @param errors      field validation errors
     * @param errorBanner optional top-level error HTML banner
     * @return rendered drawer form HTML fragment
     */
    String drawerForm(Console.Action action, String postHref, String submitLabel,
                      Map<String, String> values, Map<String, String> errors, String errorBanner) {
        return drawerForm(action, postHref, submitLabel, values, errors, errorBanner, Program.Principal.CLI);
    }

    /**
     * Renders a drawer create/edit form with reference-select options evaluated as {@code principal}.
     *
     * @param action      target create or edit action
     * @param postHref    form submission URL
     * @param submitLabel submit button label
     * @param values      current field values
     * @param errors      field validation errors
     * @param errorBanner optional top-level error HTML banner
     * @param principal   caller principal used when loading reference dropdown options
     * @return rendered drawer form HTML fragment
     */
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

    /**
     * Renders a read-only record details fragment.
     *
     * @param record record field map
     * @return rendered HTML fragment
     */
    String details(Map<String, Object> record) {
        var model = new HashMap<String, Object>();
        model.put("node", ValueNodeMapper.detailsNode(record));
        return render("value.peb", model);
    }

    /**
     * Renders a problem alert with no form to return to, replacing the panel of an open page.
     *
     * @param heading problem heading
     * @param detail  explanatory detail text
     * @return rendered problem panel HTML fragment
     */
    static String problemPanel(String heading, String detail) {
        var model = new HashMap<String, Object>();
        model.put("problem", problem(heading, detail, ""));
        return render("problem_panel.peb", model);
    }

    /**
     * Renders an inline problem alert block.
     *
     * @param heading problem heading
     * @param detail  explanatory detail text
     * @param extra   optional supplemental HTML fragment
     * @return rendered problem HTML fragment
     */
    static String problem(String heading, String detail, String extra) {
        var model = new HashMap<String, Object>();
        model.put("heading", heading);
        model.put("detail", detail);
        model.put("extra", extra == null ? "" : extra);
        return render("problem.peb", model);
    }

    /**
     * Renders the result or error banner for an evaluated action outcome.
     *
     * @param outcome evaluated program outcome
     * @param action  action metadata
     * @return rendered outcome HTML fragment
     */
    static String outcome(Program.Outcome outcome, Console.Action action) {
        int status = outcome.response().status();
        Map<String, Object> body = outcome.response().body();
        if (status >= 400) return refusal(status, outcome.failure() != null, body, action);
        var model = new HashMap<String, Object>();
        model.put("heading", action.done() == null ? "" : action.done());
        model.put("bodyEmpty", body.isEmpty());
        if (!body.isEmpty()) model.put("root", ValueNodeMapper.bodyNode(body));
        return render("outcome.peb", model);
    }

    /**
     * Renders the {@code /web/_audit} page using the CLI principal.
     *
     * @param entries        audit log entries newest-first
     * @param filterResource active resource filter, or {@code null}
     * @return rendered HTML page
     */
    String audit(List<Storage.AuditEntry> entries, String filterResource) {
        return audit(entries, filterResource, Program.Principal.CLI);
    }

    /**
     * Renders the {@code /web/_audit} page scoped to {@code principal}.
     *
     * @param entries        audit log entries newest-first
     * @param filterResource active resource filter, or {@code null}
     * @param principal      caller principal controlling visible navigation
     * @return rendered HTML page
     */
    String audit(List<Storage.AuditEntry> entries, String filterResource, Program.Principal principal) {
        var model = baseModel("Audit log | " + console.name(), null, principal);
        model.put("auditCurrent", true);
        model.put("filterResource", filterResource);
        model.put("entries", AuditViewRenderer.toFeedItems(entries));
        return render("audit.peb", model);
    }

    /**
     * Renders the inline audit history HTML section for a single record drawer.
     *
     * @param entries audit log entries for the record
     * @return rendered HTML fragment
     */
    String auditHistory(List<Storage.AuditEntry> entries) {
        return AuditViewRenderer.renderHistory(entries);
    }

    /**
     * Constructs the common Pebble template model for page chrome, CSP/HTMX config, and
     * principal-filtered navigation sections and groups.
     *
     * @param title     document title
     * @param current   currently active section (may be {@code null})
     * @param principal caller principal controlling visible navigation and the admin Audit log link
     * @return mutable template model map
     */
    private Map<String, Object> baseModel(String title, Console.Section current, Program.Principal principal) {
        Program.Principal caller = principal == null ? Program.Principal.CLI : principal;
        var model = new HashMap<String, Object>();
        model.put("title", title);
        model.put("appName", console.name());
        model.put("webPrefix", Program.WEB_PREFIX);
        model.put("assetVersion", WebUi.ASSET_VERSION);
        model.put("htmxConfig", HTMX_CONFIG);
        boolean showAudit = hasAudit && caller.allows("role:admin");
        String userEmail = !caller.bypassAccess() && caller.email() != null && !caller.email().isBlank()
                ? caller.email() : null;
        model.put("hasAudit", showAudit);
        model.put("auditCurrent", false);
        model.put("currentUserEmail", userEmail);
        var visibleSections = console.sections().stream()
                .filter(s -> s.actions().stream().anyMatch(a -> caller.allows(a.operation().access())))
                .toList();
        model.put("hasNav", !visibleSections.isEmpty() || showAudit || userEmail != null);
        model.put("sections", visibleSections.stream()
                .map(s -> Map.<String, Object>of(
                        "href", s.href(),
                        "label", s.label(),
                        "current", s == current,
                        "actions", s.actions().stream()
                                .filter(a -> caller.allows(a.operation().access()))
                                .map(a -> Map.<String, Object>of("href", a.href(s), "label", a.label()))
                                .toList()))
                .toList());
        boolean hasGroups = visibleSections.stream().anyMatch(s -> s.group() != null);
        model.put("hasGroups", hasGroups);
        if (hasGroups) {
            var grouped = new LinkedHashMap<String, List<Map<String, Object>>>();
            for (var s : visibleSections) {
                String label = s.groupLabel() == null ? "General" : s.groupLabel();
                grouped.computeIfAbsent(label, ignored -> new ArrayList<>()).add(Map.of(
                        "href", s.href(),
                        "label", s.label(),
                        "current", s == current,
                        "actions", s.actions().stream()
                                .filter(a -> caller.allows(a.operation().access()))
                                .map(a -> Map.<String, Object>of("href", a.href(s), "label", a.label()))
                                .toList()));
            }
            var groupList = new ArrayList<Map<String, Object>>();
            grouped.forEach((label, items) -> groupList.add(Map.of("label", label, "sections", items)));
            model.put("groups", groupList);
        }
        return model;
    }

    /**
     * Evaluates a named Pebble template against {@code model}.
     *
     * @param template classpath-relative template file name
     * @param model    template variable map
     * @return rendered HTML string
     * @throws UncheckedIOException if template evaluation fails
     */
    private static String render(String template, Map<String, Object> model) {
        try {
            var writer = new StringWriter();
            PEBBLE.getTemplate(template).evaluate(writer, model);
            return writer.toString();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render template: " + template, e);
        }
    }

    /**
     * Formats a 4xx/5xx action refusal into a user-friendly problem alert block, hiding raw runtime
     * details on framework-generated failures.
     *
     * @param status  numeric HTTP error status code
     * @param runtime {@code true} if the failure originated in the Jingle runtime rather than user code
     * @param body    decoded response body map
     * @param action  action metadata supplying the resource noun
     * @return rendered problem HTML fragment
     */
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
        String extra = rest.isEmpty() ? "" : render("extra.peb", Map.of("root", ValueNodeMapper.bodyNode(rest)));
        return problem(heading, detail, extra);
    }

    /**
     * Returns whether an input type requires a raw JSON text area rather than a scalar field or
     * line-delimited list.
     *
     * @param type Jingle inspection type name
     * @return {@code true} for structured non-scalar, non-line-list types
     */
    private static boolean structured(String type) {
        return RequestBuilder.lineType(type) == null && ScalarType.parse(type).isEmpty();
    }

    /**
     * Resolves dropdown {@code <select>} options for a field backed by either declared choices or a
     * foreign-key reference to another persistent resource (evaluated as {@code principal}).
     *
     * @param action       target console action
     * @param inputName    form field name
     * @param currentValue currently selected value to mark {@code selected}
     * @param principal    caller principal used when querying referenced resources
     * @return list of option maps ({@code value}, {@code label}, {@code selected}), or {@code null}
     *         if the field is not choice/reference-backed or cannot be loaded
     */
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

    /**
     * Chooses the most human-readable display label from a referenced resource row, checking common
     * naming fields before falling back to the first non-empty string field or record ID.
     *
     * @param row        referenced record field map
     * @param fallbackId record UUID fallback
     * @return option label string
     */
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
