package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.dependencies.Dependencies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Project-level settings loaded from {@code jingle.toml}.
 *
 * @param name     optional configured display name for the project
 * @param database optional JDBC database settings from the {@code [database]} table
 */
public record ProjectConfig(Optional<String> name, Optional<Database> database) {
    /**
     * Database server settings declared under {@code [database]} in {@code jingle.toml}.
     *
     * @param url      JDBC connection URL beginning with {@code jdbc:}
     * @param username optional database username, or {@code null} when omitted
     * @param password optional database password, or {@code null} when omitted
     */
    public record Database(String url, String username, String password) {}

    /**
     * Loads project settings from {@code jingle.toml} inside {@code project}.
     *
     * @param project path to the Jingle project root
     * @return loaded configuration (with empty optionals when omitted)
     * @throws IOException if {@code jingle.toml} is unreadable or invalid
     */
    public static ProjectConfig load(Path project) throws IOException {
        var dependencies = new Dependencies(project);
        var db = dependencies.database()
                .map(d -> new Database(d.url(), d.username(), d.password()));
        return new ProjectConfig(dependencies.projectName(), db);
    }

    /**
     * Returns the configured display name, or a capitalized, human-friendly label derived from the
     * project directory name by replacing hyphens and underscores with spaces.
     *
     * <p>Falls back to {@code "Jingle"} if the directory name is absent or blank after cleanup.</p>
     *
     * @param project path to the Jingle project root
     * @return non-empty display name
     */
    public String displayName(Path project) {
        return name.orElseGet(() -> {
            Path fileName = project.toAbsolutePath().normalize().getFileName();
            String raw = fileName == null ? "Jingle" : fileName.toString();
            String words = raw.replaceAll("[-_]+", " ").strip();
            if (words.isEmpty()) return "Jingle";
            return words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
        });
    }
}
