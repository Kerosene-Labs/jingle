package com.kerosenelabs.jingle;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Checked storage contract. Backends receive normalized input and return committed results. */
public interface Storage {
    /** Supported column value types for persistent resources. */
    enum Type { TEXT, INTEGER, BOOLEAN, UUID, EMAIL, URL, TIMESTAMP, DECIMAL }

    /**
     * Schema definition for a single stored column on a persistent resource.
     *
     * @param name         column name
     * @param type         column storage type
     * @param optional     whether the field may be omitted on creation
     * @param unique       whether values must be unique across rows
     * @param defaultValue default value applied on creation, or {@code null}
     * @param references   referenced persistent resource name for foreign keys, or {@code null}
     * @param choices      allowed string values for choice columns (empty for unrestricted columns)
     */
    record Column(String name, Type type, boolean optional, boolean unique, Object defaultValue, String references,
                  List<String> choices) {
        /** Normalizes {@code choices} to an immutable list. */
        public Column {
            choices = choices == null ? List.of() : List.copyOf(choices);
        }

        /**
         * Creates a column definition without restricted choice values.
         *
         * @param name         column name
         * @param type         column storage type
         * @param optional     whether the field may be omitted on creation
         * @param unique       whether values must be unique across rows
         * @param defaultValue default value applied on creation, or {@code null}
         * @param references   referenced persistent resource name, or {@code null}
         */
        public Column(String name, Type type, boolean optional, boolean unique, Object defaultValue, String references) {
            this(name, type, optional, unique, defaultValue, references, List.of());
        }
    }

    /**
     * Schema for a persistent resource. The generated UUID primary key is always named {@code id};
     * {@code columns} describes the remaining declared fields.
     *
     * @param name    resource name
     * @param table   pluralized SQL table name
     * @param web     whether the resource is marked {@code web}
     * @param columns stored non-key columns
     */
    record Model(String name, String table, boolean web, List<Column> columns) {
        /** Freezes {@code columns} as an immutable copy. */
        public Model {
            columns = List.copyOf(columns);
        }
    }

    /** Supported CRUD operations generated for persistent resources. */
    enum Operation { CREATE, FIND, LIST, UPDATE, REPLACE, DELETE }

    /**
     * Recorded audit log entry describing a committed mutation on a persistent resource.
     *
     * @param id          unique audit entry identifier
     * @param resource    persistent resource name
     * @param recordId    primary key of the affected record
     * @param operation   operation name
     * @param actor       authenticated actor identifier, or {@code null}
     * @param changesJson JSON-encoded field changes
     * @param createdAt   creation timestamp
     */
    record AuditEntry(String id, String resource, String recordId, String operation, String actor,
                      String changesJson, String createdAt) {}

    /**
     * Normalized storage execution request produced by binding HTTP inputs against a {@link Model}.
     *
     * @param model     target storage model
     * @param operation CRUD operation to execute
     * @param id        target record UUID for single-record operations, or {@code null}
     * @param fields    validated field values for write operations
     * @param after     pagination cursor UUID for {@link Operation#LIST}, or {@code null}
     * @param limit     maximum page size for {@link Operation#LIST}
     * @param actor     authenticated caller identity for audit logging, or {@code null}
     */
    record Call(Model model, Operation operation, UUID id, Map<String, Object> fields, UUID after, int limit,
                String actor) {
        /** Freezes {@code fields} as an immutable copy. */
        public Call {
            fields = Map.copyOf(fields);
        }

        /**
         * Creates a storage call without an explicit actor identity.
         *
         * @param model     target storage model
         * @param operation CRUD operation to execute
         * @param id        target record UUID, or {@code null}
         * @param fields    validated field values
         * @param after     pagination cursor UUID, or {@code null}
         * @param limit     maximum page size
         */
        public Call(Model model, Operation operation, UUID id, Map<String, Object> fields, UUID after, int limit) {
            this(model, operation, id, fields, after, limit, null);
        }
    }

    /** Outcome returned by a storage backend after executing a {@link Call}. */
    sealed interface Result {
        /**
         * Single persisted row returned by create, find, update, or replace.
         *
         * @param fields row column values keyed by field name
         */
        record Row(Map<String, Object> fields) implements Result {}

        /**
         * Paginated slice of rows returned by {@link Operation#LIST}.
         *
         * @param items rows in the current page
         * @param next  cursor token for the next page, or {@code null} when exhausted
         */
        record Page(List<Map<String, Object>> items, String next) implements Result {}

        /** Terminal status outcomes without a row payload. */
        enum Status implements Result { DELETED, MISSING, CONFLICT, UNAVAILABLE, FAILED }
    }

    /**
     * Executes a validated storage call against the configured backend.
     *
     * @param call normalized storage operation request
     * @return execution outcome
     */
    Result execute(Call call);
}
