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

/** Order is significant both for direct dependencies and for the resolved classpath. */
record DependencyLock(String inputs, Map<String, String> jars) {
    static String inputs(List<String> coordinates) {
        return "jingle-v1 " + digest(String.join("\n", coordinates));
    }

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

    private static IOException invalid() {
        return new IOException("Invalid jingle.lock. Restore the committed file or remove it to resolve again.");
    }

    String render() {
        var text = new StringBuilder(inputs).append('\n');
        jars.forEach((name, hash) -> text.append(name).append(' ').append(hash).append('\n'));
        return text.toString();
    }

    static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static String digest(Path path) throws IOException {
        var hash = sha256();
        try (var out = new DigestOutputStream(OutputStream.nullOutputStream(), hash)) {
            Files.copy(path, out);
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
