package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end integration tests invoking the packaged {@code target/jingle.jar} CLI across projects, SQLite, dependencies, and diagnostics. */
class CliIT {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Path EXAMPLES = Path.of("../docs/examples");
    @TempDir Path directory;

    /**
     * Builds a {@link ProcessBuilder} running the packaged Jingle CLI JAR with credential environment variables cleared.
     *
     * @param args CLI arguments to pass after {@code -jar target/jingle.jar}
     * @return configured {@link ProcessBuilder}
     */
    static ProcessBuilder command(String... args) {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED", "-jar", Path.of("target/jingle.jar").toAbsolutePath().toString()));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command);
        process.environment().remove("JINGLE_SHARED_PASSWORD");
        process.environment().remove("JINGLE_TLS_PASSWORD");
        return process;
    }

    /**
     * Runs the packaged CLI with {@code args}, asserts exit code {@code status} and single-stream output, and returns the trimmed output.
     *
     * @param status expected process exit code
     * @param args CLI arguments
     * @return trimmed stdout or stderr output
     * @throws IOException if spawning or reading process output fails
     * @throws InterruptedException if waiting for the process is interrupted
     */
    private String invoke(int status, String... args) throws IOException, InterruptedException {
        return invoke(status, command(args));
    }

    /**
     * Runs {@code command}, asserts exit code {@code status} and single-stream output, and returns the trimmed output.
     *
     * @param status expected process exit code
     * @param command prepared {@link ProcessBuilder}
     * @return trimmed stdout or stderr output
     * @throws IOException if spawning or reading process output fails
     * @throws InterruptedException if waiting for the process is interrupted
     */
    private String invoke(int status, ProcessBuilder command) throws IOException, InterruptedException {
        Path stdout = directory.resolve("out");
        Path stderr = directory.resolve("err");
        var process = command.redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            String out = Files.readString(stdout);
            String err = Files.readString(stderr);
            assertEquals(status, process.exitValue(), () -> String.join(" ", command.command()) + "\n" + err);
            assertTrue(out.isEmpty() || err.isEmpty(), "CLI output must use one stream");
            if (status == 0) {
                assertEquals("", err);
            }
            return (out.isEmpty() ? err : out).strip();
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Verifies non-loopback binds require both TLS keystore and shared password and that TLS keystore errors never echo the password.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void refusesNetworkBindWithoutCredentialsAndConfiguredTls() throws Exception {
        String project = EXAMPLES.resolve("greeting").toString();
        var unsafe = command("run", project, "--host", "0.0.0.0", "--port", "0");
        unsafe.environment().remove("JINGLE_SHARED_PASSWORD");
        assertTrue(invoke(2, unsafe).contains("requires --tls-keystore and JINGLE_SHARED_PASSWORD"));

        var missingPassword = command("run", project, "--tls-keystore", "missing.p12", "--port", "0");
        missingPassword.environment().remove("JINGLE_TLS_PASSWORD");
        assertTrue(invoke(2, missingPassword).contains("Set JINGLE_TLS_PASSWORD"));

        var badKeystore = command("run", project, "--tls-keystore", "missing.p12", "--port", "0");
        badKeystore.environment().put("JINGLE_TLS_PASSWORD", "local-test-only");
        String error = invoke(2, badKeystore);
        assertTrue(error.contains("Cannot load the PKCS#12 TLS keystore"));
        assertFalse(error.contains("local-test-only"));
    }

    /**
     * Verifies relational model checking, inspection, {@code db-init} idempotence, and cross-process CRUD evaluation on SQLite.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void initializesRelationalModelsAndOpensThemAcrossProcesses() throws Exception {
        String project = EXAMPLES.resolve("directory").toString();
        String database = directory.resolve("directory data.sqlite").toString();
        assertTrue(invoke(0, "check", project).startsWith("OK"));
        assertTrue(invoke(1, "check", "../fixtures/invalid/persistent-reference").contains("JGL210"));
        var inspection = JSON.readTree(invoke(0, "inspect", project));
        assertEquals("Customer", inspection.at("/models/0/name").asText());
        assertEquals("Customer", inspection.at("/models/1/columns/0/references").asText());
        assertTrue(invoke(2, "eval", project, "/api/customers", "--database", database).contains("db-init"));
        assertFalse(Files.exists(Path.of(database)));
        invoke(0, "db-init", project, "--database", database);
        invoke(0, "db-init", project, "--database", database);

        var created = JSON.readTree(invoke(0, "eval", project, "/api/customers", "--database", database,
                "--method", "POST", "--body", "{\"name\":\"Ada\",\"email\":\"ada@example.test\"}"));
        assertEquals(201, created.path("status").asInt());
        String id = created.at("/body/id").asText();
        var loaded = JSON.readTree(invoke(0, "eval", project, "/api/customers/" + id, "--database", database));
        assertEquals(200, loaded.path("status").asInt());
        assertEquals(created.path("body"), loaded.path("body"));
        assertTrue(loaded.at("/body/active").asBoolean());
        assertFalse(loaded.path("body").has("nickname"));
    }

    /**
     * Exercises the CRM example from company creation through contact, deal, activity follow-up, update, and foreign-key delete conflicts.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void crmTracksADealFromAccountToFollowUp() throws Exception {
        String project = EXAMPLES.resolve("crm").toString();
        assertTrue(invoke(0, "check", project).startsWith("OK"));
        String database = directory.resolve("crm.sqlite").toString();
        invoke(0, "db-init", project, "--database", database);

        var company = crmRequest(database, 201, "POST", "/api/sales/companies", """
                {"code":"northline","name":"Northline Parts","accountOwner":"Maya"}
                """);
        String companyId = company.path("id").asText();
        var contact = crmRequest(database, 201, "POST", "/api/sales/contacts", """
                {"companyId":"%s","name":"Nadia Ellis","email":"nadia@northline.example"}
                """.formatted(companyId));
        assertFalse(contact.path("emailOptIn").asBoolean(true));

        var deal = crmRequest(database, 201, "POST", "/api/sales/deals", """
                {"companyId":"%s","name":"Warehouse rollout","amountCents":1250000}
                """.formatted(companyId));
        String dealId = deal.path("id").asText();
        assertEquals("qualified", deal.path("stage").asText());

        String exampleFollowUp = """
                {"dealId":"%s","kind":"task","summary":"Send the rollout plan","recordedOn":"2026-12-18","followUpOn":"2027-01-04"}
                """.formatted(dealId);
        var activity = crmRequest(database, 201, "POST", "/api/ops/activities", exampleFollowUp);
        assertFalse(activity.path("complete").asBoolean(true));
        assertEquals(activity, crmRequest(database, 200, "GET", "/api/ops/activities/" + activity.path("id").asText(), null));

        var proposal = crmRequest(database, 200, "PUT", "/api/sales/deals/" + dealId, """
                {"companyId":"%s","name":"Warehouse rollout","amountCents":1250000,"stage":"proposal"}
                """.formatted(companyId));
        assertEquals("proposal", proposal.path("stage").asText());
        assertEquals("storage_conflict", crmRequest(database, 409, "DELETE", "/api/sales/companies/" + companyId, null)
                .path("code").asText());
        assertEquals("storage_conflict", crmRequest(database, 409, "DELETE", "/api/sales/deals/" + dealId, null)
                .path("code").asText());
    }

    /**
     * Evaluates one HTTP request against the CRM example backed by {@code database} and asserts its HTTP status.
     *
     * @param database path to the SQLite database file
     * @param status expected HTTP status code
     * @param method HTTP method
     * @param target request path
     * @param body optional JSON request body
     * @return parsed JSON response body
     * @throws IOException if invoking the CLI fails
     * @throws InterruptedException if waiting for the CLI is interrupted
     */
    private JsonNode crmRequest(String database, int status, String method, String target, String body)
            throws IOException, InterruptedException {
        var args = new ArrayList<>(List.of("eval", EXAMPLES.resolve("crm").toString(), target,
                "--database", database, "--method", method));
        if (body != null) args.addAll(List.of("--body", body));
        var response = JSON.readTree(invoke(0, args.toArray(String[]::new)));
        assertEquals(status, response.path("status").asInt(), response.toString());
        return response.path("body");
    }

    /**
     * Verifies SQLite databases are not created during {@code check} or rejected requests and persist CRUD operations across CLI processes.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void sqlitePersistsAcrossProcessesAndOnlyOpensDuringExecution() throws Exception {
        String project = EXAMPLES.resolve("sqlite").toString();
        Path file = directory.resolve("my notes.sqlite");
        var check = command("check", project);
        check.environment().put("JINGLE_SQLITE", file.toString());
        invoke(0, check);
        assertFalse(Files.exists(file));

        var disabled = command("eval", project, "/api/notes/a");
        disabled.environment().remove("JINGLE_SQLITE");
        assertTrue(invoke(0, disabled).contains("java_failure"));

        assertEquals(400, note(file, "PUT", "{}").path("status").asInt());
        assertFalse(Files.exists(file));
        String body = "{\"content\":\"Ada's café ?; --\"}";
        var saved = note(file, "PUT", body);
        assertEquals(200, saved.path("status").asInt());
        assertEquals(JSON.readTree(body), saved.get("body"));
        assertTrue(Files.isRegularFile(file));
        assertEquals(saved, note(file, "GET", null));
        assertEquals(404, note(directory.resolve("other.sqlite"), "GET", null).path("status").asInt());
        note(file, "PUT", "{\"content\":\"updated\"}");
        assertEquals("updated", note(file, "GET", null).at("/body/content").asText());
        assertEquals(204, note(file, "DELETE", null).path("status").asInt());
        assertEquals(404, note(file, "GET", null).path("status").asInt());
        assertEquals(404, note(file, "DELETE", null).path("status").asInt());
    }

    /**
     * Evaluates one request against the SQLite notes example with {@code JINGLE_SQLITE} pointing to {@code file}.
     *
     * @param file SQLite database file path
     * @param method HTTP method
     * @param body optional JSON request body
     * @return parsed JSON evaluation envelope
     * @throws Exception if invoking the CLI fails
     */
    private JsonNode note(Path file, String method, String body) throws Exception {
        var request = command("eval", EXAMPLES.resolve("sqlite").toString(), "/api/notes/a", "--method", method);
        request.environment().put("JINGLE_SQLITE", file.toString());
        if (body != null) request.command().addAll(List.of("--body", body));
        return JSON.readTree(invoke(0, request));
    }

    /**
     * Verifies offline Java dependency installation, lockfile match, checking, evaluation, removal, and invalid-coordinate rejection.
     *
     * @throws Exception if copying fixtures or running the CLI fails
     */
    @Test
    void installsAndChecksTheDocumentedLibraryWithoutNetworkOrHostSettings() throws Exception {
        Path project = directory.resolve("reverse app");
        Path example = EXAMPLES.resolve("reverse");
        for (String file : List.of("resources/reversals/reversal.jgl", "types/result.jgl")) {
            Files.createDirectories(project.resolve(file).getParent());
            Files.copy(example.resolve(file), project.resolve(file));
        }
        Files.writeString(project.resolve("jingle.toml"), "name = \"Text reverser\"\n");
        Path repo = Files.createDirectories(directory.resolve(".jingle/repository/org/apache/commons/commons-lang3/3.17.0"));
        Path jar = Path.of(org.apache.commons.lang3.StringUtils.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Files.copy(jar, repo.resolve("commons-lang3-3.17.0.jar"));
        Files.writeString(repo.resolve("commons-lang3-3.17.0.pom"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>org.apache.commons</groupId>
                <artifactId>commons-lang3</artifactId><version>3.17.0</version></project>
                """);
        assertTrue(invoke(0, libraryCommand(project, "install", "org.apache.commons:commons-lang3:3.17.0"))
                .contains("Installed 1 Java dependency"));
        for (String file : List.of("jingle.toml", "jingle.lock")) {
            assertEquals(Files.readString(example.resolve(file)), Files.readString(project.resolve(file)));
        }
        invoke(0, libraryCommand(project, "install"));
        assertEquals("OK .", invoke(0, libraryCommand(project, "check", ".")));
        assertEquals("adA", JSON.readTree(invoke(0, libraryCommand(project, "eval", ".", "/api/reversals/reverse/Ada")))
                .at("/body/value").asText());
        invoke(0, libraryCommand(project, "remove", "org.apache.commons:commons-lang3"));
        assertTrue(invoke(1, libraryCommand(project, "check", ".")).contains("JGL114"));
        invoke(2, libraryCommand(project, "install", "bad"));
    }

    /**
     * Builds a CLI command scoped to {@code project} with {@code user.home} redirected into {@link #directory}.
     *
     * @param project working directory for the project
     * @param args CLI arguments
     * @return configured {@link ProcessBuilder}
     */
    private ProcessBuilder libraryCommand(Path project, String... args) {
        var builder = command(args).directory(project.toFile());
        builder.command().add(1, "-Duser.home=" + directory);
        return builder;
    }

    /**
     * Verifies empty and populated typed array responses and rejection of mixed-type arrays with {@code JGL109}.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void evaluatesEmptyAndPopulatedArrays() throws Exception {
        String source = EXAMPLES.resolve("people").toString();
        assertEquals("{\"status\":200,\"body\":{\"items\":[]}}", invoke(0, "eval", source, "/api/people?empty=true"));
        var items = JSON.readTree(invoke(0, "eval", source, "/api/people?empty=false")).at("/body/items");
        assertEquals(2, items.size());
        assertEquals("Hello, Ada", items.at("/0/message").asText());
        assertEquals("Hello, Lin", items.at("/1/message").asText());
        assertTrue(invoke(1, "check", "../fixtures/invalid/mixed-array.jgl").contains("JGL109"));
    }

    /**
     * Verifies evaluation works with {@code --limit-modules=java.base} and empty {@code PATH} without leaving artifacts in the project directory.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void interpretsEditsWithOnlyJavaBaseAndLeavesTheSourceDirectoryUntouched() throws Exception {
        Path project = directory.resolve("small app");
        Path file = Files.createDirectories(project.resolve("resources/health")).resolve("health.jgl");
        String source = Files.readString(EXAMPLES.resolve("greeting/resources/health/health.jgl"));
        Files.writeString(file, source);
        var eval = command("eval", ".", "/api/health").directory(project.toFile());
        eval.command().add(1, "--limit-modules=java.base");
        eval.environment().put("PATH", "");
        assertEquals("{\"status\":200,\"body\":{\"ready\":true}}", invoke(0, eval));
        Files.writeString(file, source.replace("true", "false"));
        assertEquals("{\"status\":200,\"body\":{\"ready\":false}}", invoke(0, eval));
        try (var files = Files.walk(project)) {
            assertEquals(List.of(file), files.filter(Files::isRegularFile).toList());
        }
    }

    /**
     * Verifies {@code check} accepts single files while {@code run}, {@code eval}, {@code inspect}, and {@code analyze} require project directories.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void runsProjectsAndOnlyChecksSingleFiles() throws Exception {
        String project = EXAMPLES.resolve("greeting").toString();
        var result = JSON.readTree(invoke(0, "eval", project, "/api/greetings/Ada?visits=2"));
        assertEquals("{\"message\":\"Hello, Ada\",\"visits\":2}", result.path("body").toString());
        String file = EXAMPLES.resolve("greeting/resources/greetings/greeting.jgl").toString();
        assertEquals("OK " + file, invoke(0, "check", file));
        for (String[] args : List.of(new String[]{"run", file}, new String[]{"eval", file, "/api/greetings/Ada?visits=2"},
                new String[]{"inspect", file}, new String[]{"analyze", file})) {
            assertTrue(invoke(2, args).contains("Expected a project directory, not " + file), args[0]);
        }
    }

    /**
     * Verifies exit code {@code 1} is reserved for source errors while invalid paths, ports, log formats, and unknown commands exit {@code 2}.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void distinguishesSourceFailuresFromInvocationFailures() throws Exception {
        String bad = "../fixtures/invalid/unknown-name.jgl";
        var diagnostic = JSON.readTree(invoke(1, "check", "--json", bad)).path("error");
        assertEquals("JGL108", diagnostic.path("code").asText());
        assertEquals(4, diagnostic.path("line").asInt());
        assertEquals(22, diagnostic.path("column").asInt());
        assertTrue(invoke(1, "check", bad).contains(":4:22 [JGL108]"));
        assertTrue(invoke(2, "check", directory.resolve("absent.jgl").toString()).contains("absent.jgl"));
        assertTrue(invoke(2, "run", bad, "--port", "65536").contains("Port"));
        assertTrue(invoke(2, "run", bad, "--log-format", "xml").contains("text or json"));
        assertTrue(invoke(2, "compile", bad).contains("jingle run"));
        assertEquals("jingle 0.1.0", invoke(0, "--version"));
    }

    /**
     * Verifies response-field mismatch JSON reports primary and additional branch mismatches with declaration locations and reasons.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void reportsEveryMismatchInBothBranchesWithTypedSourceLinks() throws Exception {
        String project = "../fixtures/invalid/response-fields";
        var invalid = JSON.readTree(invoke(1, "check", "--json", project));
        var primary = invalid.path("error");
        assertEquals("JGL204", primary.path("code").asText());
        assertEquals("WRONG_TYPE", primary.at("/field/reason").asText());
        assertEquals("GET /reports", primary.at("/field/endpoint").asText());
        assertEquals(8, primary.path("line").asInt());
        assertEquals(30, primary.path("column").asInt());
        assertEquals("Number", primary.at("/field/actual").asText());
        assertEquals("Text", primary.at("/field/expected").asText());
        assertEquals("types/summary.jgl", primary.at("/field/declaration/file").asText());
        assertEquals(3, invalid.path("additional").size());
        var extra = invalid.at("/additional/0/error/field");
        assertEquals("UNEXPECTED", extra.path("reason").asText());
        assertTrue(extra.path("expected").isNull());
        assertEquals(1, extra.at("/declaration/line").asInt());
        for (int i = 1; i <= 2; i++) {
            var missing = invalid.at("/additional/" + i + "/error");
            assertEquals("MISSING", missing.at("/field/reason").asText());
            assertTrue(missing.at("/field/actual").isNull());
            assertEquals("active", missing.at("/field/name").asText());
            assertEquals(3, missing.at("/field/declaration/line").asInt());
            assertEquals(i == 1 ? 8 : 10, missing.path("line").asInt());
        }
        assertTrue(invoke(1, "check", project).contains("See types/summary.jgl:3:9."));
        assertTrue(invoke(1, "eval", project, "/api/reports?active=true").contains("JGL204"));
    }

    /**
     * Verifies {@code analyze} reports impact and call traces, and typo suggestions are emitted only for unambiguous visible names.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void analyzesImpactAndOnlySuggestsUnambiguousVisibleRepairs() throws Exception {
        String project = EXAMPLES.resolve("analysis").toString();
        String file = "resources/greetings/greeting.jgl";
        var inventory = JSON.readTree(invoke(0, "analyze", project));
        assertTrue(inventory.path("warnings").isEmpty());
        var detail = JSON.readTree(invoke(0, "analyze", project, "--at", file + ":15:32"));
        assertEquals("greet", detail.at("/symbol/definition/name").asText());
        assertEquals("REQUIRES_CONSTANTS", detail.at("/symbol/execution").asText());
        assertEquals("prefix", detail.at("/symbol/captures/0/name").asText());
        assertEquals("GET /greetings/{name}", detail.at("/affected/0/name").asText());
        assertEquals("CALL", detail.at("/references/0/relation").asText());
        assertEquals("Hello, Ada!", JSON.readTree(invoke(0, "eval", project, "/api/greetings/Ada")).at("/body/message").asText());
        assertTrue(invoke(2, "analyze", project, "--at", file + ":1:1").contains("No declaration"));
        assertTrue(invoke(2, "analyze", project, "--at", "invalid").contains("--at"));
        var impact = JSON.readTree(invoke(0, "analyze", EXAMPLES.resolve("catalog").toString(),
                "--at", "resources/reports/types/summary.jgl:2:9"));
        assertEquals("FIELD", impact.at("/references/0/relation").asText());
        assertEquals("FUNCTION", impact.at("/responses/0/calls/0/target/kind").asText());
        assertEquals(26, impact.at("/responses/0/expression/column").asInt());
        assertEquals("GET /reports/{name}", impact.at("/affected/0/name").asText());
        String typo = "../fixtures/invalid/unknown-name.jgl";
        assertEquals("name", JSON.readTree(invoke(1, "check", "--json", typo)).at("/error/suggestion").asText());
        assertTrue(invoke(1, "check", typo).contains("Did you mean 'name'?"));
        for (String fixture : List.of("ambiguous-name", "branch-name")) {
            var error = JSON.readTree(invoke(1, "check", "--json", "../fixtures/invalid/" + fixture + ".jgl"));
            assertEquals("JGL108", error.at("/error/code").asText());
            assertFalse(error.path("error").has("suggestion"));
        }
    }

    /**
     * Verifies {@code --help} matches default output, documents commands, and supports {@code --} for dash-prefixed paths.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void helpAndInputBindingFollowTheRegisteredCommands() throws Exception {
        String help = invoke(0, "--help");
        assertEquals("Jingle — Write less. Get some REST.", help.lines().findFirst().orElseThrow());
        assertEquals(help, invoke(0));
        assertTrue(help.contains("jingle run PROJECT [--port N] [--log-format FORMAT]"));
        assertTrue(help.contains("jingle check PATH [--json]"));
        assertTrue(help.contains("jingle lsp"));
        Path file = directory.resolve("--starter.jgl");
        Files.copy(EXAMPLES.resolve("greeting/resources/greetings/greeting.jgl"), file);
        var check = JSON.readTree(invoke(0, "check", file.toString(), "--json"));
        assertTrue(check.path("ok").asBoolean());
        assertEquals(file.toString(), check.path("file").asText());
        assertEquals("OK --starter.jgl", invoke(0, command("check", "--", "--starter.jgl")
                .directory(directory.toFile())));
        var reply = JSON.readTree(invoke(0, "eval", EXAMPLES.resolve("greeting").toString(), "/api/greetings/A--B?visits=2"));
        assertEquals("Hello, A--B", reply.path("body").path("message").asText());
    }

    /**
     * Verifies malformed or duplicate CLI arguments exit {@code 2} with no stdout output or filesystem side effects.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void invalidArgumentsHaveNoSideEffectsOrProtocolOutput() throws Exception {
        Path file = directory.resolve("must-not-exist.jgl");
        for (String[] args : List.of(new String[]{"new", file.toString()}, new String[]{"new", "missing", "extra"},
                new String[]{"check", "--json", "--json", "missing.jgl"},
                new String[]{"eval", "missing.jgl"},
                new String[]{"run", "missing.jgl", "--port"},
                new String[]{"run", "--port", "0", "missing.jgl", "--port", "0"},
                new String[]{"lsp", "--json"}, new String[]{"--version", "extra"})) {
            String message = invoke(2, args);
            assertTrue(message.contains("jingle --help"), message);
            assertEquals("", Files.readString(directory.resolve("out")));
        }
        assertFalse(Files.exists(file));
    }

    /**
     * Verifies {@code jingle new} matches the catalog example, supports {@code add resource}, and refuses to overwrite an existing directory.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void createsAnExtensibleResourceProjectAndNeverOverwritesAnExistingDirectory() throws Exception {
        Path project = directory.resolve("sample app");
        assertEquals("Created " + project, invoke(0, "new", project.toString()));
        assertEquals("OK .", invoke(0, command("check", ".").directory(project.toFile())));
        assertFalse(Files.exists(project.resolve("src")));
        Path catalog = EXAMPLES.resolve("catalog");
        try (var files = Files.walk(catalog)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".jgl")).toList()) {
                assertEquals(-1L, Files.mismatch(file, project.resolve(catalog.relativize(file))), file.toString());
            }
        }
        invoke(0, command("add", "resource", "Customer").directory(project.toFile()));
        assertEquals("OK .", invoke(0, command("check", ".").directory(project.toFile())));
        assertTrue(Files.exists(project.resolve("resources/customers/customer.jgl")));
        assertEquals(200, JSON.readTree(invoke(0, "eval", project.toString(), "/api/customers")).path("status").asInt());
        var helper = project.resolve("resources/reports/lib/labels.jgl");
        Files.writeString(helper, Files.readString(helper).replace("Report for", "Summary for"));
        assertTrue(invoke(2, "new", project.toString()).contains("already exists"));
        String reply = invoke(0, command("eval", ".", "/api/reports/Ada").directory(project.toFile()));
        assertEquals("Summary for Ada", JSON.readTree(reply).path("body").path("label").asText());
    }

    /**
     * Verifies project directories without {@code resources/} fail with {@code JGL202} while loose files check standalone.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void requiresResourcesForDirectoriesAndChecksLooseFilesAlone() throws Exception {
        Path legacy = Path.of("../fixtures/invalid/legacy-project");
        for (Path root : List.of(directory, legacy, legacy.resolve("src"))) {
            var error = JSON.readTree(invoke(1, "check", "--json", root.toString()));
            assertEquals("resources", error.path("file").asText());
            assertEquals("JGL202", error.at("/error/code").asText());
        }
        assertTrue(invoke(1, "inspect", legacy.toString()).contains("JGL202"));
        assertTrue(invoke(1, "eval", legacy.toString(), "/api/health").contains("JGL202"));
        assertTrue(invoke(1, "run", legacy.toString()).contains("JGL202"));
        String route = legacy.resolve("src/routes/greeting.jgl").toString();
        assertTrue(invoke(1, "check", route).contains("JGL108"));
    }

    /**
     * Verifies syntax and UTF-8 diagnostics pinpoint the actual offending file instead of concatenating sibling helpers.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void reportsTheActualSourceAndNeverCombinesUnfinishedFiles() throws Exception {
        Path project = directory.resolve("my service");
        invoke(0, "new", project.toString());
        String path = "resources/reports/lib/labels.jgl";
        Path first = project.resolve(path);
        Path second = first.resolveSibling("more.jgl");
        String original = Files.readString(first);
        Files.writeString(first, "# Label one report.\n\nfunction label returns Text");
        Files.writeString(second, "    accepts name as Text\n    return name");
        var result = JSON.readTree(invoke(1, "check", "--json", project.toString()));
        assertEquals(path, result.path("file").asText());
        assertEquals(3, result.path("error").path("line").asInt());
        assertTrue(invoke(1, "run", project.toString()).contains("labels.jgl:3:"));
        Files.writeString(first, original);
        Files.write(second, new byte[]{(byte) 0xff});
        assertTrue(invoke(2, "check", project.toString()).contains("more.jgl must be UTF-8"));
        Files.writeString(second, "# nothing yet");
        assertEquals("OK " + project, invoke(0, "check", project.toString()));
    }

    /**
     * Verifies invalid UTF-8 input fails with exit code {@code 2} and names the offending file path.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void reportsInvalidUtf8WithTheSourcePath() throws Exception {
        Path file = directory.resolve("invalid encoding.jgl");
        Files.write(file, new byte[]{(byte) 0xc3, 0x28});
        assertEquals("jingle: " + file + " must be UTF-8.", invoke(2, "check", file.toString()));
    }

    /**
     * Verifies attempting to bind an already-occupied port exits {@code 2} with a clear bind failure message.
     *
     * @throws Exception if binding the test socket or running the CLI fails
     */
    @Test
    void reportsAnOccupiedPortWithoutAnnouncingReadiness() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            String port = Integer.toString(listener.getLocalPort());
            String message = invoke(2, "run", EXAMPLES.resolve("greeting").toString(), "--port", port);
            assertEquals("jingle: Cannot bind 127.0.0.1:" + port + ". Try --port 0.", message);
        }
    }

    /**
     * Verifies missing helper and type imports emit exact {@code import} fix lines while absent names and unused imports omit the field.
     *
     * @throws Exception if running the CLI fails
     */
    @Test
    void reportsTheLineThatAddsAMissingImport() throws Exception {
        Path project = directory.resolve("imports");
        invoke(0, "new", project.toString());
        Path report = project.resolve("resources/reports/report.jgl");
        String source = Files.readString(report);
        String helper = "import label from \"./lib/labels\"";
        Files.writeString(report, source.replace(helper + "\n", ""));
        var error = JSON.readTree(invoke(1, "check", "--json", project.toString())).path("error");
        assertEquals("JGL108", error.path("code").asText());
        assertEquals(helper, error.path("import").asText());
        assertTrue(invoke(1, "check", project.toString()).contains("Add '" + helper + "'."));
        String type = "import Summary from \"./types/summary\"";
        Files.writeString(report, source.replace(type + "\n", ""));
        error = JSON.readTree(invoke(1, "check", "--json", project.toString())).path("error");
        assertEquals("JGL203", error.path("code").asText());
        assertEquals(type, error.path("import").asText());
        // Nothing can be imported for a name that doesn't exist, or to repair an unused import.
        Files.writeString(report, source.replace("label(name)", "absent"));
        assertFalse(JSON.readTree(invoke(1, "check", "--json", project.toString())).path("error").has("import"));
        Files.writeString(report, source.replace("label(name)", "name"));
        error = JSON.readTree(invoke(1, "check", "--json", project.toString())).path("error");
        assertEquals("JGL206", error.path("code").asText());
        assertFalse(error.has("import"));
    }
}
