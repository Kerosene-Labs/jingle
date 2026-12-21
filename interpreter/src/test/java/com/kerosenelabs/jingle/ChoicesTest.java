package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChoicesTest {
    @Test
    void parsesAndValidatesChoiceFields() {
        var program = Program.parse("""
                persistent web resource Ticket
                    has id as UUID automatically generated
                    has title as Text required
                    has status as one of "open", "in_progress", "closed" default "open"
                    has priority as one of "low", "high" optional
                    allow public to create
                    allow public to find
                    allow public to list
                    allow public to replace
                    allow public to delete
                """);
        var model = program.models().getFirst();
        var status = model.columns().stream().filter(c -> c.name().equals("status")).findFirst().orElseThrow();
        assertEquals(Storage.Type.TEXT, status.type());
        assertEquals(List.of("open", "in_progress", "closed"), status.choices());
        assertEquals("open", status.defaultValue());

        var priority = model.columns().stream().filter(c -> c.name().equals("priority")).findFirst().orElseThrow();
        assertTrue(priority.optional());
        assertEquals(List.of("low", "high"), priority.choices());

        // Valid input binds with default applied when omitted.
        var valid = Persistence.bind(model, Storage.Operation.CREATE, Map.of("title", "Fix bug"));
        assertEquals("open", valid.fields().get("status"));

        // Explicit valid choice is accepted.
        var explicit = Persistence.bind(model, Storage.Operation.CREATE,
                Map.of("title", "Fix bug", "status", "closed", "priority", "high"));
        assertEquals("closed", explicit.fields().get("status"));
        assertEquals("high", explicit.fields().get("priority"));

        // Invalid choice is rejected with invalid_input.
        var bad = assertThrows(Request.BadInput.class, () -> Persistence.bind(model, Storage.Operation.CREATE,
                Map.of("title", "Fix bug", "status", "pending")));
        assertEquals("invalid_input", bad.failure().code());
        assertEquals("status", bad.failure().field());
    }

    @Test
    void rejectsDuplicateBlankAndUnknownDefaultChoices() {
        var duplicate = assertThrows(SourceError.class, () -> Program.parse("""
                persistent resource Ticket
                    has id as UUID automatically generated
                    has status as one of "open", "open"
                    allow public to list
                """));
        assertEquals("JGL210", duplicate.diagnostic().code());

        var blank = assertThrows(SourceError.class, () -> Program.parse("""
                persistent resource Ticket
                    has id as UUID automatically generated
                    has status as one of "open", "   "
                    allow public to list
                """));
        assertEquals("JGL210", blank.diagnostic().code());

        var badDefault = assertThrows(SourceError.class, () -> Program.parse("""
                persistent resource Ticket
                    has id as UUID automatically generated
                    has status as one of "open", "closed" default "pending"
                    allow public to list
                """));
        assertEquals("JGL210", badDefault.diagnostic().code());
    }

    @Test
    void supportsReusableChoiceTypeDeclarationsAndPatchUpdate() {
        var checker = new ResourceChecker();
        checker.type("types/priority.jgl", """
                choice Priority
                    "low"
                    "medium"
                    "high"
                """);
        checker.newScope().definition("resources/tickets/ticket.jgl", """
                persistent web resource Ticket
                    has id as UUID automatically generated
                    has title as Text required
                    has priority as Priority default "medium"
                    allow public to create
                    allow public to update
                    allow public to find
                """);
        var program = checker.check();
        var model = program.models().getFirst();
        var priority = model.columns().stream().filter(c -> c.name().equals("priority")).findFirst().orElseThrow();
        assertEquals(List.of("low", "medium", "high"), priority.choices());
        assertEquals("medium", priority.defaultValue());

        // PATCH / update leaves omitted fields out of call.fields() and does not apply defaults.
        var patch = Persistence.bind(model, Storage.Operation.UPDATE, Map.of("priority", "high"));
        assertEquals(Map.of("priority", "high"), patch.fields());
        assertFalse(patch.fields().containsKey("title"));

        // Invalid choice on PATCH is still rejected.
        var badPatch = assertThrows(Request.BadInput.class, () -> Persistence.bind(model, Storage.Operation.UPDATE,
                Map.of("priority", "urgent")));
        assertEquals("invalid_input", badPatch.failure().code());
        assertEquals("priority", badPatch.failure().field());

        // Duplicate choice in declaration fails with JGL203.
        var dupChoice = assertThrows(SourceError.class, () -> new ResourceChecker().type("types/bad.jgl", """
                choice Bad
                    "a"
                    "a"
                """));
        assertEquals("JGL203", dupChoice.diagnostic().code());
    }
}
