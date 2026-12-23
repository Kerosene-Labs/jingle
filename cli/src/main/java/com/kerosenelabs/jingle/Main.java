package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.analysis.AnalysisReport;
import com.kerosenelabs.jingle.analysis.StaticAnalysis;
import com.kerosenelabs.jingle.dependencies.Dependencies;
import com.kerosenelabs.jingle.formatter.Formatter;
import com.kerosenelabs.jingle.lsp.LanguageServer;
import com.kerosenelabs.jingle.mcp.McpServer;
import com.kerosenelabs.jingle.orm.JdbcStorage;
import com.kerosenelabs.jingle.project.ProjectConfig;
import com.kerosenelabs.jingle.project.Sources;
import com.kerosenelabs.jingle.ui.WebUi;
import io.kerosenelabs.arg.ArgumentParser;
import io.kerosenelabs.arg.Arguments;
import io.kerosenelabs.arg.Command;
import io.kerosenelabs.arg.exception.DuplicateCommandException;
import io.kerosenelabs.arg.exception.UsageException;

import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Command-line entry point for the {@code jingle} tool, registering project, formatting, analysis,
 * database lifecycle, audit, user management, evaluation, LSP, MCP, and HTTPS server commands.
 */
public final class Main {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String VERSION = Objects.toString(
            Main.class.getPackage().getImplementationVersion(), "dev");
    private final ArgumentParser parser = new ArgumentParser("jingle", "Write less. Get some REST.");
    private final Console console = Console.detect();
    private int exitCode;

    /** Checked command action executed by {@link #invoke(Action, Arguments)}. */
    @FunctionalInterface
    private interface Action {
        /**
         * Executes a CLI command using its parsed arguments.
         *
         * @param input parsed command arguments
         * @throws IOException              on filesystem, database, or stream I/O failure
         * @throws GeneralSecurityException on TLS or keystore configuration failure
         * @throws InterruptedException     if a blocking command such as {@code run} is interrupted
         */
        void run(Arguments input) throws IOException, GeneralSecurityException, InterruptedException;
    }

