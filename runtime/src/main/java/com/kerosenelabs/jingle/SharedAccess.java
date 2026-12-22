package com.kerosenelabs.jingle;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;

/** Deployment-wide HTTP Basic authentication over HTTPS. */
final class SharedAccess {
    static final String CHALLENGE = "Basic realm=\"Jingle\", charset=\"UTF-8\"";
    private static final String USERNAME = "jingle";
    private final byte[] credentials;

    /**
     * Creates a shared-access guard for the given deployment password.
     *
     * @param password 24 to 256 printable non-whitespace ASCII characters
     * @throws IOException if {@code password} does not satisfy strength/format requirements
     */
    SharedAccess(String password) throws IOException {
        if (!password.matches("[!-~]{24,256}")) {
            throw new IOException("JINGLE_SHARED_PASSWORD must contain 24 to 256 printable ASCII characters without spaces.");
        }
        credentials = (USERNAME + ":" + password).getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Verifies an {@code Authorization: Basic ...} header against the configured credentials in constant time.
     *
     * @param header raw {@code Authorization} header value
     * @return {@code true} if the credentials match
     */
    boolean accepts(String header) {
        if (header == null || header.length() > 512 || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        byte[] supplied;
        try {
            supplied = Base64.getDecoder().decode(header.substring(6).strip());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        try {
            return MessageDigest.isEqual(credentials, supplied);
        } finally {
            Arrays.fill(supplied, (byte) 0);
        }
    }

    /** Browser writes must be same-origin. HTTP clients can omit browser metadata. */
    static boolean allowsWrite(String fetchSite, String origin, String host) {
        if (fetchSite != null && !fetchSite.equals("same-origin") && !fetchSite.equals("none")) return false;
        if (origin == null) return true;
        if (origin.equals("null") && "same-origin".equals(fetchSite)) return true;
        if (host == null) return false;
        try {
            var from = URI.create(origin);
            var to = URI.create("https://" + host);
            return validOrigin(from) && validOrigin(to) && from.getHost().equalsIgnoreCase(to.getHost())
                    && port(from) == port(to);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean validOrigin(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && uri.getRawPath().isEmpty();
    }

    private static int port(URI uri) {
        return uri.getPort() < 0 ? 443 : uri.getPort();
    }
}
