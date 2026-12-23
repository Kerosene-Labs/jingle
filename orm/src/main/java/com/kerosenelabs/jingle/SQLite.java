package com.kerosenelabs.jingle;

import org.sqlite.SQLiteConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Minimal key-value text storage exposed for explicit Java imports from Jingle code.
 *
 * <p>Reads the database file path from the {@code JINGLE_SQLITE} environment variable on every
 * call, opens a dedicated JDBC connection with a 5-second busy timeout, and executes one atomic
 * SQL statement against the {@code jingle_entries} table.</p>
 */
public final class SQLite {
    private static final Set<Path> INITIALIZED = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<Path, Boolean>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Path, Boolean> eldest) {
                    return size() > 64;
                }
            }));

    /** Utility class; not instantiable. */
    private SQLite() {}

    /**
     * Stores or overwrites a string value under {@code key} in the {@code jingle_entries} table.
     *
     * @param key   entry key
     * @param value entry value
     * @return the stored {@code value}
     */
    public static String put(String key, String value) {
        return execute(db -> {
            try (var statement = db.prepareStatement("""
                    INSERT INTO jingle_entries (key, value) VALUES (?, ?)
                    ON CONFLICT(key) DO UPDATE SET value = excluded.value
                    """)) {
                statement.setString(1, key);
                statement.setString(2, value);
                statement.executeUpdate();
                return value;
            }
        });
    }

    /**
     * Retrieves the string value associated with {@code key}.
     *
     * @param key entry key
     * @return stored value
     * @throws NoSuchElementException if no entry exists for {@code key}
     */
    public static String get(String key) throws NoSuchElementException {
        return execute(db -> {
            try (var statement = db.prepareStatement("SELECT value FROM jingle_entries WHERE key = ?")) {
                statement.setString(1, key);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next()) throw new NoSuchElementException();
                    return rows.getString(1);
                }
            }
        });
    }

    /**
     * Deletes the entry for {@code key} if present.
     *
     * @param key entry key
     * @return {@code true} if an entry was removed, {@code false} otherwise
     */
    public static boolean delete(String key) {
        return execute(db -> {
            try (var statement = db.prepareStatement("DELETE FROM jingle_entries WHERE key = ?")) {
                statement.setString(1, key);
                return statement.executeUpdate() == 1;
            }
        });
    }

    /**
     * Functional interface representing a single SQLite JDBC operation on an open connection.
     *
     * @param <T> result value type returned by the operation
     */
    private interface Operation<T> {
        /**
         * Executes SQL work against the supplied connection.
         *
         * @param db open SQLite JDBC connection owned by the caller
         * @return operation result
         * @throws SQLException if any JDBC statement fails
         */
        T run(Connection db) throws SQLException;
    }

    /**
     * Resolves {@code JINGLE_SQLITE}, ensures the {@code jingle_entries} table exists (caching up
     * to 64 normalized paths in an LRU set), and runs {@code operation} on a fresh connection.
     *
     * <p>If an {@link SQLException} occurs, the path is evicted from the initialized cache so the
     * next call re-runs schema initialization before retrying.</p>
     *
     * @param operation JDBC callback to execute
     * @param <T>       result value type
     * @return value produced by {@code operation}
     * @throws IllegalStateException if {@code JINGLE_SQLITE} is unset/blank or the SQLite call fails
     */
    private static <T> T execute(Operation<T> operation) {
        String file = System.getenv("JINGLE_SQLITE");
        if (file == null || file.isBlank()) throw new IllegalStateException("Set JINGLE_SQLITE to a database file.");
        Path normalized = Path.of(file).toAbsolutePath().normalize();
        boolean existed = Files.exists(normalized);
        var config = new SQLiteConfig();
        config.setBusyTimeout(5000);
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + normalized.toUri().toASCIIString(), config.toProperties())) {
            if (!existed || !INITIALIZED.contains(normalized)) {
                try (var schema = db.createStatement()) {
                    schema.executeUpdate("""
                            CREATE TABLE IF NOT EXISTS jingle_entries (
                                key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL
                            )
                            """);
                }
                INITIALIZED.add(normalized);
            }
            return operation.run(db);
        } catch (SQLException e) {
            INITIALIZED.remove(normalized);
            throw new IllegalStateException("SQLite operation failed.", e);
        }
    }
}
