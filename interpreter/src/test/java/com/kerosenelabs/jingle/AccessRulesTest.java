package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AccessRulesTest {
    @Test
    void parsesPublicAuthenticatedAndRoleRulesOnPersistentAndCustomEndpoints() {
        var program = Program.parse("""
                persistent web resource Item
                    has name as Text
                    allow public to list
                    allow authenticated to create
                    allow role "Admin" to delete
                """);
        var routes = Inspection.of(program).routes();
        assertEquals("public", routes.stream().filter(r -> r.method().equals("GET")).findFirst().orElseThrow().access());
        assertEquals("authenticated", routes.stream().filter(r -> r.method().equals("POST")).findFirst().orElseThrow().access());
        assertEquals("role:admin", routes.stream().filter(r -> r.method().equals("DELETE")).findFirst().orElseThrow().access());

        var custom = Program.parse("""
                endpoint GET "/admin"
                    allow role "ops"
                    return { "ok": true } with 200
                """);
        assertEquals("role:ops", Inspection.of(custom).routes().getFirst().access());

        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow role ""
                    return { "ok": true } with 200
                """));
    }
}
