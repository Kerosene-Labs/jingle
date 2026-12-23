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
        /**
         * Opens a {@link JdbcStorage} backed by the project database specified in {@code input}.
         *
         * @param input parsed CLI arguments carrying project path and optional {@code --database} override
         * @return open database storage handle (caller is responsible for closing it)
         * @throws IOException if the database cannot be opened or configured
         */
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

    /**
     * Runs {@code jingle db-init} or {@code jingle db init} to create the initial database schema.
     *
     * @param input parsed CLI arguments for the command
     * @throws IOException if opening or initializing the database fails
     */
    void init(Arguments input) throws IOException {
        try (var db = opener.open(input)) {
            db.initialize();
        }
        System.out.println(console.green("Database schema ready."));
    }

    /**
     * Dispatches {@code jingle db ACTION} subcommands ({@code init}, {@code status}, {@code sync},
     * {@code backup}, {@code backups}, or {@code restore}).
     *
     * @param input parsed CLI arguments containing {@code ACTION} and optional flags
     * @throws IOException    if a database or backup I/O operation fails
     * @throws UsageException if {@code ACTION} is not one of the supported subcommands
     */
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

    /**
     * Runs {@code jingle audit} to inspect recent {@code _jingle_audit_log} mutations.
     *
     * @param input parsed CLI arguments containing optional {@code --limit} (1..200, default 50),
     *              {@code --resource}, {@code --record}, and {@code --json}
     * @throws IOException    if opening or querying the audit log fails
     * @throws UsageException if {@code --limit} is not an integer between 1 and 200
     */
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

    /**
     * Prints active table row counts, missing/retired columns, retired tables, and pending schema actions.
     *
     * @param input   parsed CLI arguments
     * @param jsonOut {@code true} to emit JSON instead of human-readable text
     * @throws IOException if querying schema status fails
     */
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

    /**
     * Plans ({@code --plan}) or applies pending schema migrations with an automatic safety backup.
     *
     * @param input   parsed CLI arguments
     * @param jsonOut {@code true} to emit JSON instead of human-readable text
     * @throws IOException if planning or applying schema updates fails
     */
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

    /**
     * Creates a database backup at {@code --out} or the default backups directory.
     *
     * @param input   parsed CLI arguments
     * @param jsonOut {@code true} to emit JSON instead of human-readable text
     * @throws IOException if creating the backup file fails
     */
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

    /**
     * Lists available database backups with file paths, byte sizes, and modification timestamps.
     *
     * @param input   parsed CLI arguments
     * @param jsonOut {@code true} to emit JSON instead of human-readable text
     * @throws IOException if listing backup files fails
     */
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

    /**
     * Restores the database from {@code --file BACKUP}, creating a safety backup when applicable.
     *
     * @param input   parsed CLI arguments requiring {@code --file}
     * @param jsonOut {@code true} to emit JSON instead of human-readable text
     * @throws IOException    if restoring from the backup file fails
     * @throws UsageException if {@code --file} is omitted
     */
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
