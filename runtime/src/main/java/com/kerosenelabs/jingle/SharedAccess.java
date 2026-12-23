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

    /**
     * Validates that browser writes originate from the same HTTPS scheme, host, and port.
     * Non-browser HTTP clients may omit {@code Sec-Fetch-Site} and {@code Origin}.
     *
     * @param fetchSite value of {@code Sec-Fetch-Site} header (may be {@code null})
     * @param origin    value of {@code Origin} header (may be {@code null})
     * @param host      value of {@code Host} header (may be {@code null})
     * @return {@code true} if the write request passes same-origin CSRF checks
     */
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

    /**
     * Checks that {@code uri} is an HTTPS origin URI with a host and no userinfo, path, query, or fragment.
     *
     * @param uri parsed origin or {@code https://Host} URI
     * @return {@code true} if structurally valid as an HTTPS origin
     */
    private static boolean validOrigin(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && uri.getRawPath().isEmpty();
    }

    /**
     * Returns the explicit URI port, defaulting to {@code 443} for HTTPS when unspecified.
     *
     * @param uri parsed HTTPS URI
     * @return effective TCP port number
     */
    private static int port(URI uri) {
        return uri.getPort() < 0 ? 443 : uri.getPort();
    }
}
