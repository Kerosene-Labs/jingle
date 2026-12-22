package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.kerosenelabs.arg.Arguments;
import io.kerosenelabs.arg.exception.UsageException;
import com.kerosenelabs.jingle.orm.JdbcStorage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

/**
 * CLI handlers for database schema lifecycle ({@code db init|status|sync|backup|backups|restore})
 * and transactional audit-log inspection ({@code audit}).
 */
final class DatabaseCommands {
    private final Console console;
    private final ObjectMapper json;
    private final StorageOpener opener;

    /** Functional handle opening a configured {@link JdbcStorage} for the current CLI invocation. */
    @FunctionalInterface
    interface StorageOpener {
        JdbcStorage open(Arguments input) throws IOException;
    }

    /**
     * Creates a database command handler.
     *
     * @param console terminal styling helper
     * @param json    JSON serializer used when {@code --json} is passed
     * @param opener  factory returning a project-scoped {@link JdbcStorage}
     */
    DatabaseCommands(Console console, ObjectMapper json, StorageOpener opener) {
        this.console = console;
        this.json = json;
        this.opener = opener;
    }

    /** Runs {@code jingle db-init} or {@code jingle db init}. */
    void init(Arguments input) throws IOException {
        try (var db = opener.open(input)) {
            db.initialize();
        }
        System.out.println(console.green("Database schema ready."));
    }

    /** Dispatches {@code jingle db ACTION} subcommands. */
    void manage(Arguments input) throws IOException {
        String action = input.argument("ACTION");
        boolean jsonOut = input.has("json");
        switch (action) {
            case "init" -> init(input);
            case "status" -> status(input, jsonOut);
            case "sync" -> sync(input, jsonOut);
            case "backup" -> backup(input, jsonOut);
            case "backups" -> backups(input, jsonOut);
            case "restore" -> restore(input, jsonOut);
            default -> throw new UsageException("Expected db init, status, sync, backup, backups or restore.");
        }
    }

    /** Runs {@code jingle audit} to inspect recent {@code _jingle_audit_log} mutations. */
    void audit(Arguments input) throws IOException {
        int limit = 50;
        var rawLimit = input.value("limit");
        if (rawLimit.isPresent()) {
            try {
                limit = Integer.parseInt(rawLimit.get());
                if (limit < 1 || limit > 200) throw new UsageException("Audit --limit must be between 1 and 200.");
            } catch (NumberFormatException bad) {
                throw new UsageException("Audit --limit must be between 1 and 200.");
            }
        }
        String resource = input.value("resource").orElse(null);
        String recordId = input.value("record").orElse(null);
        try (var db = opener.open(input)) {
            var entries = db.auditLog(resource, recordId, limit);
            if (input.has("json")) {
                System.out.println(json.writeValueAsString(Map.of("items", entries)));
                return;
            }
            if (entries.isEmpty()) {
                System.out.println("No audit entries.");
                return;
            }
            for (var entry : entries) {
                String actor = entry.actor() == null || entry.actor().isBlank() ? "system" : entry.actor();
                System.out.println(entry.createdAt() + "\t" + entry.operation() + "\t" + entry.resource()
                        + "\t" + entry.recordId() + "\t" + actor + "\t" + entry.changesJson());
            }
        }
    }

    private void status(Arguments input, boolean jsonOut) throws IOException {
        try (var db = opener.open(input)) {
            var status = db.status();
            if (jsonOut) {
                System.out.println(json.writeValueAsString(status));
                return;
            }
            for (var table : status.activeTables()) {
                String state = table.missing() ? "missing" : (table.rows() + " rows");
                System.out.println(table.name() + " (" + table.table() + "): " + state);
                if (!table.missingColumns().isEmpty()) {
                    System.out.println("  missing columns: " + String.join(", ", table.missingColumns()));
                }
                if (!table.retiredColumns().isEmpty()) {
                    System.out.println("  retired columns: " + String.join(", ", table.retiredColumns()));
                }
            }
            if (!status.retiredTables().isEmpty()) {
                System.out.println("Retired tables: " + String.join(", ", status.retiredTables()));
            }
            if (status.pendingActions().isEmpty()) {
                System.out.println(console.green("Schema is up to date."));
            } else {
                System.out.println("Pending updates (" + status.pendingActions().size() + "):");
                for (String pending : status.pendingActions()) {
                    System.out.println("  - " + pending);
                }
            }
        }
    }

    private void sync(Arguments input, boolean jsonOut) throws IOException {
        boolean dryRun = input.has("plan");
        try (var db = opener.open(input)) {
            var result = db.sync(dryRun);
            if (jsonOut) {
                System.out.println(json.writeValueAsString(result));
                return;
            }
            if (result.actions().isEmpty()) {
                System.out.println(console.green("Schema already in sync."));
                return;
            }
            if (result.backupFile() != null) {
                System.out.println("Safety backup: " + result.backupFile());
            }
            System.out.println((dryRun ? "Planned " : "Applied ") + result.actions().size() + " schema update(s):");
            for (String step : result.actions()) {
                System.out.println("  - " + step);
            }
        }
    }

    private void backup(Arguments input, boolean jsonOut) throws IOException {
        Path destination = input.value("out").map(Path::of).orElse(null);
        try (var db = opener.open(input)) {
            Path saved = db.backup(destination);
            if (jsonOut) {
                System.out.println(json.writeValueAsString(Map.of("backupFile", saved.toString())));
            } else {
                System.out.println(console.green("Backup saved: ") + saved);
            }
        }
    }

    private void backups(Arguments input, boolean jsonOut) throws IOException {
        try (var db = opener.open(input)) {
            var list = db.backups();
            if (jsonOut) {
                System.out.println(json.writeValueAsString(Map.of("backups", list)));
                return;
            }
            if (list.isEmpty()) {
                System.out.println("No backups.");
                return;
            }
            for (var b : list) {
                System.out.println(b.file() + "\t" + b.bytes() + "B\t" + b.modifiedAt());
            }
        }
    }

    private void restore(Arguments input, boolean jsonOut) throws IOException {
        String rawFile = input.value("file").orElseThrow(() ->
                new UsageException("Provide --file BACKUP for 'jingle db restore'."));
        try (var db = opener.open(input)) {
            Path safety = db.restore(Path.of(rawFile));
            if (jsonOut) {
                System.out.println(json.writeValueAsString(Map.of(
                        "restoredFrom", rawFile,
                        "safetyBackup", safety == null ? "" : safety.toString())));
            } else {
                if (safety != null) System.out.println("Safety backup: " + safety);
                System.out.println(console.green("Database restored from ") + rawFile);
            }
        }
    }
}
