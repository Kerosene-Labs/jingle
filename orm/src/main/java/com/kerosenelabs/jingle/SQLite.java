package com.kerosenelabs.jingle;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.NoSuchElementException;

/** Text storage for explicit Java imports. Each call owns one connection and one atomic operation. */
public final class SQLite {
    private SQLite() {}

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

    public static boolean delete(String key) {
        return execute(db -> {
            try (var statement = db.prepareStatement("DELETE FROM jingle_entries WHERE key = ?")) {
                statement.setString(1, key);
                return statement.executeUpdate() == 1;
            }
        });
    }

    private interface Operation<T> {
        T run(Connection db) throws SQLException;
    }

    private static <T> T execute(Operation<T> operation) {
        String file = System.getenv("JINGLE_SQLITE");
        if (file == null || file.isBlank()) throw new IllegalStateException("Set JINGLE_SQLITE to a database file.");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + Path.of(file).toUri().toASCIIString())) {
            try (var schema = db.createStatement()) {
                schema.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS jingle_entries (
                            key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL
                        )
                        """);
            }
            return operation.run(db);
        } catch (SQLException e) {
            throw new IllegalStateException("SQLite operation failed.", e);
        }
    }
}
