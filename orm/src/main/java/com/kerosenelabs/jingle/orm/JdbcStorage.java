package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Storage;
import com.kerosenelabs.jingle.dependencies.Dependencies;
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

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.jooq.impl.DSL.*;

/**
 * JDBC-backed storage for persistent Jingle resources. Defaults to SQLite with strict
 * type checks and foreign keys; also accepts any JDBC server URL with a matching driver
 * on the classpath or in {@code jingle.toml} {@code [dependencies]}.
 */
public final class JdbcStorage implements Storage, AutoCloseable {
    static {
        configurePrivateSqliteTmpDir();
    }

    private static final List<String> UNSAFE_JDBC_TOKENS = List.of(
            "allowloadlocalinfile", "allowurlinlocalinfile", "allowloadlocalinfileinpath",
            "autodeserialize", "queryinterceptors", "statementinterceptors",
            "detectcustomcollations", "serverstatusdiffinterceptor",
            ";init=", "runscript", "socketfactory", "authenticationplugin",
            "loggerfile", "loggerclass", " trace_level_system_out");

    private static final Field<String> ID = field(name("id"), String.class);
    private static final Table<?> SCHEMA_META = table(name("_jingle_schema_meta"));
    private static final Field<String> META_KEY = field(name("meta_key"), String.class);
    private static final Field<String> META_VALUE = field(name("meta_value"), String.class);
    private static final String SCHEMA_DIGEST_KEY = "schema_digest";

    private final String url;
    private final String username;
    private final String password;
    private final SQLDialect dialect;
    private final Path sqliteFile;
    private final ClassLoader driverLoader;
    private final Map<String, Mapping> mappings;
    private volatile HikariDataSource pool;
    private volatile boolean auditReady;

    /**
     * Inspection status for a single declared resource table.
     *
     * @param name           resource model name
     * @param table          backing SQL table name
     * @param rows           current row count ({@code 0} when missing)
     * @param missing        {@code true} if the table does not yet exist
     * @param missingColumns declared columns absent from the physical table
     * @param retiredColumns physical columns no longer declared on the model
     */
    public record TableStatus(String name, String table, long rows, boolean missing,
                              List<String> missingColumns, List<String> retiredColumns) {}

    /**
     * Metadata describing a saved portable JSON backup file.
     *
     * @param file       backup file path
     * @param bytes      file size in bytes
     * @param modifiedAt ISO-8601 last-modified timestamp
     */
    public record BackupInfo(Path file, long bytes, String modifiedAt) {}

    /**
     * Overall schema and backup status returned by {@link #status()}.
     *
     * @param activeTables   status of every declared resource table
     * @param retiredTables  existing tables no longer declared in the project
     * @param pendingActions human-readable schema additions required to match the program
     * @param backups        available backups sorted newest-first
     */
    public record DbStatus(List<TableStatus> activeTables, List<String> retiredTables,
                           List<String> pendingActions, List<BackupInfo> backups) {}

    /**
     * Summary of a {@link #sync(boolean)} operation.
     *
     * @param dryRun     {@code true} if no schema changes were applied
     * @param backupFile safety backup created prior to syncing, or {@code null}
     * @param actions    applied or planned DDL actions
     */
    public record SyncResult(boolean dryRun, Path backupFile, List<String> actions) {}

    /**
     * Pairs a resource {@link Model} with its jOOQ {@link Table} and ordered {@link Field} list
     * (always starting with {@code id}).
     *
     * @param model  declared storage model
     * @param table  jOOQ table handle
     * @param fields ordered column fields starting with {@code id}
     */
    private record Mapping(Model model, Table<Record> table, List<Field<?>> fields) {}

    /**
     * Sets {@code org.sqlite.tmpdir} to an owner-only directory so sqlite-jdbc extracts native
     * libraries into a private path rather than a shared world-writable temp folder.
     */
    private static void configurePrivateSqliteTmpDir() {
        if (System.getProperty("org.sqlite.tmpdir") != null) return;
        try {
            Path preferred = Path.of(System.getProperty("user.home", "."), ".jingle", "tmp");
            Files.createDirectories(preferred);
            restrictPermissions(preferred, true);
            if (Files.isWritable(preferred)) {
                System.setProperty("org.sqlite.tmpdir", preferred.toString());
                return;
            }
        } catch (Exception ignored) {
            // Fall back to an isolated owner-only temp directory when user.home is read-only.
        }
        try {
            Path isolated = Files.createTempDirectory("jingle-sqlite-");
            restrictPermissions(isolated, true);
            isolated.toFile().deleteOnExit();
            System.setProperty("org.sqlite.tmpdir", isolated.toString());
        } catch (Exception ignored) {
            // Keep sqlite-jdbc default if temporary directory creation is unavailable.
        }
    }

    /**
     * Resolve storage for a project: explicit {@code override} (file path or {@code jdbc:} URL),
     * otherwise {@code [database]} in {@code jingle.toml}, otherwise {@code JINGLE_DATABASE_URL},
     * otherwise {@code PROJECT/jingle.sqlite}.
     *
     * @param project  project root directory
     * @param override optional explicit file path or {@code jdbc:} URL override
     * @param models   declared persistent resource models
     * @return configured {@link JdbcStorage} instance
     * @throws IOException if project config loading, dependency resolution, or JDBC URL validation fails
     */
    public static JdbcStorage open(Path project, Optional<String> override, List<Model> models) throws IOException {
        ClassLoader loader = resolveProjectClassLoader(project);
        String envUser = nonBlank(System.getenv("JINGLE_DATABASE_USERNAME"), System.getenv("JINGLE_DATABASE_USER"));
        String envPass = System.getenv("JINGLE_DATABASE_PASSWORD");
        if (override.isPresent()) {
            String target = override.get();
            if (target.startsWith("jdbc:")) {
                validateJdbcUrl(target);
                return new JdbcStorage(null, target, envUser, envPass, models, loader);
            }
            return new JdbcStorage(Path.of(target), models);
        }
        var configured = ProjectConfig.load(project).database();
        if (configured.isPresent()) {
            var db = configured.get();
            validateJdbcUrl(db.url());
            String user = db.username() != null ? db.username() : envUser;
            String pass = db.password() != null ? db.password() : envPass;
            return new JdbcStorage(null, db.url(), user, pass, models, loader);
        }
        String envUrl = System.getenv("JINGLE_DATABASE_URL");
        if (envUrl != null && !envUrl.isBlank()) {
            if (envUrl.startsWith("jdbc:")) {
                validateJdbcUrl(envUrl);
                return new JdbcStorage(null, envUrl, envUser, envPass, models, loader);
            }
            return new JdbcStorage(Path.of(envUrl), models);
        }
        return new JdbcStorage(project.resolve("jingle.sqlite"), models);
    }

