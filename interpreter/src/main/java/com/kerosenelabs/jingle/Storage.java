package com.kerosenelabs.jingle;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Checked storage contract. Backends receive normalized input and return committed results. */
public interface Storage {
    enum Type { TEXT, INTEGER, BOOLEAN, UUID, EMAIL, URL, TIMESTAMP, DECIMAL }

    record Column(String name, Type type, boolean optional, boolean unique, Object defaultValue, String references,
                  List<String> choices) {
        public Column {
            choices = choices == null ? List.of() : List.copyOf(choices);
        }

        public Column(String name, Type type, boolean optional, boolean unique, Object defaultValue, String references) {
            this(name, type, optional, unique, defaultValue, references, List.of());
        }
    }

    /** The generated UUID primary key is always named id. Columns describe the remaining fields. */
    record Model(String name, String table, boolean web, List<Column> columns) {
        public Model {
            columns = List.copyOf(columns);
        }
    }

    enum Operation { CREATE, FIND, LIST, UPDATE, REPLACE, DELETE }

    record AuditEntry(String id, String resource, String recordId, String operation, String actor,
                      String changesJson, String createdAt) {}

    record Call(Model model, Operation operation, UUID id, Map<String, Object> fields, UUID after, int limit,
                String actor) {
        public Call {
            fields = Map.copyOf(fields);
        }

        public Call(Model model, Operation operation, UUID id, Map<String, Object> fields, UUID after, int limit) {
            this(model, operation, id, fields, after, limit, null);
        }
    }

    sealed interface Result {
        record Row(Map<String, Object> fields) implements Result {}
        record Page(List<Map<String, Object>> items, String next) implements Result {}
        enum Status implements Result { DELETED, MISSING, CONFLICT, UNAVAILABLE, FAILED }
    }

    Result execute(Call call);
}
