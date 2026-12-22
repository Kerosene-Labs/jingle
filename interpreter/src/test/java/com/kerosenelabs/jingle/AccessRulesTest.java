package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AccessRulesTest {
    @Test
    void parsesPublicDefaultAuthenticatedAndRoleRulesInAccessBlockAndEndpoints() {
        var program = Program.parse("""
                persistent web resource Item
                    has name as Text
                    access
                        public has list
                        has create
                        role "Admin" has delete
                """);
        var routes = Inspection.of(program).routes();
        assertEquals("public", routes.stream().filter(r -> r.method().equals("GET")).findFirst().orElseThrow().access());
        assertEquals("authenticated", routes.stream().filter(r -> r.method().equals("POST")).findFirst().orElseThrow().access());
        assertEquals("role:admin", routes.stream().filter(r -> r.method().equals("DELETE")).findFirst().orElseThrow().access());

        var allAccess = Program.parse("""
                persistent web resource Thing
                    has name as Text
                    access
                        has all
                """);
        assertEquals(6, Inspection.of(allAccess).routes().size());
        assertTrue(Inspection.of(allAccess).routes().stream().allMatch(r -> r.access().equals("authenticated")));

        var defaultEndpoint = Program.parse("""
                endpoint GET "/me"
                    return { "ok": true } with 200
                """);
        assertEquals("authenticated", Inspection.of(defaultEndpoint).routes().getFirst().access());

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

        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/old"
                    allow authenticated
                    return { "ok": true } with 200
                """));

        assertThrows(SourceError.class, () -> Program.parse("""
                persistent resource Old
                    has name as Text
                    allow public to list
                """));
    }
}