    /**
     * Returns {@code primary} if non-null and non-blank, otherwise {@code fallback} if non-null and
     * non-blank, or {@code null}.
     *
     * @param primary  preferred environment variable value
     * @param fallback fallback environment variable value
     * @return first non-blank value, or {@code null}
     */
    private static String nonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) return primary;
        if (fallback != null && !fallback.isBlank()) return fallback;
        return null;
    }

    /**
     * Resolves a {@link ClassLoader} including project-declared JDBC driver dependencies when
     * {@code resources/} exists under {@code project}; otherwise returns this class's loader.
     *
     * @param project project root directory
     * @return class loader for JDBC driver discovery
     * @throws IOException if project dependency resolution fails
     */
    private static ClassLoader resolveProjectClassLoader(Path project) throws IOException {
        Path root = project.toAbsolutePath().normalize();
        if (Files.isDirectory(root.resolve("resources"), LinkOption.NOFOLLOW_LINKS)) {
            return new Dependencies(project).classLoader();
        }
        return JdbcStorage.class.getClassLoader();
    }

    /**
     * Validates that {@code url} is a {@code jdbc:} URL free of known unsafe driver parameters.
     *
     * @param url JDBC connection string
     * @throws IOException if the URL is null, malformed, or contains a disallowed parameter
     */
    public static void validateJdbcUrl(String url) throws IOException {
        if (url == null || !url.startsWith("jdbc:") || url.length() <= "jdbc:".length()) {
            throw new IOException("Expected a valid jdbc: connection URL.");
        }
        String lower = url.toLowerCase(Locale.ROOT);
        for (String forbidden : UNSAFE_JDBC_TOKENS) {
            if (lower.contains(forbidden.trim())) {
                throw new IOException("Rejected unsafe JDBC URL parameter in database configuration.");
            }
        }
    }

    /**
     * Opens a local SQLite database file (the default backend).
     *
     * @param file   SQLite database file path
     * @param models declared persistent resource models
     */
    public JdbcStorage(Path file, List<Model> models) {
        this(file.toAbsolutePath().normalize(),
                "jdbc:sqlite:" + file.toAbsolutePath().normalize().toUri().toASCIIString(),
                null, null, models, JdbcStorage.class.getClassLoader());
    }

    /**
     * Opens any JDBC database URL with optional credentials using the default class loader.
     *
     * @param url      JDBC connection URL
     * @param username optional database username
     * @param password optional database password
     * @param models   declared persistent resource models
     */
    public JdbcStorage(String url, String username, String password, List<Model> models) {
        this(null, url, username, password, models, JdbcStorage.class.getClassLoader());
    }

    /**
     * Opens any JDBC database URL with an explicit driver {@link ClassLoader}.
     *
     * @param url          JDBC connection URL
     * @param username     optional database username
     * @param password     optional database password
     * @param models       declared persistent resource models
     * @param driverLoader optional class loader for external JDBC drivers
     */
    public JdbcStorage(String url, String username, String password, List<Model> models, ClassLoader driverLoader) {
        this(null, url, username, password, models,
                driverLoader == null ? JdbcStorage.class.getClassLoader() : driverLoader);
    }

    /**
     * Initializes immutable model-to-table mappings and detects the SQL dialect from {@code url}.
     *
     * @param sqliteFile   normalized SQLite file path, or {@code null} for server JDBC URLs
     * @param url          JDBC connection URL
     * @param username     optional database username
     * @param password     optional database password
     * @param models       declared persistent resource models
     * @param driverLoader class loader used to discover external JDBC drivers
     */
    private JdbcStorage(Path sqliteFile, String url, String username, String password, List<Model> models,
                        ClassLoader driverLoader) {
        this.sqliteFile = sqliteFile;
        this.url = url;
        this.username = username;
        this.password = password;
        this.driverLoader = driverLoader;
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

    /**
     * Returns the user and session store backed by this same database connection or pool.
     *
     * @return {@link AuthStore} bound to this storage instance
     */
    public AuthStore auth() {
        return new AuthStore(this);
    }

    /**
     * Returns whether the backing database exists (always {@code true} for non-SQLite URLs).
     *
     * @return {@code true} if the storage target exists
     */
    public boolean exists() {
        return sqliteFile == null || Files.isRegularFile(sqliteFile);
    }

    /**
     * Opens a JDBC connection for internal store collaborators.
     *
     * @param create whether to allow creating a missing SQLite database file
     * @return open JDBC connection
     * @throws SQLException if connecting fails
     */
    Connection openConnection(boolean create) throws SQLException {
        return open(create);
    }

    /**
     * Wraps {@code db} in a jOOQ {@link DSLContext} configured for this storage dialect.
     *
     * @param db active JDBC connection
     * @return jOOQ context
     */
    DSLContext dsl(Connection db) {
        return context(db);
    }

    /**
     * Returns the detected jOOQ SQL dialect for this storage backend.
     *
     * @return SQL dialect
     */
    public SQLDialect dialect() {
        return dialect;
    }

    /**
     * Detects the jOOQ {@link SQLDialect} corresponding to {@code url}.
     *
     * @param url JDBC connection URL
     * @return detected dialect, defaulting to {@link SQLDialect#DEFAULT} when unrecognized
     */
    private static SQLDialect detectDialect(String url) {
        if (url.startsWith("jdbc:sqlite:")) return SQLDialect.SQLITE;
        var detected = JDBCUtils.dialect(url);
        return detected == null ? SQLDialect.DEFAULT : detected;
    }

    /**
     * Returns whether this storage backend uses SQLite.
     *
     * @return {@code true} when {@link #dialect} is {@link SQLDialect#SQLITE}
     */
    private boolean isSqlite() {
        return dialect == SQLDialect.SQLITE;
    }

    /**
     * Topologically orders mappings so referenced parent tables always precede referencing child tables.
     *
     * @return dependency-ordered list of table mappings
     */
    private List<Mapping> orderedMappings() {
        var ordered = new ArrayList<Mapping>(mappings.size());
        var visited = new LinkedHashSet<String>();
        var visiting = new LinkedHashSet<String>();
        for (String name : mappings.keySet()) {
            visitMapping(name, visited, visiting, ordered);
        }
        return ordered;
    }

    /**
     * Depth-first helper for {@link #orderedMappings()} that skips self-references and cycles by
     * tracking currently active nodes in {@code visiting}.
     *
     * @param name     model name currently being visited
     * @param visited  models already emitted into {@code ordered}
     * @param visiting models currently on the recursion stack
     * @param ordered  output list receiving mappings in parent-first order
     */
    private void visitMapping(String name, Set<String> visited, Set<String> visiting, List<Mapping> ordered) {
        if (visited.contains(name)) return;
        var mapping = mappings.get(name);
        if (mapping == null) return;
        if (!visiting.add(name)) return; // Self-references or cycles keep declaration order.
        for (var column : mapping.model().columns()) {
            if (column.references() != null && !column.references().equals(name)) {
                visitMapping(column.references(), visited, visiting, ordered);
            }
        }
        visiting.remove(name);
        visited.add(name);
        ordered.add(mapping);
    }

    /**
     * Creates the entire initial schema atomically, along with {@code _jingle_audit_log},
     * {@code _jingle_users}, and {@code _jingle_sessions}. Repeating against the same schema is safe.
     *
     * @throws IOException if no models are declared, the JDBC URL is unsafe, the existing schema
     *                     differs, or DDL execution fails
     */
    public void initialize() throws IOException {
        if (mappings.isEmpty()) throw new IOException("Declare at least one persistent resource.");
        validateJdbcUrl(url);
        try (var db = open(true)) {
            context(db).transaction(tx -> {
                var sql = using(tx);
                if (isSqlite()) {
                    var actual = SchemaIntrospector.sqliteSchema(sql);
                    if (actual.isEmpty()) {
                        for (var mapping : orderedMappings()) create(sql, mapping).execute();
                    } else {
                        verifyOrSyncedSqlite(db, sql, actual);
                    }
                } else {
                    var actual = SchemaIntrospector.metadataSchema(db.getMetaData(), db.getCatalog(), db.getSchema());
                    if (actual.isEmpty()) {
                        for (var mapping : orderedMappings()) create(sql, mapping).execute();
                    } else {
                        verifyOrSyncedMetadata(db, sql, actual);
                    }
                }
                AuditLogStore.ensureTable(sql);
                AuthStore.ensureTables(sql);
            });
            auditReady = true;
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not initialize database storage. Check the connection settings and permissions.", failure);
        } catch (SchemaMismatch failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    /**
     * Opens an existing database and refuses a schema that differs from the checked program (unless
     * it matches the recorded synced digest and contains all declared columns).
     *
     * @throws IOException if the URL is unsafe, the database cannot be opened, or the schema differs
     */
    public void validateSchema() throws IOException {
        validateJdbcUrl(url);
        try (var db = open(false)) {
            var sql = context(db);
            if (isSqlite()) {
                verifyOrSyncedSqlite(db, sql, SchemaIntrospector.sqliteSchema(sql));
            } else {
                verifyOrSyncedMetadata(db, sql, SchemaIntrospector.metadataSchema(db.getMetaData(), db.getCatalog(), db.getSchema()));
            }
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not open database storage. Run 'jingle db-init' for this project first.", failure);
        } catch (SchemaMismatch failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    /**
     * Verifies SQLite DDL matches expected {@code CREATE TABLE} statements or the recorded synced
     * schema digest.
     *
     * @param db     active JDBC connection
     * @param sql    active jOOQ context
     * @param actual introspected {@code sqlite_schema} table DDL map
     * @throws SQLException   if fallback metadata inspection fails
     * @throws SchemaMismatch if neither exact DDL nor synced digest matches
     */
    private void verifyOrSyncedSqlite(Connection db, DSLContext sql, Map<String, String> actual) throws SQLException {
        var expected = new LinkedHashMap<String, String>();
        for (var mapping : mappings.values()) {
            expected.put(mapping.model().table(), create(sql, mapping).getSQL(ParamType.INLINED)
                    .replaceFirst("(?i)^create table ", "CREATE TABLE "));
        }
        if (expected.equals(actual)) return;
        if (matchesSyncedDigest(db, sql, existingColumnsByTable(db, sql))) return;
        throw new SchemaMismatch();
    }

    /**
     * Verifies JDBC metadata table/column sets match declared models or the recorded synced digest.
     *
     * @param db     active JDBC connection
     * @param sql    active jOOQ context
     * @param actual introspected lowercase table-to-column map
     * @throws SQLException   if fallback metadata inspection fails
     * @throws SchemaMismatch if neither exact columns nor synced digest matches
     */
    private void verifyOrSyncedMetadata(Connection db, DSLContext sql, Map<String, Set<String>> actual) throws SQLException {
        var expected = new LinkedHashMap<String, Set<String>>();
        for (var mapping : mappings.values()) {
            var columns = new LinkedHashSet<String>();
            columns.add("id");
            for (var column : mapping.model().columns()) {
                columns.add(column.name().toLowerCase(Locale.ROOT));
            }
            expected.put(mapping.model().table().toLowerCase(Locale.ROOT), columns);
        }
        if (expected.equals(actual)) return;
        if (matchesSyncedDigest(db, sql, actual)) return;
        throw new SchemaMismatch();
    }

    /**
     * Returns whether {@code _jingle_schema_meta} records the current {@link #schemaDigest()} and
     * every declared table contains {@code id} plus all declared columns.
     *
     * @param db       active JDBC connection
     * @param sql      active jOOQ context
     * @param existing introspected lowercase table-to-column map
     * @return {@code true} if the database matches the last synced schema
     * @throws SQLException if checking for {@code _jingle_schema_meta} fails
     */
    private boolean matchesSyncedDigest(Connection db, DSLContext sql, Map<String, Set<String>> existing) throws SQLException {
        if (!tableExists(db, sql, "_jingle_schema_meta")) return false;
        String recorded = sql.select(META_VALUE).from(SCHEMA_META)
                .where(META_KEY.eq(SCHEMA_DIGEST_KEY)).fetchOne(META_VALUE);
        if (!schemaDigest().equals(recorded)) return false;
        for (var mapping : mappings.values()) {
            var cols = existing.get(mapping.model().table().toLowerCase(Locale.ROOT));
            if (cols == null || !cols.contains("id")) return false;
            for (var col : mapping.model().columns()) {
                if (!cols.contains(col.name().toLowerCase(Locale.ROOT))) return false;
            }
        }
        return true;
    }

    /**
     * Ensures {@code _jingle_schema_meta} exists and upserts the current {@link #schemaDigest()}.
     *
     * @param sql active transactional jOOQ context
     */
    private void recordSyncedDigest(DSLContext sql) {
        sql.createTableIfNotExists(SCHEMA_META)
                .column(META_KEY.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(META_VALUE.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(META_KEY)
                .execute();
        String digest = schemaDigest();
        int updated = sql.update(SCHEMA_META).set(META_VALUE, digest).where(META_KEY.eq(SCHEMA_DIGEST_KEY)).execute();
        if (updated == 0) {
            sql.insertInto(SCHEMA_META).set(META_KEY, SCHEMA_DIGEST_KEY).set(META_VALUE, digest).execute();
        }
    }

    /**
     * Computes the deterministic SHA-256 digest of all declared models via {@link SchemaIntrospector}.
     *
     * @return lowercase hexadecimal schema digest
     */
    private String schemaDigest() {
        return SchemaIntrospector.digest(mappings.values().stream().map(Mapping::model).toList());
    }

    /**
     * Builds the {@code CREATE TABLE} DDL step for {@code mapping}, including primary key,
     * nullability, uniqueness, SQLite {@code typeof(...)} / boolean / choice {@code CHECK}
     * constraints, and {@code ON DELETE RESTRICT} foreign keys.
     *
     * @param sql     active jOOQ context
     * @param mapping resource mapping to create
     * @return executable jOOQ create-table step
     */
    private CreateTableElementListStep create(DSLContext sql, Mapping mapping) {
        var ddl = sql.createTable(name(mapping.model().table()))
                .column(ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(ID);
        for (var column : mapping.model().columns()) {
            var columnName = name(column.name());
            var type = columnSqlType(column);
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

    /**
     * Executes a storage {@link Call} (read, list page, or transactional mutation with audit logging).
     *
     * @param call storage operation descriptor
     * @return operation outcome or failure status
     */
    @Override
    public Result execute(Call call) {
        var mapping = mappings.get(call.model().name());
        try (var db = open(false)) {
            var sql = context(db);
            return switch (call.operation()) {
                case FIND -> fetch(sql, mapping, call.id().toString());
                case LIST -> page(sql, mapping, call);
                case CREATE, UPDATE, REPLACE, DELETE -> {
                    ensureAuditReady(sql);
                    yield sql.transactionResult(tx -> write(using(tx), mapping, call));
                }
            };
        } catch (DataAccessException | SQLException failure) {
            return classifyFailure(failure);
        }
    }

    /**
     * Lazily ensures {@code _jingle_audit_log} exists before executing a mutating transaction.
     *
     * @param sql active jOOQ context
     */
    private void ensureAuditReady(DSLContext sql) {
        if (auditReady) return;
        AuditLogStore.ensureTable(sql);
        auditReady = true;
    }

    /**
     * Maps SQLite result codes and standard SQLState prefixes to {@link Result.Status} categories
     * ({@code CONFLICT} for constraint violations, {@code UNAVAILABLE} for lock/connection errors,
     * {@code FAILED} otherwise).
     *
     * @param failure exception thrown during execution
     * @return classified failure status
     */
    private static Result.Status classifyFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLiteException sqlite) {
                return switch (sqlite.getResultCode()) {
                    case SQLITE_CONSTRAINT_UNIQUE, SQLITE_CONSTRAINT_PRIMARYKEY, SQLITE_CONSTRAINT_FOREIGNKEY,
                         SQLITE_CONSTRAINT_TRIGGER, SQLITE_CONSTRAINT_CHECK -> Result.Status.CONFLICT;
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

    private static final com.fasterxml.jackson.core.JsonFactory JSON = new com.fasterxml.jackson.core.JsonFactory();

    /**
     * Returns recent audit log entries newest-first, optionally filtered by resource and/or record ID.
     *
     * @param resource optional resource name filter
     * @param recordId optional record UUID filter
     * @param limit    maximum number of entries (clamped to {@code 1..200})
     * @return immutable list of matching audit entries
     * @throws IOException if the audit log cannot be queried
     */
    public List<AuditEntry> auditLog(String resource, String recordId, int limit) throws IOException {
        try (var db = open(false)) {
            var sql = context(db);
            ensureAuditReady(sql);
            return AuditLogStore.read(sql, resource, recordId, limit);
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not read audit log.", failure);
        }
    }

    /**
     * Performs a {@code CREATE}, {@code UPDATE}, {@code REPLACE}, or {@code DELETE} inside the
     * caller's active transaction and appends the corresponding audit log entry.
     *
     * @param sql     active transactional jOOQ context
     * @param mapping target table mapping
     * @param call    storage mutation call
     * @return updated {@link Result.Row}, {@link Result.Status#DELETED}, or {@link Result.Status#MISSING}
     */
    private static Result write(DSLContext sql, Mapping mapping, Call call) {
        if (call.operation() == Operation.DELETE) {
            String id = call.id().toString();
            var existing = fetch(sql, mapping, id);
            if (existing == Result.Status.MISSING) return Result.Status.MISSING;
            Map<String, Object> prior = existing instanceof Result.Row row ? row.fields() : Map.of();
            int deleted = sql.deleteFrom(mapping.table()).where(ID.eq(id)).execute();
            if (deleted == 0) return Result.Status.MISSING;
            AuditLogStore.record(sql, call, id, prior);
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
            AuditLogStore.record(sql, call, id, call.fields());
            return fetch(sql, mapping, id);
        }
        String id = call.id().toString();
        if (values.isEmpty()) return fetch(sql, mapping, id);
        int updated = sql.update(mapping.table()).set(values).where(ID.eq(id)).execute();
        if (updated == 0) return Result.Status.MISSING;
        AuditLogStore.record(sql, call, id, call.fields());
        return fetch(sql, mapping, id);
    }

    /**
     * Fetches a single record by primary key UUID.
     *
     * @param sql     active jOOQ context
     * @param mapping target table mapping
     * @param id      record UUID string
     * @return {@link Result.Row} if found, or {@link Result.Status#MISSING}
     */
    private static Result fetch(DSLContext sql, Mapping mapping, String id) {
        return sql.select(mapping.fields()).from(mapping.table()).where(ID.eq(id)).fetchOptional()
                .<Result>map(row -> new Result.Row(fields(mapping, row))).orElse(Result.Status.MISSING);
    }

    /**
     * Fetches one keyset-paginated page ordered by {@code id}, capped at both {@code call.limit()}
     * rows and approximately 1 MiB of serialized string payload.
     *
     * @param sql     active jOOQ context
     * @param mapping target table mapping
     * @param call    list call carrying optional {@code after} cursor and {@code limit}
     * @return page of immutable record maps and optional next cursor
     */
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

    /**
     * Converts a jOOQ {@link Record} into an immutable field map, omitting {@code null} columns and
     * converting integer {@code 0/1} boolean storage back to {@link Boolean}.
     *
     * @param mapping target table mapping
     * @param row     fetched database row
     * @return immutable field map containing {@code id} and non-null declared columns
     */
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

    /**
     * Opens a JDBC connection: direct DriverManager connection with foreign keys and a 5s busy
     * timeout for SQLite (restricting newly created files to {@code rw-------}), or pooled HikariCP
     * connection for server databases.
     *
     * @param create whether to allow creating a missing SQLite database file
     * @return open JDBC connection
     * @throws SQLException if connecting fails
     */
    private Connection open(boolean create) throws SQLException {
        if (isSqlite()) {
            boolean existed = sqliteFile != null && Files.exists(sqliteFile);
            var config = new SQLiteConfig();
            config.enforceForeignKeys(true);
            config.setBusyTimeout(5000);
            if (!create) config.resetOpenMode(SQLiteOpenMode.CREATE);
            Connection conn = DriverManager.getConnection(url, config.toProperties());
            if (create && sqliteFile != null && !existed) {
                restrictPermissions(sqliteFile, false);
            }
            return conn;
        }
        return dataSource().getConnection();
    }

    /**
     * Lazily initializes and returns the HikariCP connection pool for non-SQLite JDBC backends.
     *
     * @return initialized connection pool
     * @throws SQLException if driver discovery or pool initialization fails
     */
    private HikariDataSource dataSource() throws SQLException {
        var existing = pool;
        if (existing != null) return existing;
        synchronized (this) {
            if (pool == null) {
                var config = new HikariConfig();
                DataSource custom = externalDriverDataSource();
                if (custom != null) {
                    config.setDataSource(custom);
                } else {
                    config.setJdbcUrl(url);
                    if (username != null) config.setUsername(username);
                    if (password != null) config.setPassword(password);
                }
                config.setMaximumPoolSize(10);
                config.setConnectionTimeout(5_000L);
                config.setPoolName("jingle-" + dialect.name().toLowerCase(Locale.ROOT));
                pool = new HikariDataSource(config);
            }
            return pool;
        }
    }

    /**
     * Discovers a JDBC {@link Driver} from {@link #driverLoader} when {@link DriverManager} does
     * not already have one registered on the system classpath.
     *
     * @return wrapping {@link DataSource}, or {@code null} if {@link DriverManager} handles {@link #url}
     * @throws SQLException if probing drivers fails
     */
    private DataSource externalDriverDataSource() throws SQLException {
        try {
            DriverManager.getDriver(url);
            return null;
        } catch (SQLException notOnSystemClasspath) {
            for (Driver candidate : ServiceLoader.load(Driver.class, driverLoader)) {
                if (candidate.acceptsURL(url)) {
                    return new LoadedDriverDataSource(candidate, url, username, password);
                }
            }
            return null;
        }
    }

    /**
     * Minimal {@link DataSource} adapter wrapping a JDBC {@link Driver} loaded from an isolated
     * project dependency {@link ClassLoader}.
     */
    private static final class LoadedDriverDataSource implements DataSource {
        private final Driver driver;
        private final String url;
        private final String username;
        private final String password;
        private PrintWriter logWriter;
        private int loginTimeout;

        /**
         * Creates a {@link DataSource} delegating directly to {@code driver}.
         *
         * @param driver   resolved JDBC driver instance
         * @param url      JDBC connection URL
         * @param username optional username
         * @param password optional password
         */
        LoadedDriverDataSource(Driver driver, String url, String username, String password) {
            this.driver = driver;
            this.url = url;
            this.username = username;
            this.password = password;
        }

        /**
         * Opens a connection using the configured default username and password.
         *
         * @return open JDBC connection
         * @throws SQLException if the driver fails or returns {@code null}
         */
        @Override
        public Connection getConnection() throws SQLException {
            return getConnection(username, password);
        }

        /**
         * Opens a connection using the supplied credentials.
         *
         * @param user optional JDBC user property
         * @param pass optional JDBC password property
         * @return open JDBC connection
         * @throws SQLException if the driver fails or returns {@code null}
         */
        @Override
        public Connection getConnection(String user, String pass) throws SQLException {
            var props = new Properties();
            if (user != null) props.setProperty("user", user);
            if (pass != null) props.setProperty("password", pass);
            Connection conn = driver.connect(url, props);
            if (conn == null) throw new SQLException("JDBC driver " + driver.getClass().getName() + " returned null for URL.");
            return conn;
        }

        /**
         * Returns the configured log writer.
         *
         * @return log writer, or {@code null}
         */
        @Override public PrintWriter getLogWriter() { return logWriter; }

        /**
         * Sets the log writer.
         *
         * @param out log writer
         */
        @Override public void setLogWriter(PrintWriter out) { this.logWriter = out; }

        /**
         * Sets the login timeout in seconds.
         *
         * @param seconds timeout duration in seconds
         */
        @Override public void setLoginTimeout(int seconds) { this.loginTimeout = seconds; }

        /**
         * Returns the configured login timeout in seconds.
         *
         * @return timeout duration in seconds
         */
        @Override public int getLoginTimeout() { return loginTimeout; }

        /**
         * Always throws because the wrapped driver does not expose a parent JUL logger.
         *
         * @return never returns normally
         * @throws SQLFeatureNotSupportedException always thrown
         */
        @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        /**
         * Unwraps this adapter if {@code iface} matches its type.
         *
         * @param iface target interface or class
         * @param <T>   target type
         * @return this instance cast to {@code iface}
         * @throws SQLException if this adapter does not implement {@code iface}
         */
        @Override public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) return iface.cast(this);
            throw new SQLException("Not a wrapper for " + iface.getName());
        }

        /**
         * Checks whether this adapter is an instance of {@code iface}.
         *
         * @param iface target interface or class
         * @return {@code true} if {@code iface.isInstance(this)}
         */
        @Override public boolean isWrapperFor(Class<?> iface) { return iface.isInstance(this); }
    }

    /** Closes the underlying Hikari connection pool, if initialized. */
    @Override
    public void close() {
        HikariDataSource current;
        synchronized (this) {
            current = pool;
            pool = null;
        }
        if (current != null) current.close();
    }

    /**
     * Wraps {@code db} in a jOOQ {@link DSLContext} with SQL execute logging disabled.
     *
     * @param db active JDBC connection
     * @return configured jOOQ context
     */
    private DSLContext context(Connection db) {
        return using(db, dialect, new Settings().withExecuteLogging(false).withRenderFormatted(false));
    }

    /**
     * Returns the {@code .jingle/backups} directory adjacent to the SQLite file (or CWD for server URLs).
     *
     * @return backup directory path
     */
    private Path backupDirectory() {
        Path base = sqliteFile != null ? sqliteFile.getParent() : Path.of(".");
        return (base == null ? Path.of(".") : base).resolve(".jingle").resolve("backups");
    }

    /**
     * Applies owner-only POSIX permissions ({@code rwx------} for directories, {@code rw-------}
     * for files), silently no-oping on non-POSIX filesystems.
     *
     * @param path      target file or directory
     * @param directory {@code true} for directory permissions, {@code false} for file permissions
     */
    private static void restrictPermissions(Path path, boolean directory) {
        try {
            if (Files.getFileStore(path).supportsFileAttributeView(PosixFileAttributeView.class)) {
                Files.setPosixFilePermissions(path,
                        PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Non-POSIX filesystems rely on user profile ACLs.
        }
    }

    /**
     * Returns active tables, row counts, hidden/retired tables and columns, pending safe updates,
     * and available backups.
     *
     * @return current database status snapshot
     * @throws IOException if the database cannot be opened or inspected
     */
    public DbStatus status() throws IOException {
        try (var db = open(false)) {
            var sql = context(db);
            var existingTables = existingColumnsByTable(db, sql);
            var activeStatuses = new ArrayList<TableStatus>();
            var pendingActions = new ArrayList<String>();
            var activeTableNames = new LinkedHashSet<String>();
            for (var mapping : mappings.values()) {
                String tableName = mapping.model().table();
                String key = tableName.toLowerCase(Locale.ROOT);
                activeTableNames.add(key);
                var existingCols = existingTables.get(key);
                if (existingCols == null) {
                    activeStatuses.add(new TableStatus(mapping.model().name(), tableName, 0, true, List.of(), List.of()));
                    pendingActions.add("Create table " + tableName);
                    continue;
                }
                long rows = sql.fetchCount(table(name(tableName)));
                var missingCols = new ArrayList<String>();
                var declaredCols = new LinkedHashSet<String>();
                declaredCols.add("id");
                for (var column : mapping.model().columns()) {
                    String colKey = column.name().toLowerCase(Locale.ROOT);
                    declaredCols.add(colKey);
                    if (!existingCols.contains(colKey)) {
                        missingCols.add(column.name());
                        pendingActions.add("Add column " + tableName + "." + column.name());
                    }
                }
                var retiredCols = new ArrayList<String>();
                for (var existingCol : existingCols) {
                    if (!declaredCols.contains(existingCol)) retiredCols.add(existingCol);
                }
                activeStatuses.add(new TableStatus(mapping.model().name(), tableName, rows, false,
                        List.copyOf(missingCols), List.copyOf(retiredCols)));
            }
            var retiredTables = new ArrayList<String>();
            for (var tableName : existingTables.keySet()) {
                if (!activeTableNames.contains(tableName)) retiredTables.add(tableName);
            }
            return new DbStatus(List.copyOf(activeStatuses), List.copyOf(retiredTables),
                    List.copyOf(pendingActions), backups());
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not inspect database status. Run 'jingle db init' first if the database does not exist.", failure);
        }
    }

    /**
     * Applies (or previews when {@code dryRun} is true) safe, never-drop schema updates.
     * Retired tables and columns are kept intact forever. On SQLite, a safety backup is taken before
     * any change.
     *
     * @param dryRun {@code true} to return planned actions without modifying the database
     * @return summary of applied or planned actions and any safety backup created
     * @throws IOException if the URL is unsafe, a required column lacks a default on a non-empty
     *                     table, or syncing fails
     */
    public SyncResult sync(boolean dryRun) throws IOException {
        validateJdbcUrl(url);
        var actions = new ArrayList<String>();
        try (var db = open(true)) {
            var sql = context(db);
            var existingTables = existingColumnsByTable(db, sql);
            var newMappings = new ArrayList<Mapping>();
            var newColumns = new ArrayList<Map.Entry<Mapping, Column>>();

            for (var mapping : orderedMappings()) {
                String tableName = mapping.model().table();
                var existingCols = existingTables.get(tableName.toLowerCase(Locale.ROOT));
                if (existingCols == null) {
                    newMappings.add(mapping);
                    actions.add("Create table " + tableName);
                    continue;
                }
                long rows = sql.fetchCount(table(name(tableName)));
                for (var column : mapping.model().columns()) {
                    if (existingCols.contains(column.name().toLowerCase(Locale.ROOT))) continue;
                    if (!column.optional() && column.defaultValue() == null && rows > 0) {
                        throw new IOException("Cannot add required field '" + column.name() + "' to '"
                                + mapping.model().name() + "' (" + rows + " existing record(s)). "
                                + "Add a default value or mark it optional.");
                    }
                    newColumns.add(Map.entry(mapping, column));
                    actions.add("Add column " + tableName + "." + column.name());
                }
            }
            if (dryRun) {
                return new SyncResult(true, null, List.copyOf(actions));
            }
            if (actions.isEmpty()) {
                sql.transaction(tx -> {
                    var txSql = using(tx);
                    AuditLogStore.ensureTable(txSql);
                    AuthStore.ensureTables(txSql);
                    recordSyncedDigest(txSql);
                });
                auditReady = true;
                return new SyncResult(false, null, List.of());
            }
            Path backupFile = (isSqlite() && sqliteFile != null && Files.exists(sqliteFile)
                    && Files.size(sqliteFile) > 0) ? backup(null) : null;

            sql.transaction(tx -> {
                var txSql = using(tx);
                for (var mapping : newMappings) {
                    create(txSql, mapping).execute();
                }
                for (var entry : newColumns) {
                    addSyncedColumn(txSql, entry.getKey(), entry.getValue());
                }
                AuditLogStore.ensureTable(txSql);
                AuthStore.ensureTables(txSql);
                recordSyncedDigest(txSql);
            });
            auditReady = true;
            return new SyncResult(false, backupFile, List.copyOf(actions));
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not sync database schema.", failure);
        }
    }

    /**
     * Adds a single missing column (plus its unique index, and on non-SQLite backends its boolean,
     * choice, and foreign-key constraints) inside a sync transaction.
     *
     * @param txSql   active transactional jOOQ context
     * @param mapping owning table mapping
     * @param column  new column definition to add
     */
    private void addSyncedColumn(DSLContext txSql, Mapping mapping, Column column) {
        String tableName = mapping.model().table();
        var colName = name(column.name());
        var type = columnSqlType(column);
        txSql.alterTable(table(name(tableName)))
                .addColumn(colName, type.nullable(column.optional()))
                .execute();
        if (column.unique()) {
            txSql.createUniqueIndexIfNotExists(name("uq_" + tableName + "_" + column.name()))
                    .on(table(name(tableName)), field(colName))
                    .execute();
        }
        if (!isSqlite()) {
            if (column.type() == Type.BOOLEAN) {
                var f = field(colName);
                var valid = field(colName, Long.class).in(0L, 1L);
                txSql.alterTable(table(name(tableName)))
                        .add(constraint(name("chk_" + tableName + "_" + column.name() + "_bool"))
                                .check(column.optional() ? f.isNull().or(valid) : valid))
                        .execute();
            }
            if (!column.choices().isEmpty()) {
                var f = field(colName, String.class);
                var valid = f.in(column.choices());
                txSql.alterTable(table(name(tableName)))
                        .add(constraint(name("chk_" + tableName + "_" + column.name() + "_choice"))
                                .check(column.optional() ? f.isNull().or(valid) : valid))
                        .execute();
            }
            if (column.references() != null) {
                var other = mappings.get(column.references());
                txSql.alterTable(table(name(tableName)))
                        .add(constraint(name("fk_" + tableName + "_" + column.name()))
                                .foreignKey(colName).references(name(other.model().table()), name("id")).onDeleteRestrict())
                        .execute();
            }
        }
    }

    /**
     * Creates a consistent portable JSON backup ({@code jingle-backup-v1}) across any JDBC database
     * with owner-only file permissions.
     *
     * @param target explicit output file path, or {@code null} to auto-name under {@code .jingle/backups}
     * @return normalized path of the written backup file
     * @throws IOException if creating directories, reading rows, or writing the backup fails
     */
    public Path backup(Path target) throws IOException {
        String stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                .withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.now());
        String baseName = sqliteFile != null
                ? sqliteFile.getFileName().toString().replaceFirst("\\.sqlite$", "")
                : "db";
        Path out = target != null ? target.toAbsolutePath().normalize()
                : backupDirectory().resolve(baseName + "-" + stamp + ".json");
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
            restrictPermissions(out.getParent(), true);
        }
        writeJsonBackup(out);
        restrictPermissions(out, false);
        return out;
    }

    /**
     * Streams all user tables and {@code _jingle_audit_log} (if present) into a
     * {@code jingle-backup-v1} JSON file at {@code out}.
     *
     * @param out destination JSON file path
     * @throws IOException if reading from the database or writing JSON fails
     */
    private void writeJsonBackup(Path out) throws IOException {
        try (var db = open(false); var writer = Files.newBufferedWriter(out, StandardCharsets.UTF_8);
             var gen = JSON.createGenerator(writer)) {
            var sql = context(db);
            gen.writeStartObject();
            gen.writeStringField("format", "jingle-backup-v1");
            gen.writeStringField("createdAt", java.time.Instant.now().toString());
            gen.writeStringField("dialect", dialect.name());
            gen.writeFieldName("tables");
            gen.writeStartObject();

            var tableNames = new ArrayList<String>();
            for (var existing : existingColumnsByTable(db, sql).keySet()) tableNames.add(existing);
            if (tableExists(db, sql, "_jingle_audit_log")) tableNames.add("_jingle_audit_log");

            for (String tableName : tableNames) {
                gen.writeFieldName(tableName);
                gen.writeStartArray();
                var rows = sql.selectFrom(table(name(tableName))).fetch();
                for (var row : rows) {
                    gen.writeStartObject();
                    for (int i = 0; i < row.size(); i++) {
                        gen.writeFieldName(row.field(i).getName());
                        Object val = row.get(i);
                        if (val == null) gen.writeNull();
                        else if (val instanceof Boolean b) gen.writeBoolean(b);
                        else if (val instanceof Number n) gen.writeNumber(n.toString());
                        else gen.writeString(String.valueOf(val));
                    }
                    gen.writeEndObject();
                }
                gen.writeEndArray();
            }
            gen.writeEndObject();
            gen.writeEndObject();
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not write portable JSON backup to " + out, failure);
        }
    }

    /**
     * Checks whether a physical table named {@code tableName} exists in the database.
     *
     * @param db        active JDBC connection
     * @param sql       active jOOQ context
     * @param tableName table name to check
     * @return {@code true} if the table exists
     * @throws SQLException if metadata lookup fails
     */
    private boolean tableExists(Connection db, DSLContext sql, String tableName) throws SQLException {
        if (isSqlite()) {
            return sql.fetchExists(table(name("sqlite_schema")),
                    field(name("type"), String.class).eq("table")
                            .and(field(name("name"), String.class).eq(tableName)));
        }
        try (var rs = db.getMetaData().getTables(db.getCatalog(), db.getSchema(), tableName, new String[]{"TABLE"})) {
            return rs.next();
        }
    }

    /**
     * Lists saved JSON backups in {@code .jingle/backups} sorted newest-first.
     *
     * @return immutable list of backup metadata descriptors
     * @throws IOException if the backup directory cannot be listed
     */
    public List<BackupInfo> backups() throws IOException {
        Path dir = backupDirectory();
        if (!Files.isDirectory(dir)) return List.of();
        var list = new ArrayList<BackupInfo>();
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.toString().endsWith(".json"))
                    .forEach(p -> {
                        try {
                            long size = Files.size(p);
                            String modified = Files.getLastModifiedTime(p).toInstant().toString();
                            list.add(new BackupInfo(p, size, modified));
                        } catch (IOException ignored) {}
                    });
        }
        list.sort(java.util.Comparator.comparing(BackupInfo::modifiedAt).reversed());
        return List.copyOf(list);
    }

    /**
     * Restores data from a portable {@code jingle-backup-v1} JSON backup, saving a safety backup
     * first when existing data is present.
     *
     * @param backupFile path to the JSON backup file (symlinks rejected)
     * @return path of the safety backup created prior to restoring, or {@code null}
     * @throws IOException if the backup file is missing, invalid, or violates constraints
     */
    public Path restore(Path backupFile) throws IOException {
        Path source = backupFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup file not found: " + source);
        }
        return restoreFromJson(source);
    }

    /**
     * Parses a {@code jingle-backup-v1} JSON file, clears known tables in reverse topological order
     * (children before parents), inserts declared columns inside one transaction, and verifies
     * foreign key integrity on SQLite with {@code PRAGMA foreign_key_check}.
     *
     * @param source normalized path to the backup JSON file
     * @return path of the safety backup created before modifying data, or {@code null}
     * @throws IOException if parsing, backing up, or transactional restore fails
     */
    private Path restoreFromJson(Path source) throws IOException {
        var tables = new LinkedHashMap<String, List<Map<String, Object>>>();
        try (var reader = Files.newBufferedReader(source, StandardCharsets.UTF_8);
             var parser = JSON.createParser(reader)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw new IOException("Invalid backup JSON: expected object.");
            }
            while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.FIELD_NAME) {
                String topField = parser.currentName();
                var token = parser.nextToken();
                if (!"tables".equals(topField) || token != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                    parser.skipChildren();
                    continue;
                }
                while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.FIELD_NAME) {
                    String tableName = parser.currentName();
                    if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_ARRAY) {
                        parser.skipChildren();
                        continue;
                    }
                    var rows = new ArrayList<Map<String, Object>>();
                    while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                        var row = new LinkedHashMap<String, Object>();
                        while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.FIELD_NAME) {
                            String col = parser.currentName();
                            var valToken = parser.nextToken();
                            Object value = switch (valToken) {
                                case VALUE_NULL -> null;
                                case VALUE_TRUE -> Boolean.TRUE;
                                case VALUE_FALSE -> Boolean.FALSE;
                                case VALUE_NUMBER_INT -> parser.getLongValue();
                                case VALUE_NUMBER_FLOAT -> parser.getText();
                                default -> parser.getText();
                            };
                            row.put(col, value);
                        }
                        rows.add(row);
                    }
                    tables.put(tableName, rows);
                }
            }
        }

        Path safety = null;
        if (!isSqlite() || (sqliteFile != null && Files.exists(sqliteFile))) {
            safety = backup(null);
        }

        try (var db = open(true)) {
            var sql = context(db);
            if (isSqlite()) {
                try (var stmt = db.createStatement()) { stmt.execute("PRAGMA foreign_keys = OFF"); }
            }
            try {
                sql.transaction(tx -> {
                    var txSql = using(tx);
                    var ordered = orderedMappings();
                    for (var mapping : ordered) {
                        try {
                            if (!tableExists(db, txSql, mapping.model().table())) {
                                create(txSql, mapping).execute();
                            }
                        } catch (SQLException e) {
                            throw new RuntimeException(e);
                        }
                    }
                    AuditLogStore.ensureTable(txSql);

                    var knownOrder = new ArrayList<String>();
                    for (var mapping : ordered) knownOrder.add(mapping.model().table());
                    if (tables.containsKey("_jingle_audit_log")) knownOrder.add("_jingle_audit_log");

                    var allowedColumnsByTable = new LinkedHashMap<String, Set<String>>();
                    for (var mapping : ordered) {
                        var cols = new LinkedHashSet<String>();
                        cols.add("id");
                        for (var c : mapping.model().columns()) cols.add(c.name());
                        allowedColumnsByTable.put(mapping.model().table(), cols);
                    }
                    allowedColumnsByTable.put("_jingle_audit_log", Set.of(
                            "id", "resource", "record_id", "operation", "actor", "changes_json", "created_at"));

                    // Clear in reverse topological order (children before parents) to satisfy FK RESTRICT.
                    for (int i = knownOrder.size() - 1; i >= 0; i--) {
                        txSql.deleteFrom(table(name(knownOrder.get(i)))).execute();
                    }
                    for (String tableName : knownOrder) {
                        var rows = tables.get(tableName);
                        if (rows == null || rows.isEmpty()) continue;
                        Set<String> allowedCols = allowedColumnsByTable.getOrDefault(tableName, Set.of());
                        for (var row : rows) {
                            var values = new LinkedHashMap<Field<?>, Object>();
                            for (var entry : row.entrySet()) {
                                if (!allowedCols.contains(entry.getKey())) continue;
                                Object val = entry.getValue();
                                values.put(field(name(entry.getKey())), val instanceof Boolean b ? (b ? 1L : 0L) : val);
                            }
                            if (!values.isEmpty()) {
                                txSql.insertInto(table(name(tableName))).set(values).execute();
                            }
                        }
                    }
                    if (isSqlite()) {
                        try (var stmt = db.createStatement(); var fkErrors = stmt.executeQuery("PRAGMA foreign_key_check")) {
                            if (fkErrors.next()) {
                                throw new DataAccessException("Backup violates foreign key constraint on table "
                                        + fkErrors.getString(1));
                            }
                        } catch (SQLException e) {
                            throw new DataAccessException("Foreign key verification failed", e);
                        }
                    }
                });
                auditReady = true;
            } finally {
                if (isSqlite()) {
                    try (var stmt = db.createStatement()) { stmt.execute("PRAGMA foreign_keys = ON"); }
                }
            }
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not restore from JSON backup " + source, failure);
        }
        return safety;
    }

    /**
     * Translates a declared {@link Column} type and optional default value into a jOOQ SQL data type.
     *
     * @param column declared column descriptor
     * @return jOOQ SQL data type with default value applied if present
     */
    private org.jooq.DataType<?> columnSqlType(Column column) {
        return switch (column.type()) {
            case TEXT, UUID, EMAIL, URL, TIMESTAMP, DECIMAL -> column.defaultValue() == null ? SQLDataType.VARCHAR
                    : SQLDataType.VARCHAR.defaultValue((String) column.defaultValue());
            case INTEGER -> column.defaultValue() == null ? SQLDataType.BIGINT
                    : SQLDataType.BIGINT.defaultValue((Long) column.defaultValue());
            case BOOLEAN -> column.defaultValue() == null ? SQLDataType.BIGINT
                    : SQLDataType.BIGINT.defaultValue(Boolean.TRUE.equals(column.defaultValue()) ? 1L : 0L);
        };
    }

    /**
     * Returns a map of lowercase existing user table names to their lowercase column-name sets,
     * excluding internal {@code _jingle_*} and SQLite system tables.
     *
     * @param db  active JDBC connection
     * @param sql active jOOQ context
     * @return lowercase table-to-columns map
     * @throws SQLException if introspection fails
     */
    private Map<String, Set<String>> existingColumnsByTable(Connection db, DSLContext sql) throws SQLException {
        var result = new LinkedHashMap<String, Set<String>>();
        if (isSqlite()) {
            var tblName = field(name("name"), String.class);
            for (var row : sql.select(tblName).from(table(name("sqlite_schema")))
                    .where(field(name("type"), String.class).eq("table")).fetch()) {
                String t = row.value1();
                if (t.startsWith("sqlite_") || t.startsWith("_jingle_")) continue;
                var cols = new LinkedHashSet<String>();
                try (var stmt = db.createStatement(); var rs = stmt.executeQuery("PRAGMA table_info(\"" + t.replace("\"", "\"\"") + "\")")) {
                    while (rs.next()) cols.add(rs.getString("name").toLowerCase(Locale.ROOT));
                }
                result.put(t.toLowerCase(Locale.ROOT), cols);
            }
            return result;
        }
        return SchemaIntrospector.metadataSchema(db.getMetaData(), db.getCatalog(), db.getSchema());
    }

    /** Internal signal raised when the physical database schema does not match declared models. */
    private static final class SchemaMismatch extends RuntimeException {
        /** Creates a schema mismatch exception with an actionable recovery message. */
        SchemaMismatch() { super("Database schema differs from this project's persistent resources. Run 'jingle db sync' or 'jingle db-init'."); }
    }
}
