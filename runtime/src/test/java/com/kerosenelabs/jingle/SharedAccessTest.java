package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link SharedAccess} Basic credential validation and same-origin write checks.
 */
class SharedAccessTest {
    /** Test deployment credential meeting the minimum length requirement. */
    private static final String PASSWORD = "test-only-deployment-credential";

    /**
     * Verifies minimum credential length enforcement, case-insensitive {@code Basic}
     * scheme handling, exact username/password matching, and rejection of invalid Base64,
     * wrong schemes, or {@code null} headers.
     *
     * @throws IOException if constructing {@link SharedAccess} fails unexpectedly
     */
    @Test
    void acceptsOnlyTheConfiguredBasicCredential() throws IOException {
        assertThrows(IOException.class, () -> new SharedAccess("too-short"));
        var access = new SharedAccess(PASSWORD);

        assertTrue(access.accepts("bAsIc " + encoded("jingle", PASSWORD)));
        assertFalse(access.accepts("Basic " + encoded("other", PASSWORD)));
        assertFalse(access.accepts("Basic " + encoded("jingle", PASSWORD + "-wrong")));
        assertFalse(access.accepts("Basic invalid!"));
        assertFalse(access.accepts("Bearer " + encoded("jingle", PASSWORD)));
        assertFalse(access.accepts(null));
    }

    /**
     * Verifies that {@link SharedAccess#allowsWrite} accepts matching HTTPS origins
     * (normalizing default port 443 and host case) and {@code same-origin} fetch metadata,
     * while rejecting cross-site, non-HTTPS, mismatched-port, {@code null}, or malformed origins.
     */
    @Test
    void checksOriginWithTheEffectiveHttpsPort() {
        assertTrue(SharedAccess.allowsWrite(null, "https://crm.example.test", "crm.example.test:443"));
        assertTrue(SharedAccess.allowsWrite("same-origin", "https://crm.example.test:8443", "CRM.example.test:8443"));
        assertTrue(SharedAccess.allowsWrite("same-origin", "null", "crm.example.test"));
        assertTrue(SharedAccess.allowsWrite(null, null, "crm.example.test"));
        assertFalse(SharedAccess.allowsWrite("same-site", "https://crm.example.test", "crm.example.test"));
        assertFalse(SharedAccess.allowsWrite(null, "https://crm.example.test:8443", "crm.example.test"));
        assertFalse(SharedAccess.allowsWrite(null, "http://crm.example.test", "crm.example.test"));
        assertFalse(SharedAccess.allowsWrite(null, "https://other.example.test", "crm.example.test"));
        assertFalse(SharedAccess.allowsWrite(null, "null", "crm.example.test"));
        assertFalse(SharedAccess.allowsWrite(null, "https://crm.example.test", null));
        assertFalse(SharedAccess.allowsWrite(null, "https://not a host", "crm.example.test"));
    }

    /**
     * Base64-encodes a {@code user:password} Basic auth credential using US-ASCII bytes.
     *
     * @param user     credential username
     * @param password credential password
     * @return Base64-encoded credential string
     */
    private static String encoded(String user, String password) {
        return Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.US_ASCII));
    }
}
