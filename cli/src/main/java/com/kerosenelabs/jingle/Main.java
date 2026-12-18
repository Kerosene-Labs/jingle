package com.kerosenelabs.jingle;

import com.fasterxml.jackson.databind.ObjectMapper;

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
    private static final String USAGE = """
            Jingle — interpreted REST endpoints for the JVM

              jingle new FILE                 Create a starter .jgl file
              jingle check [--json] FILE      Validate without serving
              jingle eval FILE TARGET         Evaluate one GET, e.g. '/hello/Ada?visits=2'
              jingle run FILE [--port N]      Serve local HTTPS (8443 by default, 0 for any free port)
              jingle lsp                      Serve highlighting over standard input/output
              jingle --version                Print the installed version
            """;
    private static final ObjectMapper JSON = new ObjectMapper();

    private Main() {}

    public static void main(String[] args) {
        int exit = 2;
        try {
            exit = execute(args, System.out, System.err);
        } catch (FileAlreadyExistsException e) {
            System.err.println("File already exists: " + e.getFile());
        } catch (IOException | GeneralSecurityException | InvalidPathException e) {
            System.err.println("jingle: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exit = 130;
        }
        System.exit(exit);
    }

    private static int execute(String[] args, PrintStream out, PrintStream err)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (args.length == 0 || args.length == 1 && args[0].equals("--help")) {
            out.print(USAGE);
            return 0;
        }
        String command = args[0];
        if (args.length == 1 && command.equals("--version")) {
            out.println("jingle " + Main.class.getPackage().getImplementationVersion());
            return 0;
        }
        if (args.length == 1 && command.equals("lsp")) {
            return new LanguageServer(JSON).listen(System.in, out);
        }
        if (args.length == 2 && command.equals("new")) {
            try (var starter = Main.class.getResourceAsStream("/greeting.jgl")) {
                if (starter == null) {
                    throw new IOException("Missing bundled starter");
                }
                Files.copy(starter, Path.of(args[1]));
            }
            out.println("Created " + args[1]);
            return 0;
        }
        boolean structured = command.equals("check") && args.length == 3 && args[1].equals("--json");
        boolean valid = switch (command) {
            case "check" -> structured || args.length == 2 && !args[1].equals("--json");
            case "eval" -> args.length == 3;
            case "run" -> args.length == 2 || args.length == 4 && args[2].equals("--port");
            default -> false;
        };
        if (!valid) {
            err.print(USAGE);
            return 2;
        }
        int port = 8443;
        if (args.length == 4) {
            if (!args[3].matches("[0-9]{1,5}") || Integer.parseInt(args[3]) > 65535) {
                err.println("Port must be an integer from 0 to 65535.");
                return 2;
            }
            port = Integer.parseInt(args[3]);
        }
        Path file = Path.of(args[structured ? 2 : 1]);
        Program program;
        try {
            program = Program.parse(Files.readString(file));
        } catch (MalformedInputException e) {
            err.println("jingle: " + file + " must be UTF-8.");
            return 2;
        } catch (SourceError e) {
            var problem = e.diagnostic();
            if (structured) {
                out.println(JSON.writeValueAsString(Map.of("file", file.toString(), "error", problem)));
            } else {
                err.printf("%s:%d:%d [%s] %s%n", file, problem.line(), problem.column(),
                        problem.code(), problem.message());
            }
            return 1;
        }
        switch (command) {
            case "check" -> out.println(structured
                    ? JSON.writeValueAsString(Map.of("file", file.toString(), "ok", true))
                    : "OK " + file);
            case "eval" -> out.println(JSON.writeValueAsString(program.get(args[2])));
            case "run" -> new LocalServer(program, JSON).serve(port, out);
        }
        return 0;
    }
}
