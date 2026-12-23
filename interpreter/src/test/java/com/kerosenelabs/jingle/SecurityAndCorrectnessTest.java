package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests security and correctness invariants across endpoint authorization, percent-decoded
 * routing, actor propagation, NUL-byte rejection, cron validation, nested section imports,
 * and numeric {@code Decimal} equality.
 */
class SecurityAndCorrectnessTest {
    /**
     * Verifies that access policies are enforced after percent-decoding the request path,
     * authenticated actors propagate into {@link Storage.Call#actor()}, and the default
     * CLI principal retains evaluation access.
     */
    @Test
    void enforcesEndpointAccessAfterPercentDecodingAndPropagatesActor() {
        var program = Program.parse("""
                persistent web resource Item
                    has name as Text
                    access
                        public has list
                        has create
                        role "admin" has delete
                """);
        var recordedActor = new AtomicReference<String>();
        Storage fakeStorage = call -> {
            recordedActor.set(call.actor());
            return switch (call.operation()) {
                case LIST -> new Storage.Result.Page(List.of(), null);
                case CREATE -> new Storage.Result.Row(Map.of("id", "00000000-0000-0000-0000-000000000001", "name", call.fields().get("name")));
                case DELETE -> Storage.Result.Status.DELETED;
                default -> Storage.Result.Status.MISSING;
            };
        };
        var bound = program.withStorage(fakeStorage);

        // Percent-encoded /api and segment still enforce authenticated/role policies (SEC-01)
        var anonCreate = bound.evaluate(new Program.Input(
                Program.Method.POST, "/%61pi/%69tems", "{\"name\":\"Desk\"}", "application/json",
                Program.Principal.ANONYMOUS));
        assertEquals(401, anonCreate.response().status());
        assertEquals("authentication_required", anonCreate.failure().code());

        var user = new Program.Principal("u1", "alice@example.com", "user");
        var userCreate = bound.evaluate(new Program.Input(
                Program.Method.POST, "/%61pi/%69tems", "{\"name\":\"Desk\"}", "application/json", user));
        assertEquals(201, userCreate.response().status());
        assertEquals("alice@example.com", recordedActor.get());

        var userDelete = bound.evaluate(new Program.Input(
                Program.Method.DELETE, "/%61pi/%69tems/00000000-0000-0000-0000-000000000001", null, null, user));
        assertEquals(403, userDelete.response().status());
        assertEquals("forbidden", userDelete.failure().code());

        var admin = new Program.Principal("u2", "admin@example.com", "admin");
        var adminDelete = bound.evaluate(new Program.Input(
                Program.Method.DELETE, "/%61pi/%69tems/00000000-0000-0000-0000-000000000001", null, null, admin));
        assertEquals(204, adminDelete.response().status());
        assertEquals("admin@example.com", recordedActor.get());

        // CLI principal retains bypass for jingle eval
        assertEquals(201, bound.evaluate(new Program.Input(
                Program.Method.POST, "/api/items", "{\"name\":\"Lamp\"}", "application/json")).response().status());
    }

    /**
     * Verifies that embedded NUL bytes ({@code %00} or {@code \u0000}) are rejected with
     * HTTP 400 in path parameters, query parameters, and JSON body text inputs.
     */
    @Test
    void rejectsNulBytesInPathsQueriesAndJsonTextInputs() {
        var program = Program.parse("""
                endpoint POST "/echo/{slug}"
                    allow public
                    accepts slug as Text from path
                    accepts tag as Text from query
                    accepts note as Text from body
                    return {"slug": slug, "tag": tag, "note": note} with 200
                """);
        assertEquals(400, program.evaluate(new Program.Input(
                Program.Method.POST, "/api/echo/ab%00cd?tag=ok", "{\"note\":\"hi\"}", "application/json")).response().status());
        assertEquals(400, program.evaluate(new Program.Input(
                Program.Method.POST, "/api/echo/abcd?tag=a%00b", "{\"note\":\"hi\"}", "application/json")).response().status());
        var nulBody = program.evaluate(new Program.Input(
                Program.Method.POST, "/api/echo/abcd?tag=ok", "{\"note\":\"hi\\u0000there\"}", "application/json"));
        assertEquals(400, nulBody.response().status());
        assertEquals("note", nulBody.failure().field());
    }

