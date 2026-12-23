package com.kerosenelabs.jingle.project;

import com.kerosenelabs.jingle.project.ProjectConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Read the project name and database settings from jingle.toml. */
class ProjectConfigTest {
    @TempDir Path scratch;

    /**
     * Writes a minimal project with the supplied {@code jingle.toml} content into {@link #scratch} and loads its configuration.
     *
     * @param toml raw TOML configuration text
     * @return the loaded {@link ProjectConfig}
     * @throws IOException if writing fixture files or loading config fails
     */
    private ProjectConfig read(String toml) throws IOException {
        Files.createDirectories(scratch.resolve("resources"));
        Files.writeString(scratch.resolve("resources/home.jgl"), """
                resource Home
                    endpoint GET "/"
                        allow public
                        return {} with 200
                """);
        Files.writeString(scratch.resolve("jingle.toml"), toml);
        return ProjectConfig.load(scratch);
    }

    /**
     * Verifies both the project name and all {@code [database]} fields are read from {@code jingle.toml}.
     *
     * @throws Exception if loading the configuration fails
     */
    @Test
    void readsNameAndDatabase() throws Exception {
        var config = read("""
                name = "Sales Reports - 2024"

                [database]
                url = "jdbc:sqlite:reports.db"
                username = "reporting"
                password = "hunter2"
                """);
        assertEquals("Sales Reports - 2024", config.name().get());
        var database = config.database().get();
        assertEquals("jdbc:sqlite:reports.db", database.url());
        assertEquals("reporting", database.username());
        assertEquals("hunter2", database.password());
    }

    /**
     * Verifies omitting the {@code [database]} section leaves {@link ProjectConfig#database()} empty while still reading the name.
     *
     * @throws Exception if loading the configuration fails
     */
    @Test
    void noDatabaseSection() throws Exception {
        var config = read("""
                name = "Greetings"
                """);
        assertEquals("Greetings", config.name().get());
        assertTrue(!config.database().isPresent());
    }
}
