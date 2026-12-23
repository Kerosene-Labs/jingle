package com.kerosenelabs.jingle.dependencies;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Parser and line-preserving editor for Jingle's deliberately narrow {@code jingle.toml} format.
 *
 * <p>Supports an optional top-level {@code name = "..."} setting, a {@code [dependencies]} table
 * of exact {@code "group:artifact" = "version"} release entries, and a {@code [database]} table
 * with a required {@code url = "jdbc:..."} plus optional {@code username} and {@code password}.
 * Comments, blank lines, and declaration order are preserved when editing dependencies.</p>
 */
final class Manifest {
    private static final String NAME = "[A-Za-z0-9_][A-Za-z0-9_-]*(?:\\.[A-Za-z0-9_-]+)*";
    private static final String VERSION = "[A-Za-z0-9][A-Za-z0-9._+-]*";
    private static final Pattern KEY = Pattern.compile(NAME + ":" + NAME);
    private static final Pattern ENTRY = Pattern.compile("\\s*\"([^\"]+)\"\\s*=\\s*\"([^\"]+)\"\\s*(#.*)?");
    private static final Pattern DB_ENTRY = Pattern.compile("(url|username|password)\\s*=\\s*\"([^\"\\\\\\p{Cntrl}]*)\"\\s*(#.*)?");
    private static final Pattern APP_NAME = Pattern.compile("name\\s*=\\s*\"([^\"\\\\\\p{Cntrl}]*)\"\\s*(#.*)?");
    private final List<String> lines;
    private final Map<String, Integer> positions = new LinkedHashMap<>();
    private final Map<String, String> versions = new LinkedHashMap<>();
    private final Map<String, String> database = new LinkedHashMap<>();

    /** Active TOML section while scanning {@code jingle.toml} line by line. */
    private enum Section {
        /** Top-level section before any table header (allows only a single {@code name}). */
        TOP,
        /** The {@code [dependencies]} table mapping {@code group:artifact} to exact release versions. */
        DEPENDENCIES,
        /** The {@code [database]} table configuring JDBC connection settings. */
        DATABASE
    }

    private boolean hasDependencies;
    private boolean hasDatabase;
    private String name;

