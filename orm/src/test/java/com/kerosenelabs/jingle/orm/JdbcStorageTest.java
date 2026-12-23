package com.kerosenelabs.jingle.orm;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceChecker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import static com.kerosenelabs.jingle.Program.Method.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for {@link JdbcStorage} covering hidden resources, foreign-key
 * enforcement, cursor pagination, schema-drift rejection, concurrent unique writes,
 * and JDBC URL dialect detection.
 */
class JdbcStorageTest {
    /** Temporary directory holding per-test SQLite database files. */
    @TempDir Path files;

    /**
     * Loads and checks the documented {@code directory} example resources.
     *
     * @return checked {@link Program} containing Customer, Order, and Health resources
     * @throws IOException if reading any example source file fails
     */
    private static Program loadDirectory() throws IOException {
        var checker = new ResourceChecker();
        Path examples = Path.of("../docs/examples/directory");
        for (String file : List.of("resources/customers/customer.jgl", "resources/orders/order.jgl",
                "resources/health/health.jgl")) {
            checker.newScope().definition(file, Files.readString(examples.resolve(file)));
        }
        return checker.check();
    }

    /**
     * Evaluates an HTTP request against {@code /api/&lt;path&gt;} with JSON content type.
     *
     * @param app    program bound to storage
     * @param method HTTP method
     * @param path   path segment relative to {@code /api/}
     * @param body   optional JSON request body
     * @return evaluated {@link Program.Response}
     */
    private static Program.Response request(Program app, Program.Method method, String path, String body) {
        return app.evaluate(new Program.Input(method, "/api/" + path, body, "application/json")).response();
    }

    /**
     * Verifies that a persistent resource without an {@code access} block returns 404
     * and never invokes the underlying {@link com.kerosenelabs.jingle.Storage}.
     */
    @Test
    void aResourceWithNoAccessRuleMakesNoRepositoryCalls() {
        var program = Program.parse("""
                persistent web resource Hidden
                    has title as Text
                """);
        assertEquals("Hidden", program.models().getFirst().name());
        var app = program.withStorage(call -> fail("A hidden route must never reach storage."));
        assertEquals(404, request(app, GET, "hiddens", null).status());
        assertEquals(404, request(app, POST, "hiddens", "{\"title\":\"Unknown\"}").status());
    }

    /**
     * Verifies full CRUD lifecycle, schema validation before initialization, unique and
     * foreign-key conflict handling (409), cursor-based pagination, page-size bounds
     * (max 100), and 404 responses after deletion.
     *
     * @throws Exception if loading the example or executing database operations fails
     */
    @Test
    void enforcesRelationshipsAndServesBoundedPages() throws Exception {
        Program checked = loadDirectory();
        Path file = files.resolve("test.sqlite");
        var storage = new JdbcStorage(file, checked.models());
        assertThrows(IOException.class, storage::validateSchema);
        assertFalse(Files.exists(file));
        storage.initialize();
        storage.validateSchema();
        var app = checked.withStorage(storage);

        assertEquals(200, request(app, GET, "health", null).status());
        assertEquals(400, request(app, POST, "customers", """
                {"name":" ","email":"e"}
                """).status());
        String customer = """
                {"name":"Ada","email":"ada@example.test"}
                """;
        var created = request(app, POST, "customers", customer);
        assertEquals(201, created.status());
        String id = (String) created.body().get("id");
        assertDoesNotThrow(() -> UUID.fromString(id));
        assertEquals(409, request(app, POST, "customers", customer).status());

        var invalidOrder = request(app, POST, "orders", """
                {"customerId":"%s","quantity":2}
                """.formatted(UUID.randomUUID()));
        assertEquals(409, invalidOrder.status());
        var order = request(app, POST, "orders", """
                {"customerId":"%s","quantity":2}
                """.formatted(id));
        assertEquals(201, order.status(), order.toString());
        assertEquals(409, request(app, DELETE, "customers/" + id, null).status());

        var replaced = request(app, PUT, "customers/" + id, """
                {"name":"Ada B","email":"ada@example.test","active":false,"nickname":"A"}
                """);
        assertEquals(200, replaced.status());
        assertEquals(Map.of("id", id, "name", "Ada B", "email", "ada@example.test", "active", false, "nickname", "A"),
                replaced.body());
        var other = request(app, POST, "customers", """
                {"name":"Lin","email":"lin@example.test"}
                """);
        assertEquals(201, other.status());
        var page = request(app, GET, "customers?limit=1", null);
        assertEquals(200, page.status());
        assertEquals(1, ((List<?>) page.body().get("items")).size());
        String next = (String) page.body().get("next");
        assertNotNull(next);
        var second = request(app, GET, "customers?limit=1&after=" + next, null);
        assertEquals(1, ((List<?>) second.body().get("items")).size());
        assertNotEquals(page.body().get("items"), second.body().get("items"));
        assertFalse(second.body().containsKey("next"));
        assertEquals(400, request(app, GET, "customers?limit=101", null).status());

        assertEquals(204, request(app, DELETE, "orders/" + order.body().get("id"), null).status());
        assertEquals(204, request(app, DELETE, "customers/" + id, null).status());
        assertEquals(404, request(app, GET, "customers/" + id, null).status());
        assertEquals(404, request(app, DELETE, "customers/" + id, null).status());
        assertEquals(404, request(app, PUT, "customers/" + id, customer).status());
    }

    /**
     * Verifies that two concurrent inserts competing on a unique constraint yield exactly
     * one 201 and one 409 response, and that opening the database with a drifted model
     * fails both {@link JdbcStorage#validateSchema()} and {@link JdbcStorage#initialize()}.
     *
     * @throws Exception if concurrent execution or storage checks fail unexpectedly
     */
    @Test
    void refusesDriftAndReportsOneWinnerForConcurrentUniqueWrites() throws Exception {
        var checked = loadDirectory();
        Path file = files.resolve("test.sqlite");
        var storage = new JdbcStorage(file, checked.models());
        storage.initialize();
        var app = checked.withStorage(storage);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<Integer> insert = () -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return request(app, POST, "customers", "{\"name\":\"Ada\",\"email\":\"same@example.com\"}").status();
            };
            var first = workers.submit(insert);
            var second = workers.submit(insert);
            assertEquals(List.of(201, 409), java.util.stream.Stream.of(first.get(), second.get()).sorted().toList());
        }
        assertEquals(1, ((List<?>) request(app, GET, "customers", null).body().get("items")).size());

        var changed = Program.parse("""
                persistent resource Customer
                    has name as Text
                """);
        var stale = new JdbcStorage(file, changed.models());
        assertThrows(IOException.class, stale::validateSchema);
        assertThrows(IOException.class, stale::initialize);
        storage.validateSchema();
    }

    /**
     * Verifies that {@link JdbcStorage#dialect()} maps SQLite, PostgreSQL, and MySQL
     * JDBC URLs to their corresponding jOOQ {@link org.jooq.SQLDialect}.
     */
    @Test
    void detectsDialectFromJdbcUrl() {
        assertEquals(org.jooq.SQLDialect.SQLITE, new JdbcStorage(files.resolve("a.sqlite"), List.of()).dialect());
        assertEquals(org.jooq.SQLDialect.POSTGRES,
                new JdbcStorage("jdbc:postgresql://localhost:5432/app", "app", "secret", List.of()).dialect());
        assertEquals(org.jooq.SQLDialect.MYSQL,
                new JdbcStorage("jdbc:mysql://localhost:3306/app", "app", "secret", List.of()).dialect());
    }
}
