package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.kerosenelabs.arg.ArgumentParser;
import io.kerosenelabs.arg.Arguments;
import io.kerosenelabs.arg.Command;
import io.kerosenelabs.arg.exception.DuplicateCommandException;
import io.kerosenelabs.arg.exception.UsageException;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.MalformedInputException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Map;

public final class Main {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ArgumentParser parser = new ArgumentParser("jingle", "Interpreted REST endpoints for the JVM");
    private int exitCode;

    @FunctionalInterface
    private interface Action {
        void run(Arguments input) throws IOException, GeneralSecurityException, InterruptedException;
    }

    private Main() throws DuplicateCommandException {
        register("new", "Create a starter .jgl file", this::create).argument("FILE");
        register("check", "Validate without serving", this::check)
                .argument("FILE").flag("json", "Write structured diagnostics");
        register("eval", "Evaluate one GET, e.g. '/hello/Ada?visits=2'", this::evaluate)
                .argument("FILE").argument("TARGET");
        register("run", "Serve local HTTPS (8443 by default, 0 for any free port)", this::serve)
                .argument("FILE").option("port", "N", "Local HTTPS port");
        register("lsp", "Serve highlighting over standard input/output",
                input -> exitCode = new LanguageServer(JSON).listen(System.in, System.out));
        register("--version", "Print the installed version",
                input -> System.out.println("jingle " + Main.class.getPackage().getImplementationVersion()));
        register("--help", "Show this help", input -> help(System.out));
    }

    public static void main(String[] args) throws DuplicateCommandException {
        var cli = new Main();
        try {
            cli.parser.parseOrThrow(args.length == 0 ? new String[]{"--help"} : args);
        } catch (UsageException e) {
            System.err.println("jingle: " + e.getMessage());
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
        out.println("Jingle — " + parser.getApplicationDescription());
        out.println();
        for (Command command : parser.getCommands()) {
            out.printf("  jingle %-25s %s%n", command.getUsage(), command.getHelpText());
        }
    }

    private void invoke(Action action, Arguments input) {
        try {
            action.run(input);
        } catch (FileAlreadyExistsException e) {
            System.err.println("File already exists: " + e.getFile());
            exitCode = 2;
        } catch (MalformedInputException e) {
            System.err.println("jingle: " + input.argument("FILE") + " must be UTF-8.");
            exitCode = 2;
        } catch (SourceError e) {
            var problem = e.diagnostic();
            String file = input.argument("FILE");
            if (input.has("json")) {
                System.out.println(JSON.createObjectNode().put("file", file).set("error", JSON.valueToTree(problem)));
            } else {
                System.err.printf("%s:%d:%d [%s] %s%n", file, problem.line(), problem.column(),
                        problem.code(), problem.message());
            }
            exitCode = 1;
        } catch (IOException | GeneralSecurityException | InvalidPathException e) {
            System.err.println("jingle: " + e.getMessage());
            exitCode = 2;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exitCode = 130;
        }
    }

    private void create(Arguments input) throws IOException {
        Path file = Path.of(input.argument("FILE"));
        try (var starter = Main.class.getResourceAsStream("/greeting.jgl")) {
            if (starter == null) {
                throw new IOException("Missing bundled starter");
            }
            Files.copy(starter, file);
        }
        System.out.println("Created " + file);
    }

    private Program load(Arguments input) throws IOException {
        return Program.parse(Files.readString(Path.of(input.argument("FILE"))));
    }

    private void check(Arguments input) throws IOException {
        load(input);
        String file = input.argument("FILE");
        System.out.println(input.has("json")
                ? JSON.writeValueAsString(Map.of("file", file, "ok", true))
                : "OK " + file);
    }

    private void evaluate(Arguments input) throws IOException {
        var response = load(input).get(input.argument("TARGET"));
        System.out.println(JSON.writeValueAsString(response));
    }

    private void serve(Arguments input) throws IOException, GeneralSecurityException, InterruptedException {
        String port = input.value("port").orElse("8443");
        if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) > 65535) {
            throw new UsageException("Port must be an integer from 0 to 65535.");
        }
        new LocalServer(load(input), JSON).serve(Integer.parseInt(port), System.out);
    }
}
