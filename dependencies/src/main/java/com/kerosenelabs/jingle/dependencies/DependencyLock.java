package com.kerosenelabs.jingle.dependencies;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parsed representation of a {@code jingle.lock} file pinning transitive runtime JAR artifacts.
 *
 * <p>Order is significant both for direct dependencies (captured in {@code inputs}) and for the
 * resolved classpath (captured in the iteration order of {@code jars}).</p>
 *
 * @param inputs header fingerprint line in {@code jingle-v1 <sha256>} form representing the ordered
 *               direct dependencies from {@code jingle.toml}
 * @param jars   ordered map from validated release JAR coordinates to lowercase 64-character
 *               hexadecimal SHA-256 digests
 */
record DependencyLock(String inputs, Map<String, String> jars) {
    /**
     * Computes the lockfile header fingerprint for the ordered list of direct coordinates.
     *
     * @param coordinates ordered {@code group:artifact:version} coordinates from {@code jingle.toml}
     * @return {@code jingle-v1 <sha256>} header line
     */
    static String inputs(List<String> coordinates) {
        return "jingle-v1 " + digest(String.join("\n", coordinates));
    }

    /**
     * Parses and validates a {@code jingle.lock} file.
     *
     * @param text raw contents of {@code jingle.lock}
     * @return parsed dependency lock
     * @throws IOException if the lockfile header, coordinates, or SHA-256 hashes are invalid
     */
    static DependencyLock parse(String text) throws IOException {
        var lines = text.lines().toList();
        if (lines.isEmpty() || !lines.getFirst().matches("jingle-v1 [a-f0-9]{64}")) throw invalid();
        var jars = new LinkedHashMap<String, String>();
        for (String line : lines.subList(1, lines.size())) {
            String[] pair = line.split(" ", -1);
            if (pair.length != 2 || !pair[1].matches("[a-f0-9]{64}") || jars.put(pair[0], pair[1]) != null) {
                throw invalid();
            }
            Manifest.validateLocked(pair[0]);
        }
        return new DependencyLock(lines.getFirst(), jars);
    }

    /**
     * Creates a standard exception for malformed {@code jingle.lock} contents.
     *
     * @return new {@link IOException} instructing the user to restore or remove {@code jingle.lock}
     */
    private static IOException invalid() {
        return new IOException("Invalid jingle.lock. Restore the committed file or remove it to resolve again.");
    }

    /**
     * Renders this lockfile in canonical line-oriented format with a trailing newline.
     *
     * @return serialized lockfile contents
     */
    String render() {
        var text = new StringBuilder(inputs).append('\n');
        jars.forEach((name, hash) -> text.append(name).append(' ').append(hash).append('\n'));
        return text.toString();
    }

    /**
     * Computes the lowercase hexadecimal SHA-256 digest of a UTF-8 string.
     *
     * @param text input text to hash
     * @return 64-character hex digest
     */
    static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Computes the lowercase hexadecimal SHA-256 digest of a file's bytes.
     *
     * @param path path to the file to hash
     * @return 64-character hex digest
     * @throws IOException if the file cannot be read
     */
    static String digest(Path path) throws IOException {
        var hash = sha256();
        try (var out = new DigestOutputStream(OutputStream.nullOutputStream(), hash)) {
            Files.copy(path, out);
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    /**
     * Returns a new {@link MessageDigest} instance configured for SHA-256.
     *
     * @return SHA-256 message digest
     */
    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
