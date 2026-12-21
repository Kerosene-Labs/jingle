package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Storage;
import com.kerosenelabs.jingle.project.ProjectConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jooq.Constraint;
import org.jooq.CreateTableElementListStep;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.Table;
import org.jooq.conf.ParamType;
import org.jooq.conf.Settings;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.SQLDataType;
import org.jooq.tools.jdbc.JDBCUtils;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteException;
import org.sqlite.SQLiteOpenMode;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.jooq.impl.DSL.*;

/**
 * JDBC-backed storage for persistent Jingle resources. Defaults to SQLite with strict
 * type checks and foreign keys; also accepts any JDBC server URL with a matching driver
 * on the classpath (for example PostgreSQL, MySQL, MariaDB, or H2).
 */
public final class JdbcStorage implements Storage, AutoCloseable {
    private static final Field<String> ID = field(name("id"), String.class);
    private final String url;
    private final String username;
    private final String password;
    private final SQLDialect dialect;
    private final Map<String, Mapping> mappings;
    private volatile HikariDataSource pool;

    private record Mapping(Model model, Table<Record> table, List<Field<?>> fields) {}

    /**
     * Resolve storage for a project: explicit {@code override} (file path or {@code jdbc:} URL),
     * otherwise {@code [database]} in {@code jingle.toml}, otherwise {@code PROJECT/jingle.sqlite}.
     */
    public static JdbcStorage open(Path project, Optional<String> override, List<Model> models) throws IOException {
        if (override.isPresent()) {
            String target = override.get();
            return target.startsWith("jdbc:")
                    ? new JdbcStorage(target, null, null, models)
                    : new JdbcStorage(Path.of(target), models);
        }
        var configured = ProjectConfig.load(project).database();
        if (configured.isPresent()) {
            var db = configured.get();
            return new JdbcStorage(db.url(), db.username(), db.password(), models);
        }
        return new JdbcStorage(project.resolve("jingle.sqlite"), models);
    }

    /** Open a local SQLite database file (the default backend). */
    public JdbcStorage(Path file, List<Model> models) {
        this("jdbc:sqlite:" + file.toAbsolutePath().normalize().toUri().toASCIIString(), null, null, models);
    }

    /** Open any JDBC database URL with optional credentials. */
    public JdbcStorage(String url, String username, String password, List<Model> models) {
        this.url = url;
        this.username = username;
        this.password = password;
        this.dialect = detectDialect(url);
        var all = new LinkedHashMap<String, Mapping>();
        for (var model : models) {
            var fields = new ArrayList<Field<?>>();
            fields.add(ID);
            for (var column : model.columns()) {
                fields.add(switch (column.type()) {
                    case TEXT, UUID, EMAIL, URL, TIMESTAMP, DECIMAL -> field(name(column.name()), String.class);
                    case INTEGER, BOOLEAN -> field(name(column.name()), Long.class);
                });
            }
            all.put(model.name(), new Mapping(model, table(name(model.table())), List.copyOf(fields)));
        }
        mappings = Collections.unmodifiableMap(all);
    }

    /** Returns the user & session store backed by this same database connection/pool. */
    public AuthStore auth() {
        return new AuthStore(this);
    }

    Connection openConnection(boolean create) throws SQLException {
        return open(create);
    }

    DSLContext dsl(Connection db) {
        return context(db);
    }

    public SQLDialect dialect() {
        return dialect;
    }

    private static SQLDialect detectDialect(String url) {
        if (url.startsWith("jdbc:sqlite:")) return SQLDialect.SQLITE;
        var detected = JDBCUtils.dialect(url);
        return detected == null ? SQLDialect.DEFAULT : detected;
    }

    private boolean isSqlite() {
        return dialect == SQLDialect.SQLITE;
    }

