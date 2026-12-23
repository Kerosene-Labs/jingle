package com.kerosenelabs.jingle.orm;

import com.fasterxml.jackson.core.JsonFactory;
import com.kerosenelabs.jingle.Storage.AuditEntry;
import com.kerosenelabs.jingle.Storage.Call;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Table;
import org.jooq.impl.SQLDataType;

import java.io.IOException;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.noCondition;
import static org.jooq.impl.DSL.table;

/**
 * Manages the transactional {@code _jingle_audit_log} table for persistent resources.
 *
 * <p>Records mutations inside the caller's active JDBC transaction so an audit entry is written
 * if and only if the underlying record change commits. Payloads are serialized as flat JSON
 * objects.</p>
 */
final class AuditLogStore {
    private static final Table<?> TABLE = table(name("_jingle_audit_log"));
    private static final Field<String> ID = field(name("id"), String.class);
    private static final Field<String> RESOURCE = field(name("resource"), String.class);
    private static final Field<String> RECORD_ID = field(name("record_id"), String.class);
    private static final Field<String> OPERATION = field(name("operation"), String.class);
    private static final Field<String> ACTOR = field(name("actor"), String.class);
    private static final Field<String> CHANGES = field(name("changes_json"), String.class);
    private static final Field<String> CREATED_AT = field(name("created_at"), String.class);
    private static final JsonFactory JSON = new JsonFactory();

    /** Utility class; not instantiable. */
    private AuditLogStore() {}

    /**
     * Ensures the {@code _jingle_audit_log} table and its lookup index exist.
     *
     * @param sql active jOOQ context
     */
    static void ensureTable(DSLContext sql) {
        sql.createTableIfNotExists(TABLE)
                .column(ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(RESOURCE.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(RECORD_ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(OPERATION.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(ACTOR.getName(), SQLDataType.VARCHAR.nullable(true))
                .column(CHANGES.getName(), SQLDataType.CLOB.nullable(false))
                .column(CREATED_AT.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(ID)
                .execute();
        sql.createIndexIfNotExists(name("idx_jingle_audit_lookup"))
                .on(TABLE, RESOURCE, RECORD_ID, CREATED_AT)
                .execute();
    }

    /**
     * Appends an audit log entry inside the active transaction for {@code call}.
     *
     * @param sql      active transactional jOOQ context
     * @param call     storage mutation call being executed
     * @param recordId primary key UUID of the affected record
     * @param payload  field map recorded as {@code changes_json}
     */
    static void record(DSLContext sql, Call call, String recordId, Map<String, Object> payload) {
        sql.insertInto(TABLE)
                .set(ID, UUID.randomUUID().toString())
                .set(RESOURCE, call.model().name())
                .set(RECORD_ID, recordId)
                .set(OPERATION, call.operation().name())
                .set(ACTOR, call.actor())
                .set(CHANGES, encodeJson(payload))
                .set(CREATED_AT, Instant.now().toString())
                .execute();
    }

    /**
     * Reads recent audit entries newest-first, optionally filtered by resource and/or record ID.
     *
     * @param sql      active jOOQ context
     * @param resource optional resource name filter
     * @param recordId optional record UUID filter
     * @param limit    maximum number of entries (clamped to {@code 1..200}, defaulting to {@code 50})
     * @return immutable list of matching audit entries
     */
    static List<AuditEntry> read(DSLContext sql, String resource, String recordId, int limit) {
        int capped = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
        var condition = noCondition();
        if (resource != null && !resource.isBlank()) condition = condition.and(RESOURCE.eq(resource));
        if (recordId != null && !recordId.isBlank()) condition = condition.and(RECORD_ID.eq(recordId));
        return sql.select(ID, RESOURCE, RECORD_ID, OPERATION, ACTOR, CHANGES, CREATED_AT)
                .from(TABLE)
                .where(condition)
                .orderBy(CREATED_AT.desc(), ID.desc())
                .limit(capped)
                .fetch(row -> new AuditEntry(
                        row.get(ID), row.get(RESOURCE), row.get(RECORD_ID),
                        row.get(OPERATION), row.get(ACTOR), row.get(CHANGES),
                        row.get(CREATED_AT)));
    }

    /**
     * Serializes a flat field map into a JSON object string for {@code changes_json}.
     *
     * <p>Preserves JSON booleans, numeric values (via {@code toString()}), and nulls; all other
     * values are written as strings. Returns {@code "{}"} on serialization failure.</p>
     *
     * @param payload field map to serialize (may be {@code null})
     * @return JSON object representation
     */
    private static String encodeJson(Map<String, Object> payload) {
        var out = new StringWriter();
        try (var gen = JSON.createGenerator(out)) {
            gen.writeStartObject();
            if (payload != null) {
                for (var entry : payload.entrySet()) {
                    gen.writeFieldName(entry.getKey());
                    Object val = entry.getValue();
                    if (val == null) gen.writeNull();
                    else if (val instanceof Boolean b) gen.writeBoolean(b);
                    else if (val instanceof Number n) gen.writeNumber(n.toString());
                    else gen.writeString(String.valueOf(val));
                }
            }
            gen.writeEndObject();
        } catch (IOException e) {
            return "{}";
        }
        return out.toString();
    }
}