    /**
     * Builds the CLI parser and registers all supported {@code jingle} subcommands.
     *
     * @param restore {@code true} to register bare {@code jingle install} without a coordinate argument
     * @throws DuplicateCommandException if two commands share the same name
     */
    private Main(boolean restore) throws DuplicateCommandException {
        // Arg has required positionals. Register the zero-argument form only for a bare install.
        var install = register("install", "Restore Java dependencies or install group:artifact:version", input -> {
            var dependencies = new Dependencies(Path.of(""));
            installed(restore ? dependencies.install() : dependencies.install(input.argument("[COORDINATE]")));
        });
        if (!restore) install.argument("[COORDINATE]");
        register("remove", "Remove a direct Java dependency", input ->
                installed(new Dependencies(Path.of("")).remove(input.argument("GROUP:ARTIFACT"))))
                .argument("GROUP:ARTIFACT");
        register("new", "Create a project directory", this::create).argument("PROJECT");
        register("add", "Create a resource in this directory", this::add)
                .argument("KIND").argument("NAME");
        register("inspect", "Print checked resources, types and routes as JSON",
                input -> System.out.println(JSON.writeValueAsString(Sources.inspect(Path.of(input.argument("PROJECT")))))).argument("PROJECT");
        register("mcp", "Serve read-only project tools over stdio",
                input -> new McpServer(JSON, input.value("project").map(Path::of).orElse(null), VERSION).listen(System.in, System.out))
                .option("project", "DIR", "Restrict to one project (default per-call project argument)");
        register("check", "Validate a project or one .jgl file", this::check)
                .argument("PATH").flag("json", "Write structured diagnostics");
        register("fmt", "Format .jgl files canonically", this::format)
                .argument("PATH").flag("check", "Fail if any file needs formatting without rewriting");
        register("analyze", "List symbols, references and effects, or trace a change", this::analyze)
                .argument("PROJECT").option("at", "FILE:LINE:COLUMN", "Show references and affected declarations");
        register("db", "Manage database schema and backups (init, status, sync, backup, backups, restore)", this::manageDatabase)
                .argument("ACTION").argument("PROJECT")
                .flag("plan", "Preview schema sync changes without modifying the database")
                .flag("json", "Write structured JSON output")
                .option("out", "FILE", "Destination file path for db backup")
                .option("file", "BACKUP", "Backup file path to restore for db restore")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)");
        register("db-init", "Create the initial database schema", this::initializeDatabase)
                .argument("PROJECT").option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)");
        register("audit", "Inspect transactional audit log entries", this::audit)
                .argument("PROJECT")
                .option("resource", "NAME", "Filter by resource name (for example, Deal)")
                .option("record", "ID", "Filter by record ID")
                .option("limit", "N", "Maximum entries to return (1..200, default 50)")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)")
                .flag("json", "Write audit entries as JSON");
        register("user-add", "Add a user account to the project database", this::addUser)
                .argument("PROJECT").argument("EMAIL")
                .option("password", "PASSWORD", "User password (or set JINGLE_USER_PASSWORD)")
                .option("role", "ROLE", "Role name (default user)")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)");
        register("user-list", "List user accounts in the project database", this::listUsers)
                .argument("PROJECT")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)");
        register("user-remove", "Remove a user account from the project database", this::removeUser)
                .argument("PROJECT").argument("EMAIL")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)");
        register("eval", "Evaluate one request (default GET)", this::evaluate)
                .argument("PROJECT").argument("TARGET")
                .option("method", "METHOD", "GET, POST, PUT, PATCH or DELETE")
                .option("body", "JSON", "JSON request object")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)");
        register("run", "Serve HTTPS (8443 by default, 0 for any free port)", this::serve)
                .argument("PROJECT").option("port", "N", "HTTPS port")
                .option("log-format", "FORMAT", "Request log on stderr: text (default) or json")
                .option("database", "TARGET", "SQLite file or JDBC URL (default [database] in jingle.toml or PROJECT/jingle.sqlite)")
                .option("host", "ADDRESS", "Bind address (default 127.0.0.1)")
                .option("tls-keystore", "FILE", "PKCS#12 TLS identity using JINGLE_TLS_PASSWORD")
                .flag("watch", "Reload .jgl files automatically when saved");
        register("lsp", "Serve diagnostics and semantic tools over stdio",
                input -> exitCode = new LanguageServer(JSON).listen(System.in, System.out));
        register("--version", "Print the installed version",
                input -> System.out.println(console.isColor()
                        ? console.bold(console.gold("jingle")) + " " + console.purple(VERSION)
                        : "jingle " + VERSION));
        register("--help", "Show this help", input -> help(System.out));
    }

    /**
     * Creates a CLI instance configured for in-process test execution.
     *
     * @return configured {@link Main} instance
     * @throws DuplicateCommandException if command registration encounters a duplicate command
     */
    static Main createForTesting() throws DuplicateCommandException {
        return new Main(false);
    }

    /**
     * Parses and executes CLI arguments and returns the resulting exit status code.
     *
     * @param args command-line arguments
     * @return exit status ({@code 0} on success, non-zero on validation, source, or usage errors)
     */
    int runArgs(String... args) {
        this.exitCode = 0;
        try {
            parser.parseOrThrow(args.length == 0 ? new String[]{"--help"} : args);
        } catch (UsageException e) {
            System.err.println(console.bold(console.red("jingle:")) + " " + e.getMessage());
            help(System.err);
            exitCode = 2;
        }
        return exitCode;
    }

    /**
     * Application entry point for the {@code jingle} CLI.
     *
     * @param args command-line arguments
     * @throws DuplicateCommandException if command registration fails
     */
    public static void main(String[] args) throws DuplicateCommandException {
        var cli = new Main(args.length == 1 && args[0].equals("install"));
        System.exit(cli.runArgs(args));
    }

    /**
     * Registers a named subcommand wrapped in {@link #invoke(Action, Arguments)} error handling.
     *
     * @param name        command name or flag (e.g., {@code "check"}, {@code "--help"})
     * @param description short one-line help text
     * @param action      command implementation
     * @return registered Arg {@link Command} for chaining positionals, options, and flags
     * @throws DuplicateCommandException if {@code name} is already registered
     */
    private Command register(String name, String description, Action action) throws DuplicateCommandException {
        var command = Command.of(name, description, input -> invoke(action, input));
        parser.addCommand(command);
        return command;
    }

    /**
     * Writes the CLI banner (when color is enabled) and summary of all registered commands to {@code out}.
     *
     * @param out destination print stream ({@code System.out} for {@code --help}, {@code System.err} on usage errors)
     */
    private void help(PrintStream out) {
        if (console.isColor()) {
            console.printBanner(out, VERSION, parser.getApplicationDescription());
            out.println(console.dim("PROJECT is a directory containing ") + console.cyan("resources/")
                    + console.dim(". ") + console.gold("check") + console.dim(" also accepts one file."));
            out.println();
            out.println(console.bold(console.purple("Commands:")));
            for (Command command : parser.getCommands()) {
                String usage = String.format("%-25s", command.getUsage());
                out.println("  " + console.dim("jingle ") + console.gold(usage) + " " + command.getHelpText());
            }
        } else {
            out.println("Jingle — " + parser.getApplicationDescription());
            out.println();
            out.println("PROJECT is a directory containing resources/. check also accepts one file.");
            out.println();
            for (Command command : parser.getCommands()) {
                out.printf("  jingle %-25s %s%n", command.getUsage(), command.getHelpText());
            }
        }
    }

    /**
     * Runs a command action and translates failures into CLI exit codes.
     *
     * <p>Exit codes: {@code 0} on success, {@code 1} on {@link SourceError}, {@code 2} on
     * {@link FileAlreadyExistsException}, {@link IOException}, {@link GeneralSecurityException},
     * or {@link IllegalArgumentException}, and {@code 130} on {@link InterruptedException}.
     * {@link UsageException} is rethrown for {@link #runArgs(String...)} to print help and exit {@code 2}.
     *
     * @param action command action to execute
     * @param input  parsed command arguments
     */
    private void invoke(Action action, Arguments input) {
        try {
            action.run(input);
        } catch (FileAlreadyExistsException e) {
            System.err.println(console.red("File already exists: ") + console.cyan(String.valueOf(e.getFile())));
            exitCode = 2;
        } catch (SourceError e) {
            if (input.has("json")) {
                System.out.println(JSON.valueToTree(AnalysisReport.failure(e)).toString());
            } else {
                for (var failure : e.failures()) {
                    printDiagnostic(failure);
                }
            }
            exitCode = 1;
        } catch (UsageException e) {
            throw e;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            System.err.println(console.bold(console.red("jingle:")) + " " + e.getMessage());
            exitCode = 2;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exitCode = 130;
        }
    }

    private final DatabaseCommands dbCommands = new DatabaseCommands(console, JSON, in -> storage(in, load(in)));
    private final UserCommands userCommands = new UserCommands(console, in -> storage(in, load(in)));

    /**
     * Prints a formatted {@link SourceError} diagnostic to {@code stderr} using {@link DiagnosticFormatter}.
     *
     * @param failure source error to print
     */
    private void printDiagnostic(SourceError failure) {
        DiagnosticFormatter.print(failure, console);
    }

    /**
     * Sanitizes untrusted text for terminal output by replacing control characters.
     *
     * @param raw possibly untrusted text
     * @return sanitized string safe for terminal output
     */
    static String sanitizeTerminalText(String raw) {
        return DiagnosticFormatter.sanitize(raw);
    }

    /**
     * Formats a single {@link SourceError} diagnostic with optional source line context.
     *
     * @param failure    diagnostic error to render
     * @param sourceLine offending line text, or {@code null}
     * @param console    terminal styling helper
     * @return formatted diagnostic text
     */
    static String formatDiagnostic(SourceError failure, String sourceLine, Console console) {
        return DiagnosticFormatter.format(failure, sourceLine, console);
    }

    /**
     * Prints the count of installed or updated Java dependencies.
     *
     * @param count number of resolved dependencies
     */
    private void installed(int count) {
        String noun = count == 1 ? "dependency" : "dependencies";
        System.out.println(console.green("Installed") + " " + console.bold(String.valueOf(count))
                + " Java " + noun + ".");
    }

    /**
     * Implements {@code jingle add resource NAME} to scaffold a new resource in the current directory.
     *
     * @param input parsed CLI arguments containing {@code KIND} and {@code NAME}
     * @throws IOException    if creating the resource file fails
     * @throws UsageException if {@code KIND} is not {@code "resource"}
     */
    private void add(Arguments input) throws IOException {
        if (!"resource".equals(input.argument("KIND"))) throw new UsageException("Expected add resource NAME.");
        Path file = Sources.addResource(Path.of(""), input.argument("NAME"));
        System.out.println(console.green("Created") + " " + console.cyan(file.toString()));
    }

    /**
     * Implements {@code jingle new PROJECT} by creating the project directory and copying starter
     * Jingle files and agent documentation from classpath resources.
     *
     * @param input parsed CLI arguments containing the target {@code PROJECT} directory path
     * @throws IOException    if creating directories or copying starter files fails
     * @throws UsageException if {@code PROJECT} ends with {@code .jgl}
     */
    private void create(Arguments input) throws IOException {
        Path target = Path.of(input.argument("PROJECT"));
        if (target.toString().endsWith(".jgl")) throw new UsageException("Name a project directory, not a .jgl file.");
        Files.createDirectory(target);
        for (String path : new String[]{
                "types/status.jgl",
                "resources/health/health.jgl",
                "resources/reports/report.jgl",
                "resources/reports/types/summary.jgl",
                "resources/reports/lib/labels.jgl"}) {
            Path file = target.resolve(path);
            Files.createDirectories(file.getParent());
            copyExample("/catalog/" + path, file);
        }
        copyExample("/scaffold/AGENTS.md", target.resolve("AGENTS.md"));
        copyExample("/scaffold/CLAUDE.md", target.resolve("CLAUDE.md"));
        Path skill = target.resolve(".agents/skills/jingle/SKILL.md");
        Files.createDirectories(skill.getParent());
        copyExample("/scaffold/SKILL.md", skill);
        System.out.println(console.green("Created") + " " + console.cyan(target.toString()));
    }

    /**
     * Copies a bundled classpath starter resource to {@code file}.
     *
     * @param resource classpath resource path
     * @param file     destination file path
     * @throws IOException if the resource is missing or copying fails
     */
    private void copyExample(String resource, Path file) throws IOException {
        try (var starter = Main.class.getResourceAsStream(resource)) {
            if (starter == null) {
                throw new IOException("Missing bundled starter");
            }
            Files.copy(starter, file);
        }
    }

    /**
     * Loads and type-checks the Jingle program identified by the {@code PROJECT} positional argument.
     *
     * @param input parsed CLI arguments
     * @return checked {@link Program}
     * @throws IOException if source files cannot be read
     */
    private Program load(Arguments input) throws IOException {
        return Sources.load(Path.of(input.argument("PROJECT")));
    }

    /**
     * Implements {@code jingle check PATH [--json]}, printing warnings and status or JSON output.
     *
     * @param input parsed CLI arguments
     * @throws IOException if source files cannot be read
     */
    private void check(Arguments input) throws IOException {
        String file = input.argument("PATH");
        var analysis = StaticAnalysis.check(Path.of(file));
        if (input.has("json")) {
            var result = JSON.createObjectNode().put("file", file).put("ok", true);
            if (!analysis.warnings().isEmpty()) result.set("warnings", JSON.valueToTree(new AnalysisReport(analysis).warnings()));
            System.out.println(JSON.writeValueAsString(result));
        } else {
            for (var warning : analysis.warnings()) {
                var span = warning.at();
                String location = "%s:%d:%d".formatted(span.file(), span.start().line() + 1,
                        span.start().character() + 1);
                String code = "[" + warning.code() + "]";
                System.out.println(console.cyan(location) + " " + console.bold(console.yellow(code))
                        + " " + warning.message());
            }
            System.out.println(console.bold(console.green("OK")) + " " + console.cyan(file));
        }
    }

    /**
     * Implements {@code jingle fmt PATH [--check]} to canonically format {@code .jgl} files.
     * Sets exit code {@code 1} when {@code --check} detects at least one unformatted file.
     *
     * @param input parsed CLI arguments
     * @throws IOException if source files cannot be read or written
     */
    private void format(Arguments input) throws IOException {
        Path target = Path.of(input.argument("PATH"));
        boolean checkOnly = input.has("check");
        var files = LiveProgram.sourceFiles(target);
        int changed = 0;
        for (Path file : files) {
            String original = Files.readString(file);
            String formatted = Formatter.format(original);
            if (!original.equals(formatted)) {
                changed++;
                if (checkOnly) {
                    System.err.println(console.yellow("Would format ") + console.cyan(file.toString()));
                } else {
                    Files.writeString(file, formatted);
                    System.out.println(console.green("Formatted ") + console.cyan(file.toString()));
                }
            }
        }
        if (checkOnly && changed > 0) {
            exitCode = 1;
            return;
        }
        if (changed == 0) {
            System.out.println(console.green("OK") + " " + files.size()
                    + " " + (files.size() == 1 ? "file" : "files") + " formatted.");
        }
    }

    /**
     * Implements {@code jingle analyze PROJECT [--at FILE:LINE:COLUMN]}, emitting either the full
     * project inventory or the impact report for the declaration/reference at {@code --at} as JSON.
     *
     * @param input parsed CLI arguments
     * @throws IOException    if source files cannot be read
     * @throws UsageException if {@code --at} is malformed or points to no symbol
     */
    private void analyze(Arguments input) throws IOException {
        var analysis = new StaticAnalysis(load(input));
        var report = new AnalysisReport(analysis);
        var at = input.value("at");
        if (at.isEmpty()) {
            System.out.println(JSON.writeValueAsString(report.inventory()));
            return;
        }
        String location = at.get();
        int column = location.lastIndexOf(':');
        int line = location.lastIndexOf(':', column - 1);
        if (line <= 0) throw new UsageException("Use --at FILE:LINE:COLUMN with a source path from analyze.");
        String file = location.substring(0, line);
        var point = new SemanticModel.Position(coordinate(location.substring(line + 1, column)),
                coordinate(location.substring(column + 1)));
        var impact = report.impactAt(file, point).orElseThrow(() ->
                new UsageException("No declaration or reference at " + location + "."));
        System.out.println(JSON.writeValueAsString(impact));
    }

    /**
     * Parses a one-based line or column string into a zero-based index.
     *
     * @param value positive integer coordinate string
     * @return zero-based coordinate
     * @throws UsageException if {@code value} is non-numeric or less than 1
     */
    private static int coordinate(String value) {
        try {
            int number = Integer.parseInt(value);
            if (number > 0) return number - 1;
        } catch (NumberFormatException ignored) {
            // Use the same diagnostic for non-numeric and out-of-range positions.
        }
        throw new UsageException("Use positive line and column numbers.");
    }

    /**
     * Opens {@link JdbcStorage} for the project and optional {@code --database} override.
     *
     * @param input   parsed CLI arguments
     * @param program checked program providing persistent model metadata
     * @return open {@link JdbcStorage} handle
     * @throws IOException if opening the database fails
     */
    private JdbcStorage storage(Arguments input, Program program) throws IOException {
        return JdbcStorage.open(Path.of(input.argument("PROJECT")), input.value("database"), program.models());
    }

    /**
     * Delegates {@code jingle db-init} to {@link DatabaseCommands#init(Arguments)}.
     *
     * @param input parsed CLI arguments
     * @throws IOException if initializing the database fails
     */
    private void initializeDatabase(Arguments input) throws IOException {
        dbCommands.init(input);
    }

    /**
     * Delegates {@code jingle db ACTION} to {@link DatabaseCommands#manage(Arguments)}.
     *
     * @param input parsed CLI arguments
     * @throws IOException if the database command fails
     */
    private void manageDatabase(Arguments input) throws IOException {
        dbCommands.manage(input);
    }

    /**
     * Delegates {@code jingle audit} to {@link DatabaseCommands#audit(Arguments)}.
     *
     * @param input parsed CLI arguments
     * @throws IOException if querying the audit log fails
     */
    private void audit(Arguments input) throws IOException {
        dbCommands.audit(input);
    }

    /**
     * Delegates {@code jingle user-add} to {@link UserCommands#add(Arguments)}.
     *
     * @param input parsed CLI arguments
     * @throws IOException if adding the user fails
     */
    private void addUser(Arguments input) throws IOException {
        userCommands.add(input);
    }

    /**
     * Delegates {@code jingle user-list} to {@link UserCommands#list(Arguments)}.
     *
     * @param input parsed CLI arguments
     * @throws IOException if listing users fails
     */
    private void listUsers(Arguments input) throws IOException {
        userCommands.list(input);
    }

    /**
     * Delegates {@code jingle user-remove} to {@link UserCommands#remove(Arguments)}.
     *
     * @param input parsed CLI arguments
     * @throws IOException if removing the user fails
     */
    private void removeUser(Arguments input) throws IOException {
        userCommands.remove(input);
    }

    /**
     * Pairs a checked {@link Program} with its optional open {@link JdbcStorage} handle.
     *
     * @param program checked program (with storage attached when persistent models exist)
     * @param storage open database handle, or {@code null} when no database is needed
     */
    private record Loaded(Program program, JdbcStorage storage) implements AutoCloseable {
        /** Closes the attached {@link JdbcStorage} if present. */
        @Override public void close() {
            if (storage != null) storage.close();
        }
    }

    /**
     * Loads a program and attaches validated database storage when persistent models exist, or
     * when serving protected routes with a configured or existing database.
     *
     * @param input     parsed CLI arguments
     * @param forServer {@code true} when loading for {@code jingle run}
     * @return loaded program and optional storage handle
     * @throws IOException if loading sources, opening storage, or validating the schema fails
     */
    private Loaded loadForExecution(Arguments input, boolean forServer) throws IOException {
        var program = load(input);
        if (program.models().isEmpty()) {
            if (forServer && hasProtectedRoutes(program) && hasConfiguredOrExistingDatabase(input)) {
                var authDb = storage(input, program);
                return new Loaded(program, authDb);
            }
            return new Loaded(program, null);
        }
        var db = storage(input, program);
        try {
            db.validateSchema();
            return new Loaded(program.withStorage(db), db);
        } catch (IOException | RuntimeException failure) {
            db.close();
            throw failure;
        }
    }

    /**
     * Returns whether any inspected route in {@code program} requires non-public access.
     *
     * @param program checked program to inspect
     * @return {@code true} if at least one route is not {@code "public"}
     */
    private static boolean hasProtectedRoutes(Program program) {
        return Inspection.of(program).routes().stream().anyMatch(r -> !"public".equals(r.access()));
    }

    /**
     * Checks whether a database target is explicitly configured via {@code --database},
     * {@code JINGLE_DATABASE_URL}, {@code jingle.toml}, or an existing {@code jingle.sqlite} file.
     *
     * @param input parsed CLI arguments
     * @return {@code true} if a database target is configured or already exists on disk
     * @throws IOException if reading {@code jingle.toml} fails
     */
    private static boolean hasConfiguredOrExistingDatabase(Arguments input) throws IOException {
        if (input.value("database").isPresent()) return true;
        String envUrl = System.getenv("JINGLE_DATABASE_URL");
        if (envUrl != null && !envUrl.isBlank()) return true;
        Path project = Path.of(input.argument("PROJECT"));
        if (Files.isDirectory(project, LinkOption.NOFOLLOW_LINKS)) {
            if (ProjectConfig.load(project).database().isPresent()) return true;
            return Files.isRegularFile(project.resolve("jingle.sqlite"), LinkOption.NOFOLLOW_LINKS);
        }
        return false;
    }

    /**
     * Implements {@code jingle eval PROJECT TARGET} by evaluating one request in-process and
     * printing the JSON response.
     *
     * @param input parsed CLI arguments with optional {@code --method} and {@code --body}
     * @throws IOException    if loading the program or database fails
     * @throws UsageException if {@code --method} is not a supported HTTP method
     */
    private void evaluate(Arguments input) throws IOException {
        Program.Method method;
        try {
            method = Program.Method.valueOf(input.value("method").orElse("GET"));
        } catch (IllegalArgumentException e) {
            throw new UsageException("Expected GET, POST, PUT, PATCH or DELETE.");
        }
        var request = new Program.Input(method, input.argument("TARGET"), input.value("body").orElse(null), "application/json");
        try (var loaded = loadForExecution(input, false)) {
            var response = loaded.program().evaluate(request).response();
            System.out.println(JSON.writeValueAsString(response));
        }
    }

    /**
     * Creates a {@link WebUi.AuditReader} backed by the storage instance returned by {@code storageSupplier}.
     * Returns an empty list if storage is unavailable or querying fails.
     *
     * @param storageSupplier supplier returning the currently active {@link JdbcStorage}, or {@code null}
     * @return audit log reader callback
     */
    private static WebUi.AuditReader auditReaderFor(Supplier<JdbcStorage> storageSupplier) {
        return (resource, recordId, limit) -> {
            JdbcStorage current = storageSupplier.get();
            if (current == null) return List.of();
            try {
                return current.auditLog(resource, recordId, limit);
            } catch (IOException ignored) {
                return List.of();
            }
        };
    }

    /**
     * Builds the {@link WebUi} instance for {@code program}, attaching an audit reader when
     * persistent models are present.
     *
     * @param program         active checked program
     * @param name            application display name
     * @param storageSupplier supplier returning the active {@link JdbcStorage}
     * @return configured {@link WebUi}
     */
    private static WebUi buildWebUi(Program program, String name, Supplier<JdbcStorage> storageSupplier) {
        var ui = new WebUi(program, name);
        if (!program.models().isEmpty()) {
            ui.withAuditReader(auditReaderFor(storageSupplier));
        }
        return ui;
    }

    /**
     * Implements {@code jingle run PROJECT} to serve HTTPS traffic (with optional {@code --watch}
     * hot reload, custom TLS keystore, shared password gate on non-loopback hosts, and cron scheduler).
     *
     * @param input parsed CLI arguments
     * @throws IOException              if loading sources, TLS keystore, or binding the socket fails
     * @throws GeneralSecurityException if TLS context initialization fails
     * @throws InterruptedException     if server execution is interrupted
     * @throws UsageException           if {@code --port} or {@code --log-format} is invalid
     */
    private void serve(Arguments input) throws IOException, GeneralSecurityException, InterruptedException {
        String port = input.value("port").orElse("8443");
        if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) > 65535) {
            throw new UsageException("Port must be an integer from 0 to 65535.");
        }
        var format = switch (input.value("log-format").orElse("text")) {
            case "text" -> ServerLog.Format.TEXT;
            case "json" -> ServerLog.Format.JSON;
            default -> throw new UsageException("Log format must be text or json.");
        };
        String host = input.value("host").orElse("127.0.0.1");
        if (!host.matches("[A-Za-z0-9.:_%\\[\\]-]{1,255}")) {
            throw new IOException("Use an IP address or hostname for --host.");
        }
        InetAddress address;
        try {
            address = InetAddress.getByName(host);
        } catch (java.net.UnknownHostException invalid) {
            throw new IOException("Cannot resolve --host.", invalid);
        }
        var keystore = input.value("tls-keystore");
        String sharedPassword = System.getenv("JINGLE_SHARED_PASSWORD");
        if (!address.isLoopbackAddress() && (keystore.isEmpty() || sharedPassword == null)) {
            throw new IOException("A non-loopback host requires --tls-keystore and JINGLE_SHARED_PASSWORD.");
        }
        var access = sharedPassword == null ? null : new SharedAccess(sharedPassword);
        LocalTls tls = null;
        if (keystore.isPresent()) {
            String tlsPassword = System.getenv("JINGLE_TLS_PASSWORD");
            if (tlsPassword == null || tlsPassword.isBlank()) {
                throw new IOException("Set JINGLE_TLS_PASSWORD when using --tls-keystore.");
            }
            tls = LocalTls.fromPkcs12(Path.of(keystore.get()), tlsPassword);
        }
        try (var initial = loadForExecution(input, true)) {
            var program = initial.program();
            Path project = Path.of(input.argument("PROJECT"));
            // Without a name in jingle.toml, use the directory name, also when the argument is a dot.
            String name = ProjectConfig.load(project).name()
                    .orElseGet(() -> WebUi.nameOf(project.toAbsolutePath().normalize()));
            var log = new ServerLog(System.err, format, JSON, console);
            if (input.has("watch")) {
                var activeStorage = new java.util.concurrent.atomic.AtomicReference<>(initial.storage());
                var activeScheduler = new java.util.concurrent.atomic.AtomicReference<JobScheduler>();
                var initialUi = buildWebUi(program, name, activeStorage::get);
                try (var live = new LiveProgram(project, program, initialUi, () -> {
                    var next = loadForExecution(input, true);
                    var previous = activeStorage.getAndSet(next.storage());
                    if (previous != null) previous.close();
                    return next.program();
                }, p -> {
                    var nextScheduler = new JobScheduler(p.jobs(), () -> p, System.err);
                    nextScheduler.start();
                    var prevScheduler = activeScheduler.getAndSet(nextScheduler);
                    if (prevScheduler != null) prevScheduler.close();
                    return buildWebUi(p, name, activeStorage::get);
                }, log)) {
                    var initialScheduler = new JobScheduler(program.jobs(), live::program, System.err);
                    initialScheduler.start();
                    activeScheduler.set(initialScheduler);
                    live.start(300);
                    System.err.println(console.purple("Watching ") + console.cyan(project.toString())
                            + console.dim(" for .jgl changes..."));
                    var server = new LocalServer(live::evaluate, console, live::webUi,
                            () -> OpenApi.spec(live.program(), name), JSON, log, access,
                            () -> {
                                var s = activeStorage.get();
                                return s == null ? null : s.auth();
                            }, live::program);
                    server.withAuditReader(auditReaderFor(activeStorage::get));
                    server.serve(address, Integer.parseInt(port), tls == null ? LocalTls.create(address) : tls, System.out, VERSION);
                } finally {
                    var s = activeScheduler.getAndSet(null);
                    if (s != null) s.close();
                    var current = activeStorage.getAndSet(null);
                    if (current != null) current.close();
                }
            } else {
                var webUi = buildWebUi(program, name, initial::storage);
                try (var scheduler = new JobScheduler(program.jobs(), () -> program, System.err)) {
                    scheduler.start();
                    var server = new LocalServer(program::evaluate, console, () -> webUi,
                            () -> OpenApi.spec(program, name), JSON, log, access,
                            () -> initial.storage() == null ? null : initial.storage().auth(), () -> program);
                    if (!program.models().isEmpty() && initial.storage() != null) {
                        server.withAuditReader(auditReaderFor(initial::storage));
                    }
                    server.serve(address, Integer.parseInt(port), tls == null ? LocalTls.create(address) : tls, System.out, VERSION);
                }
            }
        }
    }
}
