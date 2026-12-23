package com.kerosenelabs.jingle;

import io.kerosenelabs.arg.Arguments;
import io.kerosenelabs.arg.exception.UsageException;

import java.io.IOException;

/**
 * CLI handlers for built-in user account management ({@code user-add}, {@code user-list}, {@code user-remove}).
 */
final class UserCommands {
    private final Console console;
    private final DatabaseCommands.StorageOpener opener;

    /**
     * Creates a user command handler.
     *
     * @param console terminal styling helper
     * @param opener  factory returning a project-scoped {@link com.kerosenelabs.jingle.orm.JdbcStorage}
     */
    UserCommands(Console console, DatabaseCommands.StorageOpener opener) {
        this.console = console;
        this.opener = opener;
    }

    /**
     * Creates a new user account, requiring at least an 8-character password via {@code --password}
     * or {@code JINGLE_USER_PASSWORD}. Defaults the role to {@code "user"} when {@code --role} is omitted.
     *
     * @param input parsed CLI arguments containing {@code PROJECT} and {@code EMAIL}
     * @throws IOException    if the password is shorter than 8 characters or database access fails
     * @throws UsageException if no password is provided
     */
    void add(Arguments input) throws IOException {
        String password = input.value("password").orElseGet(() -> System.getenv("JINGLE_USER_PASSWORD"));
        if (password == null || password.isEmpty()) {
            throw new UsageException("Provide --password or set JINGLE_USER_PASSWORD.");
        }
        if (password.length() < 8) {
            throw new IOException("Password must be at least 8 characters.");
        }
        String role = input.value("role").orElse("user");
        try (var db = opener.open(input)) {
            var auth = db.auth();
            auth.initialize();
            var user = auth.addUser(input.argument("EMAIL"), password, role);
            System.out.println(console.green("Added user ") + user.email() + " (" + user.role() + ")");
        }
    }

    /**
     * Lists all user accounts (email, role, and UUID) without exposing password hashes.
     *
     * @param input parsed CLI arguments containing {@code PROJECT}
     * @throws IOException if opening or querying the auth store fails
     */
    void list(Arguments input) throws IOException {
        try (var db = opener.open(input)) {
            var auth = db.auth();
            auth.initialize();
            var users = auth.listUsers();
            if (users.isEmpty()) {
                System.out.println("No users.");
                return;
            }
            for (var user : users) {
                System.out.println(user.email() + "\t" + user.role() + "\t" + user.id());
            }
        }
    }

    /**
     * Removes a user account by email and cascades deletion to its active sessions.
     *
     * @param input parsed CLI arguments containing {@code PROJECT} and {@code EMAIL}
     * @throws IOException if opening or updating the auth store fails
     */
    void remove(Arguments input) throws IOException {
        try (var db = opener.open(input)) {
            var auth = db.auth();
            auth.initialize();
            boolean removed = auth.removeUser(input.argument("EMAIL"));
            System.out.println(removed ? console.green("Removed user.") : "User not found.");
        }
    }
}
