package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Storage;
import org.jooq.Constraint;
import org.jooq.CreateTableElementListStep;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.conf.ParamType;
import org.jooq.conf.Settings;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.SQLDataType;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteException;
import org.sqlite.SQLiteOpenMode;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.jooq.SQLDialect.SQLITE;
import static org.jooq.impl.DSL.*;

public final class SqliteStorage implements Storage {
    private static final Field<String> ID = field(name("id"), String.class);
    private final String url;
    private final Map<String, Mapping> mappings;

    private record Mapping(Model model, Table<Record> table, List<Field<?>> fields) {}

    public SqliteStorage(Path file, List<Model> models) {
        url = "jdbc:sqlite:" + file.toAbsolutePath().normalize().toUri().toASCIIString();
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
        mappings = java.util.Collections.unmodifiableMap(all);
    }

    /** Create the entire initial schema atomically. Repeating against the same schema is safe. */
    public void initialize() throws IOException {
        if (mappings.isEmpty()) throw new IOException("Declare at least one persistent resource.");
        try (var db = open(true)) {
            context(db).transaction(tx -> {
                var sql = using(tx);
                var actual = schema(sql);
                if (actual.isEmpty()) {
                    for (var mapping : mappings.values()) create(sql, mapping).execute();
                } else {
                    verify(sql, actual);
                }
            });
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not initialize SQLite storage. Check the database path and permissions.", failure);
        } catch (SchemaMismatch failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    /** Open an existing configured file and refuse a schema that differs from the checked program. */
    public void validateSchema() throws IOException {
        try (var db = open(false)) {
            var sql = context(db);
            verify(sql, schema(sql));
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not open SQLite storage. Run 'jingle db-init' for this project first.", failure);
        } catch (SchemaMismatch failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    private void verify(DSLContext sql, Map<String, String> actual) {
        var expected = new LinkedHashMap<String, String>();
        for (var mapping : mappings.values()) {
            // SQLite stores the CREATE TABLE prefix in uppercase in sqlite_schema.
            expected.put(mapping.model().table(), create(sql, mapping).getSQL(ParamType.INLINED)
                    .replaceFirst("(?i)^create table ", "CREATE TABLE "));
        }
        if (!expected.equals(actual)) throw new SchemaMismatch();
    }

    private static Map<String, String> schema(DSLContext sql) {
        var name = field(name("name"), String.class);
        var definition = field(name("sql"), String.class);
        var schema = new LinkedHashMap<String, String>();
        for (var entry : sql.select(name, definition).from(table(name("sqlite_schema"))).fetch()) {
            if (!entry.value1().startsWith("sqlite_")) schema.put(entry.value1(), entry.value2());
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
            var field = field(columnName);
            var kind = function(name("typeof"), String.class, field);
            var valid = switch (column.type()) {
                case TEXT, UUID, EMAIL, URL, TIMESTAMP, DECIMAL -> kind.eq("text");
                case INTEGER -> kind.eq("integer");
                case BOOLEAN -> field(columnName, Long.class).in(0L, 1L);
            };
            ddl.constraint(check(column.optional() ? field.isNull().or(valid) : valid));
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
                case CREATE, REPLACE, DELETE -> sql.transactionResult(tx -> write(using(tx), mapping, call));
            };
        } catch (DataAccessException | SQLException failure) {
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
            }
            return Result.Status.FAILED;
        }
    }

    private static Result write(DSLContext sql, Mapping mapping, Call call) {
        if (call.operation() == Operation.DELETE) {
            return sql.deleteFrom(mapping.table()).where(ID.eq(call.id().toString())).execute() == 0
                    ? Result.Status.MISSING : Result.Status.DELETED;
        }
        var values = new LinkedHashMap<Field<?>, Object>();
        for (int i = 0; i < mapping.model().columns().size(); i++) {
            var column = mapping.model().columns().get(i);
            var value = call.fields().get(column.name());
            values.put(mapping.fields().get(i + 1), value instanceof Boolean b ? (b ? 1L : 0L) : value);
        }
        if (call.operation() == Operation.CREATE) {
            var id = UUID.randomUUID().toString();
            values.put(ID, id);
            sql.insertInto(mapping.table()).set(values).execute();
            return fetch(sql, mapping, id);
        }
        String id = call.id().toString();
        if (values.isEmpty()) return fetch(sql, mapping, id);
        return sql.update(mapping.table()).set(values).where(ID.eq(id)).execute() == 0
                ? Result.Status.MISSING : fetch(sql, mapping, id);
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
        return java.util.Collections.unmodifiableMap(fields);
    }

    private Connection open(boolean create) throws SQLException {
        var config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(1000);
        if (!create) config.resetOpenMode(SQLiteOpenMode.CREATE);
        return DriverManager.getConnection(url, config.toProperties());
    }

    private static DSLContext context(Connection db) {
        return using(db, SQLITE, new Settings().withExecuteLogging(false).withRenderFormatted(false));
    }

    private static final class SchemaMismatch extends RuntimeException {
        SchemaMismatch() { super("SQLite schema differs from this project's persistent resources."); }
    }
}
