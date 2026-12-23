package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Storage.Model;
import org.jooq.DSLContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.table;

/**
 * Schema fingerprinting and JDBC/SQLite metadata introspection utilities used by {@link JdbcStorage}
 * to detect drift and verify synchronized tables.
 *
 * <p>Internal Jingle tables ({@code _jingle_*}) and SQLite system tables ({@code sqlite_*}) are
 * excluded from all introspected snapshots.</p>
 */
final class SchemaIntrospector {
    /** Utility class; not instantiable. */
    private SchemaIntrospector() {}

    /**
     * Computes a deterministic SHA-256 hex digest over all declared models, columns, constraints,
     * defaults, foreign keys, and choice lists.
     *
     * @param models ordered model collection
     * @return lowercase hexadecimal SHA-256 digest
     */
    static String digest(Collection<Model> models) {
        var canonical = new StringBuilder();
        for (var m : models) {
            canonical.append("model:").append(m.name()).append(':').append(m.table()).append('\n');
            for (var c : m.columns()) {
                canonical.append("  col:").append(c.name())
                        .append(':').append(c.type())
                        .append(':').append(c.optional())
                        .append(':').append(c.unique())
                        .append(':').append(c.defaultValue())
                        .append(':').append(c.references())
                        .append(':').append(c.choices())
                        .append('\n');
            }
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * Reads table DDL strings from {@code sqlite_schema}, excluding internal and system tables.
     *
     * @param sql active jOOQ context connected to SQLite
     * @return map of table name to {@code CREATE TABLE} SQL
     */
    static Map<String, String> sqliteSchema(DSLContext sql) {
        var nameField = field(name("name"), String.class);
        var definition = field(name("sql"), String.class);
        var schema = new LinkedHashMap<String, String>();
        for (var entry : sql.select(nameField, definition).from(table(name("sqlite_schema")))
                .where(field(name("type"), String.class).eq("table")).fetch()) {
            String tableName = entry.value1();
            if (!tableName.startsWith("sqlite_") && !tableName.startsWith("_jingle_")) {
                schema.put(tableName, entry.value2());
            }
        }
        return schema;
    }

    /**
     * Reads lowercase table-to-column sets via JDBC {@link DatabaseMetaData}, excluding internal tables.
     *
     * @param meta          JDBC metadata handle
     * @param catalog       connection catalog (may be {@code null})
     * @param schemaPattern connection schema pattern (may be {@code null})
     * @return map of lowercase table name to lowercase column-name set
     * @throws SQLException if metadata inspection fails
     */
    static Map<String, Set<String>> metadataSchema(DatabaseMetaData meta, String catalog, String schemaPattern)
            throws SQLException {
        var schema = new LinkedHashMap<String, Set<String>>();
        try (var tables = meta.getTables(catalog, schemaPattern, "%", new String[]{"TABLE"})) {
            while (tables.next()) {
                String tableName = tables.getString("TABLE_NAME");
                if (tableName.toLowerCase(Locale.ROOT).startsWith("_jingle_")) continue;
                var columns = new LinkedHashSet<String>();
                try (var cols = meta.getColumns(catalog, schemaPattern, tableName, "%")) {
                    while (cols.next()) {
                        columns.add(cols.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                    }
                }
                schema.put(tableName.toLowerCase(Locale.ROOT), columns);
            }
        }
        return schema;
    }
}
