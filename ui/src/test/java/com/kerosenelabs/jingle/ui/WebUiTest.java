package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Program;
import com.kerosenelabs.jingle.ResourceChecker;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class WebUiTest {
    private static final String FORM = "application/x-www-form-urlencoded";
    private final WebUi writes = new WebUi(example("store/resources/items/item.jgl"), "Corner store");
    private final WebUi greeting = new WebUi(example("greeting/resources/greetings/greeting.jgl"), "Greeting");
    private final WebUi arrays = new WebUi(example("people/resources/people/person.jgl"), "People");
    private final WebUi shop = new WebUi(shop(), WebUi.nameOf(Path.of("projects/corner_shop")));

    @Test
    void claimsOnlyTheRootAndWebPaths() {
        for (String target : new String[]{"/", "/?x=1", "/web", "/web?x=1", "/web/", "/web/anything"}) {
            assertTrue(writes.handles(target), target);
        }
        for (String target : new String[]{"/api", "/api/items", "/website", "/items", "web", ""}) {
            assertFalse(writes.handles(target), target);
        }
        assertFalse(writes.handles(null));
    }

    @Test
    void rootRedirectsToTheOverview() {
        for (String target : new String[]{"/", "/?x=1"}) {
            var root = get(shop, target);
            assertEquals(302, root.status());
            assertEquals("/web", root.headers().get("Location"));
            assertNull(root.body());
        }
        assertEquals(405, shop.handle("POST", "/", null, null, false).status());
    }

    @Test
    void startPageNamesTheAppAndEveryAction() {
        for (String target : new String[]{"/web", "/web/", "/web?tab=1"}) {
            var page = get(shop, target);
            assertEquals(200, page.status());
            assertTrue(page.body().contains("<title>Corner shop</title>"), page.body());
            for (String action : new String[]{"/web/items/view-items\"", "/web/items/find-item\"", "/web/items/add-item\"",
                    "/web/items/delete-item\"", "/web/items/cancel\"", "/web/reports/find-report\""}) {
                assertTrue(page.body().contains("href=\"" + action), action);
            }
        }
        // One section needs no start page.
        assertEquals("/web/items", get(writes, "/web").headers().get("Location"));
    }

    @Test
    void onlyWebResourcesAppearAndOthersKeepTheirApi() {
        assertFalse(get(shop, "/web").body().toLowerCase().contains("health"));
        assertEquals(404, get(shop, "/web/health").status());
        assertEquals(200, shop().evaluate("/api/health").response().status());
    }

    @Test
    void peopleNeverSeeHttpDetails() {
        for (var page : pages()) {
            String text = page.body().replaceAll("<[^>]*>", " ");
            assertFalse(Pattern.compile("/api|HTTP|JSON|\\b(GET|POST|PUT|PATCH|DELETE|INTEGER|TEXT|BOOLEAN)\\b|missing_input|invalid_input")
                    .matcher(text).find(), text);
        }
    }

    @Test
    void sectionsOpenOnContentThatNeedsNoInput() {
        for (String target : new String[]{"/web/items", "/web/items/view-items"}) {
            String page = get(shop, target).body();
            assertTrue(page.contains(">Unit price</th>") && page.contains(">Yes</td>") && page.contains(">No</td>"), page);
            assertFalse(page.contains("<form"), page);
        }
        assertTrue(get(shop, "/web/reports").body().contains("<form"));
    }

    @Test
    void unknownPagesAre404AndWrongMethodsNameTheAllowedOnes() {
        for (String target : new String[]{"/web/nope", "/web/items/nope", "/web/items/", "/web/items/add-item/more",
                "/web/%3Cscript%3E", "/web/_assets/nope.js"}) {
            assertEquals(404, get(shop, target).status(), target);
        }
        for (String target : new String[]{"/web", "/web/items", "/web/items/view-items"}) {
            var post = shop.handle("POST", target, "", FORM, false);
            assertEquals(405, post.status());
            assertEquals("GET", post.headers().get("Allow"));
        }
        var put = shop.handle("PUT", "/web/items/add-item", "", FORM, false);
        assertEquals(405, put.status());
        assertEquals("GET, POST", put.headers().get("Allow"));
    }

    @Test
    void writesSayWhatHappened() {
        var added = run(writes, "items/add-item", "in.title=Caf%C3%A9+table&in.quantity=3");
        assertEquals(201, added.status(), added.body());
        assertTrue(added.body().contains("Item added") && added.body().contains("Café table"), added.body());
        assertFalse(added.body().contains("value=\"3\""), "The form is ready for the next item");

        // PUT and PATCH on the same item need different names.
        var replaced = run(writes, "items/replace-item", "in.id=7&in.title=Desk&in.active=false");
        assertTrue(replaced.body().contains("Item replaced") && replaced.body().contains("value=\"Desk\""), replaced.body());
        assertTrue(run(writes, "items/update-item", "in.id=7&in.active=true").body().contains("Item updated"));

        // A 204 cannot carry the page that reports it.
        var deleted = run(writes, "items/delete-item", "in.id=7");
        assertEquals(200, deleted.status());
        assertTrue(deleted.body().contains("Item deleted"), deleted.body());
        assertTrue(deleted.body().contains("hx-confirm=\"Delete this item?\""), deleted.body());

        // Full pages include the custom confirmation modal and console script.
        var page = get(shop, "/web").body();
        assertTrue(page.contains("id=\"jingle-confirm-modal\""), page);
        assertTrue(page.contains("role=\"alertdialog\""), page);
        assertTrue(page.contains("/web/_assets/console.js?v="), page);
    }

    @Test
    void rendersAuditLogPageWhenReaderConfigured() {
        var audited = new WebUi(shop(), "Corner store").withAuditReader((resource, recordId, limit) ->
                java.util.List.of(new com.kerosenelabs.jingle.Storage.AuditEntry(
                        "a1", "Item", "12345678-1234-1234-1234-1234567890ab", "UPDATE", "alice",
                        "{\"unit_price\":9}", "2026-12-21T12:00:00Z")));
        var response = get(audited, "/web/_audit");
        assertEquals(200, response.status());
        assertTrue(response.body().contains("Audit log"), response.body());
        assertTrue(response.body().contains("alice"), response.body());
        assertTrue(response.body().contains("12345678"), response.body());
        assertTrue(response.body().contains("/web/_audit"), response.body());
        assertEquals(WebUi.CSP, response.headers().get("Content-Security-Policy"));
    }

    @Test
    void invalidInputIsExplainedBesideTheFieldAndKept() {
        var wrong = run(writes, "items/add-item", "in.title=Desk+%26+chair&in.quantity=three");
        assertEquals(400, wrong.status());
        assertTrue(wrong.body().contains("value=\"Desk &amp; chair\"") && wrong.body().contains("value=\"three\""), wrong.body());
        assertTrue(Pattern.compile("id=\"in-quantity-error\"[^>]*>Enter a whole number\\.<").matcher(wrong.body()).find(), wrong.body());
        assertTrue(Pattern.compile("name=\"in.quantity\" aria-describedby=\"in-quantity-error\" aria-invalid=\"true\"[^>]* autofocus")
                .matcher(wrong.body()).find(), wrong.body());

        assertTrue(run(writes, "items/add-item", "in.title=Desk").body().contains("Enter the quantity."));
        assertTrue(run(writes, "items/add-item", "in.quantity=99999999999999999999").body().contains("This number is too large."));
        assertTrue(run(writes, "items/update-item", "in.id=7&in.active=maybe").body().contains("Choose yes or no."));
        assertTrue(run(writes, "items/delete-item", "in.id=").body().contains("Enter the ID."));
        assertEquals(400, run(writes, "items/delete-item", "in.id=.").status());
        for (String malformed : new String[]{"in.id=%zz", "in.id=%FF"}) {
            assertEquals(400, run(writes, "items/delete-item", malformed).status());
        }
        assertEquals(415, writes.handle("POST", "/web/items/add-item", "{}", "application/json", true).status());
        assertEquals(413, run(writes, "items/add-item", "in.title=" + "a".repeat(FormDecoder.MAX_BYTES)).status());
    }

    @Test
    void refusalsShowTheAppsOwnMessage() {
        var positive = run(greeting, "greetings/find-greeting", "in.name=Ada&in.visits=0");
        assertEquals(400, positive.status(), positive.body());
        assertTrue(positive.body().contains("Visits must be positive") && positive.body().contains("value=\"Ada\""), positive.body());
        var missing = run(shop, "reports/find-report", "in.name=none");
        assertEquals(404, missing.status());
        assertTrue(missing.body().contains("We couldn&#39;t find that report"), missing.body());
    }

    @Test
    void formsUseAControlForEachType() {
        String add = get(shop, "/web/items/add-item").body();
        assertTrue(add.contains("inputmode=\"numeric\"") && add.contains("<textarea") && add.contains("type=\"radio\""), add);
        assertTrue(add.contains(">Unit price</label>"), add);
        assertTrue(get(shop, "/web/items/find-item").body().contains(">Item ID</label>"));
        // Booleans submit and lists take one entry per line.
        var added = run(shop, "items/add-item", "in.unit_price=5&in.in_stock=true&in.tags=oak%0D%0A%0D%0Apine");
        assertEquals(201, added.status(), added.body());
        assertTrue(added.body().contains("oak") && added.body().contains("pine"), added.body());
        assertTrue(run(arrays, "people/find-people", "in.empty=true").body().contains("Nothing here yet."));
    }

    @Test
    void pathAndQueryValuesAreEncodedOnce() {
        var plus = run(greeting, "greetings/find-greeting", "in.name=a%2Bb+c%3F%26&in.visits=2");
        assertEquals(200, plus.status(), plus.body());
        assertTrue(plus.body().contains("Hello, a+b c?&amp;"), plus.body());
    }

    @Test
    void escapesInputInFragmentsAndFullPages() {
        String form = "in.name=%3Cimg+src%3Dx%3E";
        for (boolean hx : new boolean[]{true, false}) {
            var response = shop.handle("POST", "/web/reports/find-report", form, FORM, hx);
            assertEquals(200, response.status(), response.body());
            assertEquals(!hx, response.body().startsWith("<!doctype html>"));
            assertTrue(response.body().contains("&lt;img src=x&gt;") && !response.body().contains("<img"), response.body());
        }
    }

    @Test
    void transportFailuresArePagesToo() {
        assertTrue(shop.failure(403, false).body().startsWith("<!doctype html>"));
        assertTrue(shop.failure(500, true).body().startsWith("<div id=\"action\""));
    }

    @Test
    void pagesSatisfyTheContentSecurityPolicy() {
        for (var page : pages()) {
            assertEquals(WebResponse.Content.HTML, page.content());
            assertEquals(WebUi.CSP, page.headers().get("Content-Security-Policy"));
            assertEquals("nosniff", page.headers().get("X-Content-Type-Options"));
            assertEquals("no-store", page.headers().get("Cache-Control"));
            String html = page.body();
            assertFalse(html.contains("<style"), html);
            assertFalse(Pattern.compile("<[^>]*\\s(style|on[a-z]+)=").matcher(html).find(), html);
            assertFalse(Pattern.compile("<script(?![^>]*\\ssrc=\"/web/_assets/)").matcher(html).find(), html);
            assertFalse(Pattern.compile("(src|href)=\"(https?:)?//").matcher(html).find(), html);
        }
    }

    @Test
    void servesPinnedAssets() {
        var js = get(shop, "/web/_assets/htmx.min.js");
        assertEquals(WebResponse.Content.JAVASCRIPT, js.content());
        assertTrue(js.body().contains("version:\"2.0.11\""));
        var consoleJs = get(shop, "/web/_assets/console.js");
        assertEquals(WebResponse.Content.JAVASCRIPT, consoleJs.content());
        assertTrue(consoleJs.body().contains("htmx:confirm"));
        assertTrue(consoleJs.body().contains("htmx:beforeSwap"));
        assertEquals(405, shop.handle("POST", "/web/_assets/console.js", null, null, false).status());
        var css = get(shop, "/web/_assets/styles.css");
        assertEquals(WebResponse.Content.CSS, css.content());
        assertTrue(css.body().startsWith("/*! tailwindcss v4.3.5 "));
        assertEquals("public, max-age=3600", css.headers().get("Cache-Control"));
        assertEquals(405, shop.handle("POST", "/web/_assets/styles.css", null, null, false).status());
    }

    /** The stylesheet is compiled by hand, so a class added to the renderer without rebuilding it would render unstyled. */
    @Test
    void stylesheetCoversEveryRenderedClass() {
        String css = get(shop, "/web/_assets/styles.css").body();
        Set<String> missing = new TreeSet<>();
        for (var page : pages()) {
            var attributes = Pattern.compile("class=\"([^\"]*)\"").matcher(page.body());
            while (attributes.find()) {
                for (String name : attributes.group(1).split("\\s+")) {
                    if (!css.contains("." + name.replaceAll("([^A-Za-z0-9_-])", "\\\\$1"))) missing.add(name);
                }
            }
        }
        assertEquals(Set.of(), missing);
    }

    private WebResponse[] pages() {
        return new WebResponse[]{
                get(shop, "/web"), get(shop, "/web/items"), get(shop, "/web/items/add-item"), get(shop, "/web/reports"),
                get(writes, "/web/items/delete-item"), get(greeting, "/web/greetings"), get(shop, "/web/nope"),
                shop.failure(403, false), shop.failure(500, true),
                run(writes, "items/add-item", "in.title=Desk&in.quantity=3"), run(writes, "items/add-item", "in.quantity=x"),
                run(writes, "items/delete-item", "in.id=7"), run(shop, "reports/find-report", "in.name=none"),
                run(greeting, "greetings/find-greeting", "in.name=Ada&in.visits=0"), run(arrays, "people/find-people", "in.empty=false")};
    }

    private static WebResponse get(WebUi ui, String target) {
        return ui.handle("GET", target, null, null, false);
    }

    private static WebResponse run(WebUi ui, String action, String form) {
        return ui.handle("POST", "/web/" + action, form, FORM, true);
    }

    private static Program shop() {
        var project = new ResourceChecker();
        project.newScope().definition("resources/items/item.jgl", """
                web resource Item
                    endpoint GET "/"
                        allow public
                        let names as List of Text be ["Desk", "Lamp"]
                        let items as List of {"unit_price": Number, "in_stock": Boolean} be []
                        for each name in names
                            add {"unit_price": 5, "in_stock": name is "Desk"} to items
                        return {"items": items} with 200
                    endpoint GET "/{id}"
                        allow public
                        accepts id as Number from path
                        return {"id": id} with 200
                    endpoint POST "/"
                        allow public
                        accepts unit_price as Number from body
                        accepts in_stock as Boolean from body
                        accepts tags as List of Text from body
                        return {"unit_price": unit_price, "in_stock": in_stock, "tags": tags} with 201
                    endpoint DELETE "/{id}"
                        allow public
                        accepts id as Number from path
                        return {"id": id} with 200
                    endpoint POST "/{id}/cancel"
                        allow public
                        accepts id as Number from path
                        return {"id": id} with 200
                """);
        project.newScope().definition("resources/reports/report.jgl", """
                web resource Report
                    endpoint GET "/{name}"
                        allow public
                        accepts name as Text from path
                        if name is "none"
                            return {} with 404
                        else
                            return {"label": name} with 200
                """);
        project.newScope().definition("resources/health/health.jgl", """
                resource Health
                    endpoint GET "/"
                        allow public
                        return {"ready": true} with 200
                """);
        return project.check();
    }

    private static Program example(String name) {
        try {
            return Program.parse(Files.readString(Path.of("../docs/examples").resolve(name)));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
