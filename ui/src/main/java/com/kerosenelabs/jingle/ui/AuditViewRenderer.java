package com.kerosenelabs.jingle.ui;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.kerosenelabs.jingle.Storage;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders audit-log entries for the {@code /web/_audit} feed and record-drawer history panels.
 *
 * <p>Formats ISO-8601 timestamps in UTC, maps CRUD operation verbs to past-tense badges,
 * parses flat JSON change payloads into label/value chips (safely skipping nested structures),
 * and escapes HTML special characters.</p>
 */
final class AuditViewRenderer {
    private static final DateTimeFormatter AUDIT_TIME =
            DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm").withZone(ZoneOffset.UTC);
    private static final JsonFactory AUDIT_JSON = new JsonFactory();

    /** Utility class; not instantiable. */
    private AuditViewRenderer() {}

    /**
     * Converts raw {@link Storage.AuditEntry} records into template-ready maps for {@code audit.peb}.
     *
     * @param entries audit log entries newest-first
     * @return immutable list of view-model maps
     */
    static List<Map<String, Object>> toFeedItems(List<Storage.AuditEntry> entries) {
        return entries.stream().map(e -> {
            String rec = e.recordId() == null ? "" : e.recordId();
            String shortId = rec.length() > 8 ? rec.substring(0, 8) : rec;
            String opKey = e.operation().toLowerCase(Locale.ROOT);
            return Map.<String, Object>of(
                    "createdAt", formatTimestamp(e.createdAt()),
                    "operation", actionPastTense(opKey),
                    "opClass", "jingle-audit-badge jingle-audit-badge-" + opKey,
                    "resource", e.resource(),
                    "shortRecordId", shortId,
                    "actor", e.actor() == null || e.actor().isBlank() ? "System" : e.actor(),
                    "changes", parseChanges(e.changesJson()));
        }).toList();
    }

    /**
     * Renders the inline HTML history section embedded inside an admin's record drawer.
     *
     * @param entries audit entries for the selected record
     * @return escaped HTML fragment
     */
    static String renderHistory(List<Storage.AuditEntry> entries) {
        var sb = new StringBuilder();
        sb.append("<section class=\"jingle-audit-history\">");
        sb.append("<h3 class=\"jingle-audit-heading\">History</h3>");
        sb.append("<ul class=\"jingle-audit-list\">");
        for (var e : entries) {
            String opKey = e.operation().toLowerCase(Locale.ROOT);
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

    /**
     * Parses a JSON object string into displayable label/value pairs, skipping nested objects and arrays.
     *
     * @param json serialized audit change object
     * @return list of {@code {label, value}} maps
     */
    static List<Map<String, String>> parseChanges(String json) {
        if (json == null || json.isBlank() || json.trim().equals("{}")) return List.of();
        var items = new ArrayList<Map<String, String>>();
        try (var parser = AUDIT_JSON.createParser(json)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return List.of();
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String key = parser.currentName();
                var token = parser.nextToken();
                if (token == null) break;
                String display = switch (token) {
                    case VALUE_TRUE -> "Yes";
                    case VALUE_FALSE -> "No";
                    case VALUE_NULL -> "None";
                    case START_OBJECT -> {
                        parser.skipChildren();
                        yield "{…}";
                    }
                    case START_ARRAY -> {
                        parser.skipChildren();
                        yield "[…]";
                    }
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

    /**
     * Maps a lowercase CRUD operation name to a past-tense UI badge label.
     *
     * @param op lowercase operation name (e.g. {@code "create"}, {@code "update"}, {@code "delete"})
     * @return human-readable past-tense label
     */
    private static String actionPastTense(String op) {
        return switch (op) {
            case "create" -> "Created";
            case "update" -> "Updated";
            case "replace" -> "Replaced";
            case "delete" -> "Deleted";
            default -> Wording.sentence(op);
        };
    }

    /**
     * Formats an ISO-8601 timestamp string in UTC for audit feeds, returning the raw input if
     * unparseable.
     *
     * @param raw ISO-8601 timestamp string
     * @return formatted UTC timestamp or original text
     */
    private static String formatTimestamp(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            return AUDIT_TIME.format(Instant.parse(raw)) + " UTC";
        } catch (Exception ignored) {
            return raw;
        }
    }

    /**
     * Escapes HTML special characters ({@code &}, {@code <}, {@code >}, {@code "}, {@code '}) for
     * safe interpolation into inline audit history fragments.
     *
     * @param text raw text (may be {@code null})
     * @return HTML-escaped string
     */
    private static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
