package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Program;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link AuthStore} user management, PBKDF2 password verification, session lifecycle,
 * cascading deletion, and compatibility with {@link JdbcStorage#validateSchema()}.
 */
class AuthStoreTest {
    /** Temporary directory holding the test SQLite database file. */
    @TempDir Path files;

    /**
     * Verifies user creation with lowercased email normalization, duplicate rejection,
     * password verification, redaction of password hashes from {@link AuthStore#listUsers()},
     * session creation/lookup/expiry/logout, cascading removal on user delete, and that
     * internal auth tables are ignored during schema validation.
     *
     * @throws Exception if database initialization or auth operations fail unexpectedly
     */
    @Test
    void managesUsersSessionsAndIgnoresInternalTablesInSchemaValidation() throws Exception {
        var program = Program.parse("""
                persistent web resource Item
                    has name as Text
                    access
                        public has list
                """);
        Path file = files.resolve("auth.sqlite");
        try (var storage = new JdbcStorage(file, program.models())) {
            storage.initialize();
            var auth = storage.auth();
            auth.initialize();
            assertFalse(auth.hasUsers());

            var ada = auth.addUser("Ada@Example.com", "correct-horse-battery-staple", "admin");
            assertEquals("ada@example.com", ada.email());
            assertEquals("admin", ada.role());
            assertTrue(auth.hasUsers());

            // Duplicate email is rejected
            assertThrows(IOException.class, () -> auth.addUser("ada@example.com", "other", "user"));

            // Password verification
            assertTrue(auth.authenticate("ADA@example.com", "correct-horse-battery-staple").isPresent());
            assertTrue(auth.authenticate("ada@example.com", "wrong").isEmpty());
            assertTrue(auth.authenticate("nobody@example.com", "correct-horse-battery-staple").isEmpty());

            // Public listing never includes password hashes
            var users = auth.listUsers();
            assertEquals(List.of(ada), users);

            // Sessions: create, lookup, logout, expiry
            String token = auth.createSession(ada, Duration.ofHours(1));
            assertEquals(ada, auth.findSession(token).orElseThrow());
            assertTrue(auth.findSession("bogus-token").isEmpty());

            String expired = auth.createSession(ada, Duration.ofSeconds(-1));
            assertTrue(auth.findSession(expired).isEmpty());

            auth.deleteSession(token);
            assertTrue(auth.findSession(token).isEmpty());

            // Schema validation ignores _jingle_users and _jingle_sessions
            assertDoesNotThrow(storage::validateSchema);

            // Remove user cascades to their sessions
            String active = auth.createSession(ada, Duration.ofHours(1));
            assertTrue(auth.removeUser("ada@example.com"));
            assertFalse(auth.removeUser("ada@example.com"));
            assertTrue(auth.findSession(active).isEmpty());
            assertFalse(auth.hasUsers());
        }
    }
}
