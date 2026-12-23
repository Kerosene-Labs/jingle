package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceChecker;
import com.kerosenelabs.jingle.Storage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Tests authorization, data isolation, drawer rendering, audit gating, error-page redaction, and stylesheet coverage in {@link WebUi}. */
class WebUiSecurityAndDrawerTest {
    private static final String FORM = "application/x-www-form-urlencoded";

    /**
     * Verifies custom action and percent-encoded access resolution, FK dropdown and OOB table isolation for anonymous creates,
     * role-scoped record drawers (including leading-newline preservation in textareas), admin-only audit log handling,
     * login/error page redaction, and complete CSS class coverage on authenticated views.
     */
    @Test
    void enforcesCustomActionFkDropdownRefreshIsolationPatchDrawersAndAuditRole() {
        var checker = new ResourceChecker();
        checker.newScope().definition("resources/companies/company.jgl", """
                persistent web resource Company
                    has name as Text
                    access
                        role "admin" has list, create
                """);
        checker.newScope().definition("resources/tickets/ticket.jgl", """
                persistent web resource Ticket
                    has subject as Text
                    has notes as Text optional
                    has companyId as UUID optional references Company
                    access
                        public has create, find
                        has update
                        role "admin" has list, delete

                    endpoint POST "/escalate"
                        allow role "admin"
                        accepts ticketId as Text from body
                        accepts tags as List of Text from body
                        return {"escalated": ticketId} with 200
                """);
        var rawProgram = checker.check();

        var companyRows = List.of(Map.<String, Object>of(
                "id", "11111111-1111-1111-1111-111111111111", "name", "Secret Corp"));
        var ticketStore = new LinkedHashMap<String, Map<String, Object>>();
        Storage memStorage = call -> {
            if (call.model().name().equals("Company")) {
                return new Storage.Result.Page(companyRows, null);
            }
            return switch (call.operation()) {
                case CREATE -> {
                    String id = UUID.randomUUID().toString();
                    var row = new LinkedHashMap<String, Object>();
                    row.put("id", id);
                    row.putAll(call.fields());
                    ticketStore.put(id, row);
                    yield new Storage.Result.Row(Map.copyOf(row));
                }
                case FIND -> {
                    var found = ticketStore.get(call.id().toString());
                    yield found == null ? Storage.Result.Status.MISSING : new Storage.Result.Row(Map.copyOf(found));
                }
                case LIST -> new Storage.Result.Page(new ArrayList<>(ticketStore.values()), null);
                case UPDATE -> {
                    var existing = ticketStore.get(call.id().toString());
                    if (existing == null) yield Storage.Result.Status.MISSING;
                    existing.putAll(call.fields());
                    yield new Storage.Result.Row(Map.copyOf(existing));
                }
                case DELETE -> ticketStore.remove(call.id().toString()) != null
                        ? Storage.Result.Status.DELETED : Storage.Result.Status.MISSING;
                default -> Storage.Result.Status.MISSING;
            };
        };
        var program = rawProgram.withStorage(memStorage);
        var ui = new WebUi(program, "Helpdesk").withAuditReader((res, id, lim) -> List.of(
                new Storage.AuditEntry("a1", "Ticket", id == null ? "12345678" : id,
                        "UPDATE", "admin@example.com", "{\"subject\":\"Updated\"}", "2026-12-21T12:00:00Z")));

        var anon = Program.Principal.ANONYMOUS;
        var user = new Program.Principal("u1", "user@example.com", "user");
        var admin = new Program.Principal("u2", "admin@example.com", "admin");

        // 1. Custom action & percent-encoded path resolve exact requiredAccess (SEC-01, SEC-03 #1)
        assertEquals("role:admin", ui.requiredAccess("POST", "/web/tickets/escalate"));
        assertEquals("role:admin", ui.requiredAccess("POST", "/web/%74ickets/%65scalate"));
        assertEquals("authenticated", ui.requiredAccess("POST", "/web/tickets/_record/abc"));
        assertEquals("role:admin", ui.requiredAccess("GET", "/web/_audit"));
        assertEquals(401, ui.handle("POST", "/web/tickets/escalate", "in.ticketId=1&in.tags=urgent", FORM, true, anon).status());
        assertEquals(403, ui.handle("POST", "/web/tickets/escalate", "in.ticketId=1&in.tags=urgent", FORM, true, user).status());
        assertEquals(200, ui.handle("POST", "/web/tickets/escalate", "in.ticketId=1&in.tags=urgent", FORM, true, admin).status());

        // 2. Public create drawer must NOT leak restricted Company FK names to anonymous users (SEC-03 #2)
        var anonCreateForm = ui.handle("GET", "/web/tickets/_create", null, null, true, anon);
        assertEquals(200, anonCreateForm.status());
        assertFalse(anonCreateForm.body().contains("Secret Corp"), anonCreateForm.body());
        var adminCreateForm = ui.handle("GET", "/web/tickets/_create", null, null, true, admin);
        assertTrue(adminCreateForm.body().contains("Secret Corp"), adminCreateForm.body());

        // 3. Public create submission must NOT leak restricted Ticket list table via OOB swap (SEC-03 #3)
        var created = ui.handle("POST", "/web/tickets/_create", "in.subject=Public+ticket&in.notes=%0ALeading+newline", FORM, true, anon);
        assertEquals(200, created.status());
        assertFalse(created.body().contains("Public ticket"), "Restricted list table must be omitted on public create");
        String ticketId = ticketStore.keySet().iterator().next();

        // 4. Record drawer: anonymous sees read-only details (no edit form, no delete button, no audit history);
        //    authenticated user gets PATCH edit form (preserving leading newline in textarea!) without audit history;
        //    admin gets edit form + delete button + audit history + nav Sign out button (SEC-03 #4, SEC-04, BUG-07)
        var anonDrawer = ui.handle("GET", "/web/tickets/_record/" + ticketId, null, null, true, anon);
        assertEquals(200, anonDrawer.status());
        assertFalse(anonDrawer.body().contains("<form"), anonDrawer.body());
        assertFalse(anonDrawer.body().contains("History"), anonDrawer.body());
        assertFalse(anonDrawer.body().contains("/delete"), anonDrawer.body());

        var userDrawer = ui.handle("GET", "/web/tickets/_record/" + ticketId, null, null, true, user);
        assertEquals(200, userDrawer.status());
        assertTrue(userDrawer.body().contains("<form"), userDrawer.body());
        assertFalse(userDrawer.body().contains("History"), userDrawer.body());
        assertFalse(userDrawer.body().contains("/delete"), userDrawer.body());

        // Verify drawer_form.peb renders a leading newline before textarea value (HTML5 spec)
        var escalateAction = Console.of(com.kerosenelabs.jingle.Inspection.of(program), "Helpdesk")
                .sections().get(1).action("escalate");
        String multilineDrawer = new HtmlRenderer(Console.of(com.kerosenelabs.jingle.Inspection.of(program), "Helpdesk"), program)
                .drawerForm(escalateAction, "/web/tickets/escalate", "Escalate",
                        Map.of("tags", "\nfirst"), Map.of(), null, admin);
        assertTrue(multilineDrawer.contains(">\n\nfirst</textarea>"), multilineDrawer);

        var patched = ui.handle("POST", "/web/tickets/_record/" + ticketId,
                "in.subject=Patched+subject&in.notes=Updated", FORM, true, user);
        assertEquals(200, patched.status());
        assertEquals("Patched subject", ticketStore.get(ticketId).get("subject"));

        var adminDrawer = ui.handle("GET", "/web/tickets/_record/" + ticketId, null, null, true, admin);
        assertTrue(adminDrawer.body().contains("History"), adminDrawer.body());
        assertTrue(adminDrawer.body().contains("/delete"), adminDrawer.body());

        // 5. /web/_audit gated to admin & rejects malformed %zz query with 400 (not 500)
        assertEquals(401, ui.handle("GET", "/web/_audit", null, null, false, anon).status());
        assertEquals(403, ui.handle("GET", "/web/_audit", null, null, false, user).status());
        assertEquals(400, ui.handle("GET", "/web/_audit?resource=%zz", null, null, false, admin).status());
        var adminAudit = ui.handle("GET", "/web/_audit", null, null, false, admin);
        assertEquals(200, adminAudit.status());
        assertTrue(adminAudit.body().contains("Sign out"), adminAudit.body());
        assertTrue(adminAudit.body().contains("admin@example.com"), adminAudit.body());

        // 6. Unauthenticated login & error pages never leak admin/restricted nav or Audit log link
        var loginPage = ui.loginPage(200, null);
        assertFalse(loginPage.body().contains("/web/companies"), loginPage.body());
        assertFalse(loginPage.body().contains("/web/_audit"), loginPage.body());
        assertTrue(loginPage.body().contains("jingle-nav-drawer")); // tickets is public in this fixture
        var privateChecker = new ResourceChecker();
        privateChecker.newScope().definition("resources/secrets/secret.jgl", """
                persistent web resource Secret
                    has name as Text
                    access
                        has list
                """);
        var privateUi = new WebUi(privateChecker.check(), "Private");
        var privateLogin = privateUi.loginPage(200, null);
        assertFalse(privateLogin.body().contains("jingle-hamburger"), privateLogin.body());
        assertFalse(privateLogin.body().contains("jingle-nav-drawer"), privateLogin.body());
        var err404 = ui.failure(404, false);
        assertTrue(err404.body().contains("We couldn&#39;t find that page"), err404.body());
        assertFalse(err404.body().contains("/web/_audit"), err404.body());
        assertFalse(err404.body().contains("/web/companies"), err404.body());
        var userErr403 = ui.failure(403, false, user);
        assertFalse(userErr403.body().contains("/web/_audit"), userErr403.body());
        assertFalse(userErr403.body().contains("/web/companies"), userErr403.body());

        // Verify stylesheet covers every CSS class rendered on authenticated/admin pages too!
        String css = ui.handle("GET", "/web/_assets/styles.css", null, null, false, admin).body();
        Set<String> missing = new TreeSet<>();
        for (String html : List.of(adminAudit.body(), adminDrawer.body(), adminCreateForm.body())) {
            var attrs = Pattern.compile("class=\"([^\"]*)\"").matcher(html);
            while (attrs.find()) {
                for (String cls : attrs.group(1).split("\\s+")) {
                    if (!cls.isEmpty() && !css.contains("." + cls.replaceAll("([^A-Za-z0-9_-])", "\\\\$1"))) {
                        missing.add(cls);
                    }
                }
            }
        }
        assertEquals(Set.of(), missing);
    }
}
