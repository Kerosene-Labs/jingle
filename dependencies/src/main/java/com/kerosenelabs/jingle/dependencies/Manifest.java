package com.kerosenelabs.jingle.dependencies;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Deliberately narrow TOML syntax. Keep comments and declaration order when editing. */
final class Manifest {
    private static final String NAME = "[A-Za-z0-9_][A-Za-z0-9_-]*(?:\\.[A-Za-z0-9_-]+)*";
    private static final String VERSION = "[A-Za-z0-9][A-Za-z0-9._+-]*";
    private static final Pattern KEY = Pattern.compile(NAME + ":" + NAME);
    private static final Pattern ENTRY = Pattern.compile("\\s*\"([^\"]+)\"\\s*=\\s*\"([^\"]+)\"\\s*(#.*)?");
    private static final Pattern APP_NAME = Pattern.compile("name\\s*=\\s*\"([^\"\\\\\\p{Cntrl}]*)\"\\s*(#.*)?");
    private final List<String> lines;
    private final Map<String, Integer> positions = new LinkedHashMap<>();
    private final Map<String, String> versions = new LinkedHashMap<>();

    private boolean header;
    private String name;

    Manifest(String text) throws IOException {
        lines = new ArrayList<>(text.lines().toList());
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (!header && line.equals("[dependencies]")) {
                header = true;
                continue;
            }
            if (!header) {
                var app = APP_NAME.matcher(line);
                if (name != null || !app.matches() || app.group(1).isBlank()) {
                    throw new IOException("Expected one name = \"App name\" before [dependencies] in jingle.toml at line " + (i + 1) + ".");
                }
                name = app.group(1).strip();
                continue;
            }
            var match = ENTRY.matcher(line);
            if (!match.matches() || positions.putIfAbsent(match.group(1), i) != null) {
                throw new IOException("Invalid or duplicate dependency in jingle.toml at line " + (i + 1) + ".");
            }
            validate(match.group(1), match.group(2));
            versions.put(match.group(1), match.group(2));
        }
    }

    private static void validate(String key, String version) throws IOException {
        if (!KEY.matcher(key).matches() || !version.matches(VERSION)
                || version.equalsIgnoreCase("LATEST") || version.equalsIgnoreCase("RELEASE")
                || version.toUpperCase(java.util.Locale.ROOT).endsWith("SNAPSHOT")
                || version.matches(".*-\\d{8}\\.\\d{6}-\\d+")) {
            throw new IOException("Expected group:artifact:version with an exact release version.");
        }
    }

    void add(String coordinate) throws IOException {
        int colon = coordinate.lastIndexOf(':');
        if (colon < 0) throw new IOException("Expected group:artifact:version.");
        String key = coordinate.substring(0, colon);
        String version = coordinate.substring(colon + 1);
        validate(key, version);
        Integer index = positions.get(key);
        if (index == null) {
            if (!header) lines.addAll(List.of("", "[dependencies]"));
            header = true;
            lines.add("\"" + key + "\" = \"" + version + "\"");
        } else {
            String line = lines.get(index);
            var match = ENTRY.matcher(line);
            if (!match.matches()) throw new IllegalStateException();
            lines.set(index, line.substring(0, match.start(2)) + version + line.substring(match.end(2)));
        }
        versions.put(key, version);
    }

    void remove(String key) throws IOException {
        Integer index = positions.get(key);
        if (index == null) throw new IOException("No direct dependency " + key + " in jingle.toml.");
        lines.remove(index.intValue());
        versions.remove(key);
    }

    /** The name that the project gives itself, or null. */
    String name() {
        return name;
    }

    List<String> coordinates() {
        return versions.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList();
    }

    String render() {
        return String.join("\n", lines) + "\n";
    }

    static void validateLocked(String coordinate) throws IOException {
        String[] parts = coordinate.split(":", -1);
        if ((parts.length != 4 && parts.length != 5) || !parts[2].equals("jar")
                || (parts.length == 5 && !parts[3].matches(NAME))) {
            throw new IOException("Expected a release JAR in jingle.lock.");
        }
        validate(parts[0] + ":" + parts[1], parts[parts.length - 1]);
    }
}
