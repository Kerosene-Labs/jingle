package com.kerosenelabs.jingle.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Converts decoded JSON response bodies and field values into Pebble view-model node maps
 * for {@code details.peb}, {@code content.peb}, and {@code collection_table.peb}.
 */
final class ValueNodeMapper {
    /** Utility class; not instantiable. */
    private ValueNodeMapper() {}

    /**
     * Converts a top-level response body map into either a list/table node (when the body wraps a
     * single collection key) or a key/value details node.
     *
     * @param body decoded response object
     * @return view-model node map
     */
    static Map<String, Object> bodyNode(Map<?, ?> body) {
        if (body.size() == 1 && body.values().iterator().next() instanceof Collection<?> items) {
            return listNode(items);
        }
        return detailsNode(body);
    }

    /**
     * Converts an arbitrary JSON-decoded value into a typed template node map.
     *
     * @param value decoded map, collection, boolean, scalar, or {@code null}
     * @return view-model node map
     */
    static Map<String, Object> valueNode(Object value) {
        if (value instanceof Map<?, ?> map) return map.isEmpty() ? noneNode() : detailsNode(map);
        if (value instanceof Collection<?> items) return listNode(items);
        if (value instanceof Boolean flag) return Map.of("kind", "plain", "text", flag ? "Yes" : "No");
        if (value == null || value.toString().isEmpty()) return noneNode();
        return Map.of("kind", "text", "text", value.toString());
    }

    /**
     * Converts a map into a labeled key/value details node.
     *
     * @param map object map to render
     * @return details view-model node
     */
    static Map<String, Object> detailsNode(Map<?, ?> map) {
        var rows = new ArrayList<Map<String, Object>>(map.size());
        map.forEach((key, value) -> rows.add(Map.of(
                "label", Wording.label(String.valueOf(key)),
                "value", valueNode(value))));
        return Map.of("kind", "details", "rows", rows);
    }

    /**
     * Returns the placeholder node representing an absent or empty value.
     *
     * @return {@code {kind: "none"}} node map
     */
    private static Map<String, Object> noneNode() {
        return Map.of("kind", "none");
    }

    /**
     * Converts a collection into an {@code emptyList}, {@code table} (when every element is a
     * non-empty map), or {@code list} view-model node.
     *
     * @param items collection of decoded JSON values
     * @return view-model node map
     */
    private static Map<String, Object> listNode(Collection<?> items) {
        if (items.isEmpty()) return Map.of("kind", "emptyList");
        if (items.stream().allMatch(item -> item instanceof Map<?, ?> map && !map.isEmpty())) {
            return tableNode(items);
        }
        return Map.of("kind", "list", "items", items.stream().map(ValueNodeMapper::valueNode).toList());
    }

    /**
     * Builds a tabular view-model node with unioned column headers across all object rows.
     *
     * @param rows non-empty collection of non-empty maps
     * @return table view-model node map
     */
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
}
