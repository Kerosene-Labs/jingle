package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests partial {@code UPDATE} (PATCH) persistence semantics and newest-first audit
 * trail recording in {@link JdbcStorage}.
 */
class PatchAndAuditTest {
    /**
     * Verifies that {@code UPDATE} modifies only explicitly supplied columns while
     * preserving omitted fields, and that {@code CREATE}, {@code UPDATE}, and {@code DELETE}
     * mutations are recorded in {@link JdbcStorage#auditLog} newest-first with actors and payloads.
     *
     * @param dir temporary directory for the test SQLite database
     * @throws Exception if storage operations fail unexpectedly
     */
    @Test
    void partialUpdatePreservesOmittedFieldsAndRecordsAuditTrail(@TempDir Path dir) throws Exception {
        var model = new Storage.Model("Ticket", "tickets", true, List.of(
                new Storage.Column("title", Storage.Type.TEXT, false, false, null, null),
                new Storage.Column("status", Storage.Type.TEXT, false, false, "open", null,
                        List.of("open", "in_progress", "closed")),
                new Storage.Column("note", Storage.Type.TEXT, true, false, null, null)
        ));
        var storage = new JdbcStorage(dir.resolve("test.sqlite"), List.of(model));
        storage.initialize();

        // CREATE
        var created = (Storage.Result.Row) storage.execute(new Storage.Call(
                model, Storage.Operation.CREATE, null,
                Map.of("title", "Fix login", "status", "open", "note", "Repro confirmed"),
                null, 0, "alice"));
        UUID id = UUID.fromString((String) created.fields().get("id"));
        assertEquals("open", created.fields().get("status"));

        // UPDATE (PATCH) only changes status, leaving title and note untouched.
        var patched = (Storage.Result.Row) storage.execute(new Storage.Call(
                model, Storage.Operation.UPDATE, id,
                Map.of("status", "in_progress"),
                null, 0, "bob"));
        assertEquals("Fix login", patched.fields().get("title"));
        assertEquals("in_progress", patched.fields().get("status"));
        assertEquals("Repro confirmed", patched.fields().get("note"));

        // DELETE
        assertEquals(Storage.Result.Status.DELETED, storage.execute(new Storage.Call(
                model, Storage.Operation.DELETE, id, Map.of(), null, 0, "carol")));

        // Audit trail records all 3 mutations newest-first with actors and payloads.
        var entries = storage.auditLog("Ticket", id.toString(), 10);
        assertEquals(3, entries.size());
        assertEquals("DELETE", entries.get(0).operation());
        assertEquals("carol", entries.get(0).actor());
        assertEquals("UPDATE", entries.get(1).operation());
        assertEquals("bob", entries.get(1).actor());
        assertTrue(entries.get(1).changesJson().contains("\"in_progress\""));
        assertEquals("CREATE", entries.get(2).operation());
        assertEquals("alice", entries.get(2).actor());
    }
}
