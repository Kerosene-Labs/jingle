package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.analysis.AnalysisReport;
import com.kerosenelabs.jingle.analysis.StaticAnalysis;
import com.kerosenelabs.jingle.dependencies.Dependencies;
import com.kerosenelabs.jingle.lsp.LanguageServer;
import com.kerosenelabs.jingle.mcp.McpServer;
import com.kerosenelabs.jingle.project.Sources;
import com.kerosenelabs.jingle.orm.SqliteStorage;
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
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Objects;

public final class Main {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String VERSION = Objects.toString(
            Main.class.getPackage().getImplementationVersion(), "dev");
    private final ArgumentParser parser = new ArgumentParser("jingle", "Write less. Get some REST.");
    private final Console console = Console.detect();
    private int exitCode;

    @FunctionalInterface
    private interface Action {
        void run(Arguments input) throws IOException, GeneralSecurityException, InterruptedException;
    }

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
        register("analyze", "List symbols, references and effects, or trace a change", this::analyze)
                .argument("PROJECT").option("at", "FILE:LINE:COLUMN", "Show references and affected declarations");
        register("db-init", "Create the initial SQLite schema", this::initializeDatabase)
                .argument("PROJECT").option("database", "FILE", "SQLite file (default PROJECT/jingle.sqlite)");
        register("eval", "Evaluate one request (default GET)", this::evaluate)
                .argument("PROJECT").argument("TARGET")
                .option("method", "METHOD", "GET, POST, PUT, PATCH or DELETE")
                .option("body", "JSON", "JSON request object")
                .option("database", "FILE", "SQLite file (default PROJECT/jingle.sqlite)");
        register("run", "Serve HTTPS (8443 by default, 0 for any free port)", this::serve)
                .argument("PROJECT").option("port", "N", "HTTPS port")
                .option("log-format", "FORMAT", "Request log on stderr: text (default) or json")
                .option("database", "FILE", "SQLite file (default PROJECT/jingle.sqlite)")
                .option("host", "ADDRESS", "Bind address (default 127.0.0.1)")
                .option("tls-keystore", "FILE", "PKCS#12 TLS identity using JINGLE_TLS_PASSWORD");
        register("lsp", "Serve diagnostics and semantic tools over stdio",
                input -> exitCode = new LanguageServer(JSON).listen(System.in, System.out));
        register("--version", "Print the installed version",
                input -> System.out.println(console.isColor()
                        ? console.bold(console.gold("jingle")) + " " + console.purple(VERSION)
                        : "jingle " + VERSION));
        register("--help", "Show this help", input -> help(System.out));
    }

    public static void main(String[] args) throws DuplicateCommandException {
        var cli = new Main(args.length == 1 && args[0].equals("install"));
        try {
            cli.parser.parseOrThrow(args.length == 0 ? new String[]{"--help"} : args);
        } catch (UsageException e) {
            System.err.println(cli.console.bold(cli.console.red("jingle:")) + " " + e.getMessage());
            cli.help(System.err);
            cli.exitCode = 2;
        }
        System.exit(cli.exitCode);
    }

    private Command register(String name, String description, Action action) throws DuplicateCommandException {
        var command = Command.of(name, description, input -> invoke(action, input));
        parser.addCommand(command);
        return command;
    }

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
                    var problem = failure.diagnostic();
                    String location = "%s:%d:%d".formatted(failure.file(), problem.line(), problem.column());
                    String code = "[" + problem.code() + "]";
                    System.err.println(console.cyan(location) + " " + console.bold(console.red(code))
                            + " " + StaticAnalysis.message(failure));
                }
            }
            exitCode = 1;
        } catch (IOException | GeneralSecurityException | InvalidPathException e) {
            System.err.println(console.bold(console.red("jingle:")) + " " + e.getMessage());
            exitCode = 2;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exitCode = 130;
        }
    }

    private void installed(int count) {
        String noun = count == 1 ? "dependency" : "dependencies";
        System.out.println(console.green("Installed") + " " + console.bold(String.valueOf(count))
                + " Java " + noun + ".");
    }

    private void add(Arguments input) throws IOException {
        if (!"resource".equals(input.argument("KIND"))) throw new UsageException("Expected add resource NAME.");
        Path file = Sources.addResource(Path.of(""), input.argument("NAME"));
        System.out.println(console.green("Created") + " " + console.cyan(file.toString()));
    }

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
        System.out.println(console.green("Created") + " " + console.cyan(target.toString()));
    }

    private void copyExample(String resource, Path file) throws IOException {
        try (var starter = Main.class.getResourceAsStream(resource)) {
            if (starter == null) {
                throw new IOException("Missing bundled starter");
            }
            Files.copy(starter, file);
        }
    }

    private Program load(Arguments input) throws IOException {
        return Sources.load(Path.of(input.argument("PROJECT")));
    }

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

    private static int coordinate(String value) {
        try {
            int number = Integer.parseInt(value);
            if (number > 0) return number - 1;
        } catch (NumberFormatException ignored) {
            // Use the same diagnostic for non-numeric and out-of-range positions.
        }
        throw new UsageException("Use positive line and column numbers.");
    }

    private SqliteStorage sqlite(Arguments input, Program program) {
        Path project = Path.of(input.argument("PROJECT"));
        Path file = input.value("database").map(Path::of).orElseGet(() -> project.resolve("jingle.sqlite"));
        return new SqliteStorage(file, program.models());
    }

    private void initializeDatabase(Arguments input) throws IOException {
        sqlite(input, load(input)).initialize();
        System.out.println(console.green("SQLite schema ready."));
    }

    private Program loadForExecution(Arguments input) throws IOException {
        var program = load(input);
        if (program.models().isEmpty()) return program;
        var storage = sqlite(input, program);
        storage.validateSchema();
        return program.withStorage(storage);
    }

    private void evaluate(Arguments input) throws IOException {
        Program.Method method;
        try {
            method = Program.Method.valueOf(input.value("method").orElse("GET"));
        } catch (IllegalArgumentException e) {
            throw new UsageException("Expected GET, POST, PUT, PATCH or DELETE.");
        }
        var request = new Program.Input(method, input.argument("TARGET"), input.value("body").orElse(null), "application/json");
        var response = loadForExecution(input).evaluate(request).response();
        System.out.println(JSON.writeValueAsString(response));
    }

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
        var program = loadForExecution(input);
        Path project = Path.of(input.argument("PROJECT"));
        // Without a name in jingle.toml, use the directory name, also when the argument is a dot.
        String name = new Dependencies(project).projectName()
                .orElseGet(() -> WebUi.nameOf(project.toAbsolutePath().normalize()));
        var webUi = new WebUi(program, name);
        var log = new ServerLog(System.err, format, JSON, console);
        new LocalServer(program::evaluate, console, webUi, JSON, log, access)
                .serve(address, Integer.parseInt(port), tls == null ? LocalTls.create(address) : tls, System.out, VERSION);
    }
}
