package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseManagerTest {
    @Test
    void neverDropSyncPreservesRemovedColumnsAndRestoresThem(@TempDir Path dir) throws Exception {
        Path dbFile = dir.resolve("app.sqlite");
        var v1 = new Storage.Model("Note", "notes", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null),
                new Storage.Column("legacyTag", Storage.Type.TEXT, true, false, null, null)
        ));
        try (var s1 = new JdbcStorage(dbFile, List.of(v1))) {
            s1.initialize();
            s1.execute(new Storage.Call(v1, Storage.Operation.CREATE, null,
                    Map.of("title", "First", "legacyTag", "keep-me"), null, 0));
        }

        // v2 removes legacyTag and adds optional priority + a brand new Table.
        var v2 = new Storage.Model("Note", "notes", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null),
                new Storage.Column("priority", Storage.Type.TEXT, true, false, "normal", null)
        ));
        var task = new Storage.Model("Task", "tasks", true, List.of(
                new Storage.Column("name", Storage.Type.TEXT, false, false, null, null)
        ));
        try (var s2 = new JdbcStorage(dbFile, List.of(v2, task))) {
            var before = s2.status();
            assertEquals(List.of("legacytag"), before.activeTables().getFirst().retiredColumns());
            assertEquals(2, before.pendingActions().size());

            var plan = s2.sync(true);
            assertTrue(plan.dryRun());
            assertEquals(2, plan.actions().size());

            var applied = s2.sync(false);
            assertNotNull(applied.backupFile());
            assertTrue(Files.exists(applied.backupFile()));

            var after = s2.status();
            assertTrue(after.pendingActions().isEmpty());
            assertEquals(List.of("legacytag"), after.activeTables().getFirst().retiredColumns());
        }

        // v3 adds legacyTag back — old data is still right there!
        var v3 = new Storage.Model("Note", "notes", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null),
                new Storage.Column("legacyTag", Storage.Type.TEXT, true, false, null, null),
                new Storage.Column("priority", Storage.Type.TEXT, true, false, "normal", null)
        ));
        try (var s3 = new JdbcStorage(dbFile, List.of(v3, task))) {
            var page = (Storage.Result.Page) s3.execute(new Storage.Call(
                    v3, Storage.Operation.LIST, null, Map.of(), null, 10));
            assertEquals("keep-me", page.items().getFirst().get("legacyTag"));
        }
    }

    @Test
    void refusesRequiredFieldWithoutDefaultOnNonEmptyTableAndSupportsBackupRestore(@TempDir Path dir) throws Exception {
        Path dbFile = dir.resolve("app.sqlite");
        var v1 = new Storage.Model("Item", "items", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null)
        ));
        Path manualBackup;
        try (var s1 = new JdbcStorage(dbFile, List.of(v1))) {
            s1.initialize();
            s1.execute(new Storage.Call(v1, Storage.Operation.CREATE, null, Map.of("title", "Original"), null, 0));
            manualBackup = s1.backup(null);
            assertTrue(Files.exists(manualBackup));
            assertEquals(1, s1.backups().size());
        }

        var v2 = new Storage.Model("Item", "items", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null),
                new Storage.Column("code", Storage.Type.TEXT, false, false, null, null)
        ));
        try (var s2 = new JdbcStorage(dbFile, List.of(v2))) {
            var ex = assertThrows(Exception.class, () -> s2.sync(false));
            assertTrue(ex.getMessage().contains("Add a default value or mark it optional"));
        }

        // Restore resets cleanly after saving a safety backup of the current DB.
        try (var s1 = new JdbcStorage(dbFile, List.of(v1))) {
            Path safety = s1.restore(manualBackup);
            assertNotNull(safety);
            assertTrue(Files.exists(safety));
        }
    }

    @Test
    void portableJsonBackupAndRestorePreservesRowsAndAuditLog(@TempDir Path dir) throws Exception {
        Path dbFile = dir.resolve("app.sqlite");
        var model = new Storage.Model("Item", "items", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null),
                new Storage.Column("active", Storage.Type.BOOLEAN, false, false, true, null)
        ));
        Path jsonBackup = dir.resolve("export.json");
        try (var storage = new JdbcStorage(dbFile, List.of(model))) {
            storage.initialize();
            storage.execute(new Storage.Call(model, Storage.Operation.CREATE, null,
                    Map.of("title", "Widget", "active", true), null, 0, "alice"));
            Path saved = storage.backup(jsonBackup);
            assertEquals(jsonBackup.toAbsolutePath().normalize(), saved);
            String json = Files.readString(saved);
            assertTrue(json.contains("jingle-backup-v1"));
            assertTrue(json.contains("Widget"));
            assertTrue(json.contains("_jingle_audit_log"));

            // Restore into a completely fresh second database (simulating SQLite -> another DB move).
            Path freshFile = dir.resolve("fresh.sqlite");
            try (var fresh = new JdbcStorage(freshFile, List.of(model))) {
                fresh.initialize();
                fresh.restore(saved);
                var page = (Storage.Result.Page) fresh.execute(new Storage.Call(
                        model, Storage.Operation.LIST, null, Map.of(), null, 10));
                assertEquals(1, page.items().size());
                assertEquals("Widget", page.items().getFirst().get("title"));
                assertEquals(true, page.items().getFirst().get("active"));
                var audit = fresh.auditLog("Item", null, 10);
                assertEquals(1, audit.size());
                assertEquals("alice", audit.getFirst().actor());
            }
        }
    }
}