    /**
     * Verifies static rejection of invalid cron expressions ({@code JGL220}) and unclosed
     * role string literals ({@code JGL002}), as well as matching semantics of
     * {@link CronSchedule#parseSchedule}.
     */
    @Test
    void validatesCronSchedulesAndUnclosedRoleStringsStatically() {
        var badCron = assertThrows(SourceError.class, () -> {
            var checker = new ResourceChecker();
            checker.newScope().definition("resources/tasks/task.jgl", """
                    resource Task
                        function ping returns Text
                            return "ok"
                        schedule "invalid cron"
                            run ping
                        endpoint GET "/"
                            allow public
                            return {"ok": true} with 200
                    """);
            checker.check();
        });
        assertEquals("JGL220", badCron.diagnostic().code());

        var unclosedRole = assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/admin"
                    allow role "admin
                    return {"ok": true} with 200
                """));
        assertEquals("JGL002", unclosedRole.diagnostic().code());

        var schedule = CronSchedule.parseSchedule("every day at 09:30");
        assertTrue(schedule.matches(ZonedDateTime.of(2026, 6, 1, 9, 30, 0, 0, ZoneOffset.UTC)));
        assertFalse(schedule.matches(ZonedDateTime.of(2026, 6, 1, 9, 31, 0, 0, ZoneOffset.UTC)));
    }

    /**
     * Verifies privacy classification and helper detection for nested section layouts
     * ({@code resources/&lt;section&gt;/&lt;resource&gt;/...}) and confirms cross-section
     * type imports resolve via {@link ResourceChecker}.
     */
    @Test
    void resolvesNestedSectionImportsHelpersAndResourceTypes() {
        assertFalse(ImportPath.isPrivate(
                "resources/sales/deals/deal.jgl",
                "resources/ops/playbooks/types/sla_plan.jgl"));
        assertTrue(ImportPath.isPrivate(
                "resources/sales/deals/deal.jgl",
                "resources/ops/playbooks/lib/internal.jgl"));
        assertTrue(ImportPath.isPrivate(
                "resources/sales/deals/deal.jgl",
                "resources/ops/playbooks/lib/types/secret.jgl"));
        assertTrue(ImportPath.isHelperFile("resources/sales/deals/lib/scoring.jgl"));
        assertTrue(ImportPath.isHelperFile("resources/sales/deals/service.jgl"));
        assertFalse(ImportPath.isHelperFile("resources/sales/deals/deal.jgl"));

        var checker = new ResourceChecker();
        checker.type("resources/ops/playbooks/types/sla_plan.jgl", """
                type SlaPlan
                    has hours as Number
                """);
        var scope = checker.newScope().section("ops");
        scope.definition("resources/ops/playbooks/playbook.jgl", """
                import SlaPlan from "./types/sla_plan"

                resource Playbook
                    endpoint GET "/sla" returns SlaPlan
                        allow public
                        return {"hours": 4} with 200
                """);
        var program = checker.check();
        var inspected = Inspection.of(program).resource("Playbook");
        assertNotNull(inspected);
        assertEquals(1, inspected.types().size());
        assertEquals("SlaPlan", inspected.types().getFirst().name());
    }

    /**
     * Verifies that {@code Decimal} equality compares numerical value rather than text
     * spelling, treating {@code 10.5} and {@code 10.500} as equal.
     */
    @Test
    void comparesDecimalsNumericallyIgnoringTrailingZeros() {
        var program = Program.parse("""
                endpoint GET "/compare"
                    allow public
                    accepts a as Decimal from query
                    accepts b as Decimal from query
                    return {"same": a is b, "diff": a is not b} with 200
                """);
        var equal = program.get("/api/compare?a=10.5&b=10.500");
        assertEquals(200, equal.status());
        assertEquals(true, equal.body().get("same"));
        assertEquals(false, equal.body().get("diff"));

        var unequal = program.get("/api/compare?a=10.5&b=10.51");
        assertEquals(false, unequal.body().get("same"));
        assertEquals(true, unequal.body().get("diff"));
    }
}
