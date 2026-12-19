package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.kerosenelabs.jingle.Program.Method.*;
import static org.junit.jupiter.api.Assertions.*;

class WriteTest {
    private static final String CREATE = """
            endpoint POST "/items"
                allow public
                accepts quantity as Integer from body
                return {"quantity": quantity} with 201
            end
            """;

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

    @Test void bindsNestedCollectionsAndQueryAndChecksResourceSuccessTypes() {
        var checker = new ResourceChecker();
        checker.type("Result.jgl", "type Result\n has saved as Boolean\nend\n");
        String source = """
                resource Item
                    endpoint POST "/" returns Result
                        allow public
                        accepts rows as List of {"name": Text} from body
                        accepts save as Boolean from query
                        return {"saved": save} with 201
                    end
                end
                """;
        checker.newScope().definition("items/item.jgl", source);
        var app = checker.check();
        assertEquals(Map.of("saved", true), app.evaluate(new Program.Input(POST, "/api/items?save=true",
                "{\"rows\":[{\"name\":\"Ada\"}]}", "Application/JSON; charset=UTF-8")).response().body());
        assertEquals(400, app.evaluate(new Program.Input(POST, "/api/items?save=true",
                "{\"rows\":[{\"name\":42}]}", "application/json")).response().status());
        var broken = new ResourceChecker();
        broken.type("Result.jgl", "type Result\n has saved as Text\nend\n");
        broken.newScope().definition("items/item.jgl", source);
        assertEquals("JGL204", assertThrows(SourceError.class, broken::check).diagnostic().code());
    }
}