    /**
     * Parses a {@code jingle.toml} manifest while preserving original lines and comments for editing.
     *
     * @param text raw contents of {@code jingle.toml}
     * @throws IOException if syntax, sections, or dependency coordinates are invalid
     */
    Manifest(String text) throws IOException {
        lines = new ArrayList<>(text.lines().toList());
        Section section = Section.TOP;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.equals("[dependencies]")) {
                if (hasDependencies) throw new IOException("Duplicate [dependencies] section in jingle.toml at line " + (i + 1) + ".");
                hasDependencies = true;
                section = Section.DEPENDENCIES;
                continue;
            }
            if (line.equals("[database]")) {
                if (hasDatabase) throw new IOException("Duplicate [database] section in jingle.toml at line " + (i + 1) + ".");
                hasDatabase = true;
                section = Section.DATABASE;
                continue;
            }
            switch (section) {
                case TOP -> {
                    var app = APP_NAME.matcher(line);
                    if (name != null || !app.matches() || app.group(1).isBlank()) {
                        throw new IOException("Expected one name = \"App name\" before [dependencies] in jingle.toml at line " + (i + 1) + ".");
                    }
                    name = app.group(1).strip();
                }
                case DATABASE -> {
                    var entry = DB_ENTRY.matcher(line);
                    if (!entry.matches() || database.putIfAbsent(entry.group(1), entry.group(2)) != null) {
                        throw new IOException("Invalid or duplicate setting in [database] in jingle.toml at line " + (i + 1) + ".");
                    }
                }
                case DEPENDENCIES -> {
                    var match = ENTRY.matcher(line);
                    if (!match.matches() || positions.putIfAbsent(match.group(1), i) != null) {
                        throw new IOException("Invalid or duplicate dependency in jingle.toml at line " + (i + 1) + ".");
                    }
                    validate(match.group(1), match.group(2));
                    versions.put(match.group(1), match.group(2));
                }
            }
        }
        if (hasDatabase) {
            String url = database.get("url");
            if (url == null || !url.startsWith("jdbc:") || url.length() <= "jdbc:".length()) {
                throw new IOException("Expected url = \"jdbc:...\" in [database] in jingle.toml.");
            }
        }
    }

    /**
     * Validates that a dependency key and version identify a concrete Maven release artifact.
     *
     * <p>Rejects {@code LATEST}, {@code RELEASE}, {@code -SNAPSHOT} suffixes, and timestamped
     * snapshot qualifiers ({@code -YYYYMMDD.HHMMSS-N}).</p>
     *
     * @param key     dependency identifier in {@code group:artifact} form
     * @param version exact release version string
     * @throws IOException if either the key or version violates the allowed pattern or is non-reproducible
     */
    private static void validate(String key, String version) throws IOException {
        if (!KEY.matcher(key).matches() || !version.matches(VERSION)
                || version.equalsIgnoreCase("LATEST") || version.equalsIgnoreCase("RELEASE")
                || version.toUpperCase(java.util.Locale.ROOT).endsWith("SNAPSHOT")
                || version.matches(".*-\\d{8}\\.\\d{6}-\\d+")) {
            throw new IOException("Expected group:artifact:version with an exact release version.");
        }
    }

    /**
     * Adds a new dependency or updates the version of an existing one in the manifest.
     *
     * @param coordinate Maven coordinate in {@code group:artifact:version} form
     * @throws IOException if the coordinate or version is invalid
     */
    void add(String coordinate) throws IOException {
        int colon = coordinate.lastIndexOf(':');
        if (colon < 0) throw new IOException("Expected group:artifact:version.");
        String key = coordinate.substring(0, colon);
        String version = coordinate.substring(colon + 1);
        validate(key, version);
        Integer index = positions.get(key);
        if (index == null) {
            if (!hasDependencies) {
                if (!lines.isEmpty()) lines.add("");
                lines.add("[dependencies]");
                hasDependencies = true;
                lines.add("\"" + key + "\" = \"" + version + "\"");
            } else {
                int insertAt = lines.size();
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).strip().equals("[dependencies]")) {
                        insertAt = i + 1;
                        while (insertAt < lines.size() && !lines.get(insertAt).strip().startsWith("[")) insertAt++;
                        break;
                    }
                }
                lines.add(insertAt, "\"" + key + "\" = \"" + version + "\"");
            }
        } else {
            String line = lines.get(index);
            var match = ENTRY.matcher(line);
            if (!match.matches()) throw new IllegalStateException();
            lines.set(index, line.substring(0, match.start(2)) + version + line.substring(match.end(2)));
        }
        versions.put(key, version);
    }

    /**
     * Removes a direct dependency entry from the manifest.
     *
     * @param key dependency key in {@code group:artifact} form
     * @throws IOException if {@code key} is not declared in {@code jingle.toml}
     */
    void remove(String key) throws IOException {
        Integer index = positions.get(key);
        if (index == null) throw new IOException("No direct dependency " + key + " in jingle.toml.");
        lines.remove(index.intValue());
        versions.remove(key);
    }

    /**
     * Returns the project name declared at the top level of {@code jingle.toml}, or {@code null} if omitted.
     *
     * @return stripped project display name, or {@code null}
     */
    String name() {
        return name;
    }

    /**
     * Returns the {@code [database]} configuration, or {@code null} when the section is omitted.
     *
     * @return parsed database settings, or {@code null}
     */
    Dependencies.Database database() {
        if (!hasDatabase) return null;
        return new Dependencies.Database(database.get("url"), database.get("username"), database.get("password"));
    }

    /**
     * Returns direct dependency coordinates in declaration order.
     *
     * @return immutable list of {@code group:artifact:version} strings
     */
    List<String> coordinates() {
        return versions.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList();
    }

    /**
     * Renders the modified manifest back to text with a trailing newline.
     *
     * @return rendered {@code jingle.toml} contents
     */
    String render() {
        return String.join("\n", lines) + "\n";
    }

    /**
     * Validates that a locked coordinate refers to an exact release JAR artifact.
     *
     * @param coordinate Aether artifact coordinate from {@code jingle.lock}
     * @throws IOException if the coordinate is not a release JAR
     */
    static void validateLocked(String coordinate) throws IOException {
        String[] parts = coordinate.split(":", -1);
        if ((parts.length != 4 && parts.length != 5) || !parts[2].equals("jar")
                || (parts.length == 5 && !parts[3].matches(NAME))) {
            throw new IOException("Expected a release JAR in jingle.lock.");
        }
        validate(parts[0] + ":" + parts[1], parts[parts.length - 1]);
    }
}