    /** Create the entire initial schema atomically. Repeating against the same schema is safe. */
    public void initialize() throws IOException {
        if (mappings.isEmpty()) throw new IOException("Declare at least one persistent resource.");
        try (var db = open(true)) {
            context(db).transaction(tx -> {
                var sql = using(tx);
                if (isSqlite()) {
                    var actual = sqliteSchema(sql);
                    if (actual.isEmpty()) {
                        for (var mapping : mappings.values()) create(sql, mapping).execute();
                    } else {
                        verifySqlite(sql, actual);
                    }
                } else {
                    var actual = metadataSchema(db.getMetaData(), db.getCatalog(), db.getSchema());
                    if (actual.isEmpty()) {
                        for (var mapping : mappings.values()) create(sql, mapping).execute();
                    } else {
                        verifyMetadata(actual);
                    }
                }
                ensureAuditTable(sql);
            });
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not initialize database storage. Check the connection settings and permissions.", failure);
        } catch (SchemaMismatch failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    /** Open an existing database and refuse a schema that differs from the checked program. */
    public void validateSchema() throws IOException {
        try (var db = open(false)) {
            var sql = context(db);
            if (isSqlite()) {
                verifySqlite(sql, sqliteSchema(sql));
            } else {
                verifyMetadata(metadataSchema(db.getMetaData(), db.getCatalog(), db.getSchema()));
            }
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not open database storage. Run 'jingle db-init' for this project first.", failure);
        } catch (SchemaMismatch failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    private void verifySqlite(DSLContext sql, Map<String, String> actual) {
        var expected = new LinkedHashMap<String, String>();
        for (var mapping : mappings.values()) {
            // SQLite stores the CREATE TABLE prefix in uppercase in sqlite_schema.
            expected.put(mapping.model().table(), create(sql, mapping).getSQL(ParamType.INLINED)
                    .replaceFirst("(?i)^create table ", "CREATE TABLE "));
        }
        if (!expected.equals(actual)) throw new SchemaMismatch();
    }

    private void verifyMetadata(Map<String, Set<String>> actual) {
        var expected = new LinkedHashMap<String, Set<String>>();
        for (var mapping : mappings.values()) {
            var columns = new LinkedHashSet<String>();
            columns.add("id");
            for (var column : mapping.model().columns()) {
                columns.add(column.name().toLowerCase(Locale.ROOT));
            }
            expected.put(mapping.model().table().toLowerCase(Locale.ROOT), columns);
        }
        if (!expected.equals(actual)) throw new SchemaMismatch();
    }

    private static Map<String, String> sqliteSchema(DSLContext sql) {
        var name = field(name("name"), String.class);
        var definition = field(name("sql"), String.class);
        var schema = new LinkedHashMap<String, String>();
        for (var entry : sql.select(name, definition).from(table(name("sqlite_schema"))).fetch()) {
            String tableName = entry.value1();
            if (!tableName.startsWith("sqlite_") && !tableName.startsWith("_jingle_")) {
                schema.put(tableName, entry.value2());
            }
        }
        return schema;
    }

    private static Map<String, Set<String>> metadataSchema(DatabaseMetaData meta, String catalog, String schemaPattern)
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

    private CreateTableElementListStep create(DSLContext sql, Mapping mapping) {
        var ddl = sql.createTable(name(mapping.model().table()))
                .column(ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(ID);
        for (var column : mapping.model().columns()) {
            var columnName = name(column.name());
            var type = switch (column.type()) {
                case TEXT, UUID, EMAIL, URL, TIMESTAMP, DECIMAL -> column.defaultValue() == null ? SQLDataType.VARCHAR
                        : SQLDataType.VARCHAR.defaultValue((String) column.defaultValue());
                case INTEGER -> column.defaultValue() == null ? SQLDataType.BIGINT
                        : SQLDataType.BIGINT.defaultValue((Long) column.defaultValue());
                case BOOLEAN -> column.defaultValue() == null ? SQLDataType.BIGINT
                        : SQLDataType.BIGINT.defaultValue(Boolean.TRUE.equals(column.defaultValue()) ? 1L : 0L);
            };
            ddl.column(columnName, type.nullable(column.optional()));
            if (column.unique()) ddl.unique(columnName);
            if (isSqlite()) {
                var field = field(columnName);
                var kind = function(name("typeof"), String.class, field);
                var valid = switch (column.type()) {
                    case TEXT, UUID, EMAIL, URL, TIMESTAMP, DECIMAL -> kind.eq("text");
                    case INTEGER -> kind.eq("integer");
                    case BOOLEAN -> field(columnName, Long.class).in(0L, 1L);
                };
                ddl.constraint(check(column.optional() ? field.isNull().or(valid) : valid));
            } else if (column.type() == Type.BOOLEAN) {
                var field = field(columnName);
                var valid = field(columnName, Long.class).in(0L, 1L);
                ddl.constraint(check(column.optional() ? field.isNull().or(valid) : valid));
            }
            if (!column.choices().isEmpty()) {
                var field = field(columnName, String.class);
                var valid = field.in(column.choices());
                ddl.constraint(check(column.optional() ? field.isNull().or(valid) : valid));
            }
            if (column.references() != null) {
                var other = mappings.get(column.references());
                Constraint fk = foreignKey(columnName).references(name(other.model().table()), name("id"))
                        .onDeleteRestrict();
                ddl.constraint(fk);
            }
        }
        return ddl;
    }

    @Override
    public Result execute(Call call) {
        var mapping = mappings.get(call.model().name());
        try (var db = open(false)) {
            var sql = context(db);
            return switch (call.operation()) {
                case FIND -> fetch(sql, mapping, call.id().toString());
                case LIST -> page(sql, mapping, call);
                case CREATE, UPDATE, REPLACE, DELETE -> sql.transactionResult(tx -> write(using(tx), mapping, call));
            };
        } catch (DataAccessException | SQLException failure) {
            return classifyFailure(failure);
        }
    }

    private static Result.Status classifyFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLiteException sqlite) {
                return switch (sqlite.getResultCode()) {
                    case SQLITE_CONSTRAINT_UNIQUE, SQLITE_CONSTRAINT_PRIMARYKEY, SQLITE_CONSTRAINT_FOREIGNKEY,
                         SQLITE_CONSTRAINT_TRIGGER -> Result.Status.CONFLICT;
                    case SQLITE_BUSY, SQLITE_BUSY_RECOVERY, SQLITE_BUSY_SNAPSHOT, SQLITE_BUSY_TIMEOUT,
                         SQLITE_LOCKED, SQLITE_CANTOPEN, SQLITE_READONLY -> Result.Status.UNAVAILABLE;
                    default -> Result.Status.FAILED;
                };
            }
            if (cause instanceof SQLException sqlEx && sqlEx.getSQLState() != null) {
                String state = sqlEx.getSQLState();
                if (state.startsWith("23")) return Result.Status.CONFLICT;
                if (state.startsWith("08") || state.equals("40001") || state.equals("55P03") || state.equals("57P03")) {
                    return Result.Status.UNAVAILABLE;
                }
            }
        }
        return Result.Status.FAILED;
    }

    private static final org.jooq.Table<?> AUDIT_TABLE = table(name("_jingle_audit_log"));
    private static final Field<String> AUDIT_ID = field(name("id"), String.class);
    private static final Field<String> AUDIT_RESOURCE = field(name("resource"), String.class);
    private static final Field<String> AUDIT_RECORD_ID = field(name("record_id"), String.class);
    private static final Field<String> AUDIT_OPERATION = field(name("operation"), String.class);
    private static final Field<String> AUDIT_ACTOR = field(name("actor"), String.class);
    private static final Field<String> AUDIT_CHANGES = field(name("changes_json"), String.class);
    private static final Field<String> AUDIT_CREATED_AT = field(name("created_at"), String.class);
    private static final com.fasterxml.jackson.core.JsonFactory JSON = new com.fasterxml.jackson.core.JsonFactory();

    private static void ensureAuditTable(DSLContext sql) {
        sql.createTableIfNotExists(AUDIT_TABLE)
                .column(AUDIT_ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(AUDIT_RESOURCE.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(AUDIT_RECORD_ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(AUDIT_OPERATION.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(AUDIT_ACTOR.getName(), SQLDataType.VARCHAR.nullable(true))
                .column(AUDIT_CHANGES.getName(), SQLDataType.CLOB.nullable(false))
                .column(AUDIT_CREATED_AT.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(AUDIT_ID)
                .execute();
    }

    private static String encodeJson(Map<String, Object> payload) {
        var out = new java.io.StringWriter();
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

    private static void recordAudit(DSLContext sql, Call call, String recordId, Map<String, Object> payload) {
        ensureAuditTable(sql);
        sql.insertInto(AUDIT_TABLE)
                .set(AUDIT_ID, UUID.randomUUID().toString())
                .set(AUDIT_RESOURCE, call.model().name())
                .set(AUDIT_RECORD_ID, recordId)
                .set(AUDIT_OPERATION, call.operation().name())
                .set(AUDIT_ACTOR, call.actor())
                .set(AUDIT_CHANGES, encodeJson(payload))
                .set(AUDIT_CREATED_AT, java.time.Instant.now().toString())
                .execute();
    }

    /** Returns recent audit log entries newest-first, optionally filtered by resource and/or record ID. */
    public List<AuditEntry> auditLog(String resource, String recordId, int limit) throws IOException {
        int capped = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
        try (var db = open(false)) {
            var sql = context(db);
            ensureAuditTable(sql);
            var condition = noCondition();
            if (resource != null && !resource.isBlank()) condition = condition.and(AUDIT_RESOURCE.eq(resource));
            if (recordId != null && !recordId.isBlank()) condition = condition.and(AUDIT_RECORD_ID.eq(recordId));
            return sql.select(AUDIT_ID, AUDIT_RESOURCE, AUDIT_RECORD_ID, AUDIT_OPERATION,
                            AUDIT_ACTOR, AUDIT_CHANGES, AUDIT_CREATED_AT)
                    .from(AUDIT_TABLE)
                    .where(condition)
                    .orderBy(AUDIT_CREATED_AT.desc(), AUDIT_ID.desc())
                    .limit(capped)
                    .fetch(row -> new AuditEntry(
                            row.get(AUDIT_ID), row.get(AUDIT_RESOURCE), row.get(AUDIT_RECORD_ID),
                            row.get(AUDIT_OPERATION), row.get(AUDIT_ACTOR), row.get(AUDIT_CHANGES),
                            row.get(AUDIT_CREATED_AT)));
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not read audit log.", failure);
        }
    }

    private static Result write(DSLContext sql, Mapping mapping, Call call) {
        if (call.operation() == Operation.DELETE) {
            String id = call.id().toString();
            int deleted = sql.deleteFrom(mapping.table()).where(ID.eq(id)).execute();
            if (deleted == 0) return Result.Status.MISSING;
            recordAudit(sql, call, id, Map.of());
            return Result.Status.DELETED;
        }
        boolean partial = call.operation() == Operation.UPDATE;
        var values = new LinkedHashMap<Field<?>, Object>();
        for (int i = 0; i < mapping.model().columns().size(); i++) {
            var column = mapping.model().columns().get(i);
            if (partial && !call.fields().containsKey(column.name())) continue;
            var value = call.fields().get(column.name());
            values.put(mapping.fields().get(i + 1), value instanceof Boolean b ? (b ? 1L : 0L) : value);
        }
        if (call.operation() == Operation.CREATE) {
            var id = UUID.randomUUID().toString();
            values.put(ID, id);
            sql.insertInto(mapping.table()).set(values).execute();
            recordAudit(sql, call, id, call.fields());
            return fetch(sql, mapping, id);
        }
        String id = call.id().toString();
        if (values.isEmpty()) return fetch(sql, mapping, id);
        int updated = sql.update(mapping.table()).set(values).where(ID.eq(id)).execute();
        if (updated == 0) return Result.Status.MISSING;
        recordAudit(sql, call, id, call.fields());
        return fetch(sql, mapping, id);
    }

    private static Result fetch(DSLContext sql, Mapping mapping, String id) {
        return sql.select(mapping.fields()).from(mapping.table()).where(ID.eq(id)).fetchOptional()
                .<Result>map(row -> new Result.Row(fields(mapping, row))).orElse(Result.Status.MISSING);
    }

    private static Result.Page page(DSLContext sql, Mapping mapping, Call call) {
        var condition = call.after() == null ? noCondition() : ID.gt(call.after().toString());
        var rows = sql.select(mapping.fields()).from(mapping.table()).where(condition)
                .orderBy(ID).limit(call.limit() + 1).fetch();
        var items = new ArrayList<Map<String, Object>>();
        int remaining = 1_048_576;
        for (Record row : rows) {
            if (items.size() == call.limit()) break;
            var fields = fields(mapping, row);
            remaining -= fields.values().stream().filter(String.class::isInstance).map(String.class::cast)
                    .mapToInt(String::length).sum();
            if (remaining < 0 && !items.isEmpty()) break;
            items.add(fields);
        }
        String next = rows.size() > items.size() ? (String) items.getLast().get("id") : null;
        return new Result.Page(List.copyOf(items), next);
    }

    private static Map<String, Object> fields(Mapping mapping, Record row) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", row.get(ID));
        for (var column : mapping.model().columns()) {
            Object value = row.get(column.name());
            if (value == null) continue;
            fields.put(column.name(), column.type() == Type.BOOLEAN ? ((Long) value) != 0L : value);
        }
        return Collections.unmodifiableMap(fields);
    }

    private Connection open(boolean create) throws SQLException {
        if (isSqlite()) {
            var config = new SQLiteConfig();
            config.enforceForeignKeys(true);
            config.setBusyTimeout(1000);
            if (!create) config.resetOpenMode(SQLiteOpenMode.CREATE);
            return DriverManager.getConnection(url, config.toProperties());
        }
        return dataSource().getConnection();
    }

    private HikariDataSource dataSource() {
        var existing = pool;
        if (existing != null) return existing;
        synchronized (this) {
            if (pool == null) {
                var config = new HikariConfig();
                config.setJdbcUrl(url);
                if (username != null) config.setUsername(username);
                if (password != null) config.setPassword(password);
                config.setMaximumPoolSize(10);
                config.setConnectionTimeout(5_000L);
                config.setPoolName("jingle-" + dialect.name().toLowerCase(Locale.ROOT));
                pool = new HikariDataSource(config);
            }
            return pool;
        }
    }

    @Override
    public void close() {
        HikariDataSource current;
        synchronized (this) {
            current = pool;
            pool = null;
        }
        if (current != null) current.close();
    }

    private DSLContext context(Connection db) {
        return using(db, dialect, new Settings().withExecuteLogging(false).withRenderFormatted(false));
    }

    private static final class SchemaMismatch extends RuntimeException {
        SchemaMismatch() { super("Database schema differs from this project's persistent resources."); }
    }
}
