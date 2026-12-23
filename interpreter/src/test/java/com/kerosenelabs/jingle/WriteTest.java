package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.kerosenelabs.jingle.Program.Method.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests HTTP write-method dispatch ({@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE}),
 * strict JSON request-body validation, media-type and size limits, and nested collection
 * binding with resource response checking.
 */
class WriteTest {
    /** Minimal public {@code POST /items} endpoint accepting a {@code Number} body field. */
    private static final String CREATE = """
            endpoint POST "/items"
                allow public
                accepts quantity as Number from body
                return {"quantity": quantity} with 201
            """;

    /**
     * Verifies method/path dispatching, HTTP 405 {@code Allow} headers, 404 on unknown
     * paths, 204/400 on {@code DELETE}, duplicate-route errors ({@code JGL103}), and
     * rejection of invalid method/status combinations.
     *
     * @throws Exception if reading the store example file fails
     */
    @Test void dispatchesByMethodAndPath() throws Exception {
        var program = Program.parse(Files.readString(Path.of("../docs/examples/store/resources/items/item.jgl")));
        var wrong = program.evaluate("/api/items/7");
        assertEquals(405, wrong.response().status());
        assertEquals(List.of(PUT, PATCH, DELETE), wrong.allowed());
        assertEquals(404, program.get("/api/elsewhere").status());
        assertEquals(204, program.evaluate(new Program.Input(DELETE, "/api/items/7", null, null)).response().status());
        assertEquals(400, program.evaluate(new Program.Input(DELETE, "/api/items/invalid", null, null)).response().status());
        assertEquals("JGL103", assertThrows(SourceError.class, () -> Program.parse(CREATE + CREATE)).diagnostic().code());
        assertThrows(SourceError.class, () -> Program.parse(CREATE.replace("201", "204")));
        assertThrows(SourceError.class, () -> Program.parse(CREATE.replace("POST", "TRACE")));
        assertThrows(SourceError.class, () -> Program.parse(CREATE.replace("POST", "GET").replace("201", "200")));
    }

    /**
     * Verifies that malformed, empty, non-object, duplicate-key, unknown-field, or
     * wrong-typed JSON bodies return 400, non-JSON content types return 415, and bodies
     * exceeding the byte limit return 413.
     */
    @Test void checksTheEntireJsonObjectBeforeExecution() {
        var program = Program.parse(CREATE);
        for (String body : List.of("", "{}", "[]", "null", "{", "{\"quantity\":1}{}",
                "{\"quantity\":null}", "{\"quantity\":true}", "{\"quantity\":1.5}",
                "{\"quantity\":\"1\"}", "{\"quantity\":9223372036854775808}",
                "{\"quantity\":1,\"quantity\":2}", "{\"quantity\":1,\"other\":0}")) {
            assertEquals(400, program.evaluate(new Program.Input(POST, "/api/items", body, "application/json"))
                    .response().status(), body);
        }
        assertEquals(415, program.evaluate(new Program.Input(POST, "/api/items", "{}", "text/plain")).response().status());
        assertEquals(413, program.evaluate(new Program.Input(POST, "/api/items", "é".repeat(524289),
                "application/json")).response().status());
    }

    /**
     * Verifies binding of nested object lists alongside query parameters, case-insensitive
     * JSON media-type headers with charset, and {@code JGL204} enforcement against resource
     * response types.
     */
    @Test void bindsNestedCollectionsAndQueryAndChecksResourceSuccessTypes() {
        var checker = new ResourceChecker();
        checker.type("Result.jgl", "type Result\n    has saved as Boolean\n");
        String source = """
                import Result from "Result"
                resource Item
                    endpoint POST "/" returns Result
                        allow public
                        accepts rows as List of {"name": Text} from body
                        accepts save as Boolean from query
                        return {"saved": save} with 201
                """;
        checker.newScope().definition("items/item.jgl", source);
        var app = checker.check();
        assertEquals(Map.of("saved", true), app.evaluate(new Program.Input(POST, "/api/items?save=true",
                "{\"rows\":[{\"name\":\"Ada\"}]}", "Application/JSON; charset=UTF-8")).response().body());
        assertEquals(400, app.evaluate(new Program.Input(POST, "/api/items?save=true",
                "{\"rows\":[{\"name\":42}]}", "application/json")).response().status());
        var broken = new ResourceChecker();
        broken.type("Result.jgl", "type Result\n    has saved as Text\n");
        broken.newScope().definition("items/item.jgl", source);
        assertEquals("JGL204", assertThrows(SourceError.class, broken::check).diagnostic().code());
    }
}
