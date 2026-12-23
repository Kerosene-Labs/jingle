package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** In-process unit tests covering CLI subcommands, database lifecycle, audit output, user management, and terminal sanitization. */
class MainUnitTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static Main CLI;
    @TempDir Path temp;

    /**
     * Lazily initializes and caches a shared {@link Main} instance configured for in-process testing.
     *
     * @return cached {@link Main} instance
     * @throws Exception if creating the test instance fails
     */
    private static synchronized Main cli() throws Exception {
        if (CLI == null) CLI = Main.createForTesting();
        return CLI;
    }

    /** Captured exit code and UTF-8 stdout/stderr output from an in-process CLI invocation. */
    private record RunResult(int code, String out, String err) {}

    /**
     * Invokes {@link Main#runArgs} with stdout and stderr temporarily captured into UTF-8 buffers.
     *
     * @param args CLI arguments to execute
     * @return exit code and captured output streams
     * @throws Exception if executing the CLI fails
     */
    private static RunResult runCli(String... args) throws Exception {
        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        var outBuf = new ByteArrayOutputStream();
        var errBuf = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBuf, true, StandardCharsets.UTF_8));
            int code = cli().runArgs(args);
            return new RunResult(code, outBuf.toString(StandardCharsets.UTF_8), errBuf.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(origOut);
            System.setErr(origErr);
        }
    }

    /**
     * Exercises help/version, scaffolding, checking, inspection, analysis, formatting, SQLite init/eval/audit/status/sync/backup/restore, and user CRUD.
     *
     * @throws Exception if any CLI invocation or file operation fails
     */
    @Test
    void exercisesDbLifecycleAuditUsersCheckFmtInspectAnalyzeAndEval() throws Exception {
        // --help and --version
        assertEquals(0, runCli("--help").code());
        assertTrue(runCli("--version").out().contains("jingle"));
        assertEquals(2, runCli("unknown-subcommand").code());

        // new, inspect, check, analyze, fmt
        Path app = temp.resolve("demo_app");
        assertEquals(0, runCli("new", app.toString()).code());
        assertEquals(0, runCli("check", app.toString()).code());
        assertTrue(JSON.readTree(runCli("check", "--json", app.toString()).out()).path("ok").asBoolean());
        assertTrue(JSON.readTree(runCli("inspect", app.toString()).out()).has("routes"));
        assertTrue(JSON.readTree(runCli("analyze", app.toString()).out()).has("symbols"));
        assertEquals(0, runCli("analyze", app.toString(), "--at", "resources/reports/report.jgl:8:26").code());
        assertEquals(0, runCli("fmt", "--check", app.toString()).code());

        // Persistent app: db init, eval (CREATE/PATCH), audit, db status, db sync, db backup/backups/restore, users
        Path crm = temp.resolve("mini_crm");
        Path dealFile = crm.resolve("resources/deals/deal.jgl");
        Files.createDirectories(dealFile.getParent());
        Files.writeString(dealFile, """
                persistent web resource Deal
                    has name as Text
                    has stage as one of "open", "won" default "open"
                    access
                        public has create, list, update
                """);
        Path dbFile = temp.resolve("crm.sqlite");

        assertEquals(0, runCli("db", "init", crm.toString(), "--database", dbFile.toString()).code());
        var created = runCli("eval", crm.toString(), "/api/deals", "--method", "POST",
                "--body", "{\"name\":\"Renewal\"}", "--database", dbFile.toString());
        assertEquals(0, created.code());
        String dealId = JSON.readTree(created.out()).at("/body/id").asText();

        var updated = runCli("eval", crm.toString(), "/api/deals/" + dealId, "--method", "PATCH",
                "--body", "{\"stage\":\"won\"}", "--database", dbFile.toString());
        assertEquals(0, updated.code());
        assertEquals("won", JSON.readTree(updated.out()).at("/body/stage").asText());

        // BUG-03: jingle audit text and --json
        var auditText = runCli("audit", crm.toString(), "--database", dbFile.toString(), "--limit", "5");
        assertEquals(0, auditText.code());
        assertTrue(auditText.out().contains("UPDATE") && auditText.out().contains("Deal"), auditText.out());
        var auditJson = runCli("audit", crm.toString(), "--database", dbFile.toString(), "--resource", "Deal", "--json");
        assertEquals(0, auditJson.code());
        assertEquals(2, JSON.readTree(auditJson.out()).path("items").size());

        // Evolve schema and run db status + db sync --plan + db sync
        Files.writeString(dealFile, """
                persistent web resource Deal
                    has name as Text
                    has stage as one of "open", "won" default "open"
                    has notes as Text optional
                    access
                        public has create, list, update
                """);
        assertEquals(0, runCli("fmt", crm.toString()).code());
        var statusBefore = runCli("db", "status", crm.toString(), "--database", dbFile.toString());
        assertEquals(0, statusBefore.code());
        assertTrue(statusBefore.out().contains("notes"), statusBefore.out());
        assertEquals(0, runCli("db", "status", crm.toString(), "--database", dbFile.toString(), "--json").code());
        assertEquals(0, runCli("db", "sync", crm.toString(), "--plan", "--database", dbFile.toString()).code());
        assertEquals(0, runCli("db", "sync", crm.toString(), "--database", dbFile.toString()).code());
        // Eval succeeds right after db sync (validateSchema passes!)
        assertEquals(200, JSON.readTree(runCli("eval", crm.toString(), "/api/deals",
                "--database", dbFile.toString()).out()).path("status").asInt());

        // Backup, backups, restore
        Path backupOut = temp.resolve("manual-backup.json");
        assertEquals(0, runCli("db", "backup", crm.toString(), "--out", backupOut.toString(),
                "--database", dbFile.toString()).code());
        assertEquals(0, runCli("db", "backups", crm.toString(), "--database", dbFile.toString()).code());
        assertEquals(0, runCli("db", "restore", crm.toString(), "--file", backupOut.toString(),
                "--database", dbFile.toString()).code());

        // User management CLI (including minimum password length check)
        assertEquals(2, runCli("user-add", crm.toString(), "admin@example.com",
                "--password", "short", "--database", dbFile.toString()).code());
        assertEquals(0, runCli("user-add", crm.toString(), "admin@example.com",
                "--password", "strong-pass-123", "--role", "admin", "--database", dbFile.toString()).code());
        assertTrue(runCli("user-list", crm.toString(), "--database", dbFile.toString()).out().contains("admin@example.com"));
        assertEquals(0, runCli("user-remove", crm.toString(), "admin@example.com", "--database", dbFile.toString()).code());
    }

    /** Verifies {@link Main#sanitizeTerminalText} strips ANSI escape and bell control characters while preserving tabs. */
    @Test
    void sanitizesTerminalControlSequencesInDiagnostics() {
        String sanitized = Main.sanitizeTerminalText("bad \u001b[31mred\u0007\ttext");
        assertFalse(sanitized.contains("\u001b"));
        assertFalse(sanitized.contains("\u0007"));
        assertTrue(sanitized.contains("\t"));
    }
}
