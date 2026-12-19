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
    private static final String XSS = "<script>alert(1)</script>";
    private final WebUi writes = new WebUi(example("writes.jgl"));
    private final WebUi greeting = new WebUi(example("greeting.jgl"));
    private final WebUi shop = new WebUi(shop());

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
    void pagesListRoutesTypesAndResources() {
        for (String target : new String[]{"/web", "/web/", "/web?tab=1"}) {
            var page = get(shop, target);
            assertEquals(200, page.status());
            assertTrue(page.body().contains("/api/items/{title}"), page.body());
            assertTrue(page.body().contains("href=\"/web/resources/Item\""), page.body());
            assertTrue(page.body().contains("href=\"/web/types/ItemView\""), page.body());
        }
        assertTrue(get(shop, "/web/resources/Item").body().contains("/api/items/{title}"));
        assertTrue(get(shop, "/web/types/ItemView").body().contains("Returned By"));
        String route = get(shop, "/web/routes/0").body();
        assertTrue(route.contains("hx-post=\"/web/routes/0/run\""), route);
        assertTrue(route.contains("name=\"path.title\""), route);
    }

    @Test
    void unknownPagesAre404AndWrongMethodsNameTheAllowedOne() {
        for (String target : new String[]{"/web/nope", "/web/routes/99", "/web/routes/-1", "/web/routes/99999999999",
                "/web/resources/Nope", "/web/types/Nope", "/web/_assets/nope.js", "/web/routes/0/run/more"}) {
            assertEquals(404, get(shop, target).status(), target);
        }
        assertEquals(400, get(shop, "/web/types/%zz").status());
        var post = shop.handle("POST", "/web", null, null, false);
        assertEquals(405, post.status());
        assertEquals("GET", post.headers().get("Allow"));
        var run = get(shop, "/web/routes/0/run");
        assertEquals(405, run.status());
        assertEquals("POST", run.headers().get("Allow"));
    }

    @Test
    void writesSendTypedBodyFieldsAndShowTheApiStatus() {
        var created = run(writes, 0, "body.title=Caf%C3%A9+table&body.quantity=3");
        assertEquals(201, created.status(), created.body());
        assertTrue(created.body().contains("HTTP 201") && created.body().contains("Café table"), created.body());

        assertEquals(200, run(writes, 1, "path.id=7&body.title=Desk&body.active=false").status());
        assertEquals(200, run(writes, 2, "path.id=7&body.active=true").status());

        // A 204 cannot carry the HTML report, so the page is a 200 that displays the API status.
        var deleted = run(writes, 3, "path.id=7");
        assertEquals(200, deleted.status());
        assertTrue(deleted.body().contains("HTTP 204"), deleted.body());
    }

    @Test
    void formsUseAControlForEachScalarType() {
        String put = get(writes, "/web/routes/1").body();
        assertTrue(put.contains("name=\"path.id\" type=\"number\""), put);
        assertTrue(put.contains("name=\"body.title\" type=\"text\""), put);
        assertTrue(Pattern.compile("<select id=\"[^\"]*\" name=\"body.active\"").matcher(put).find(), put);
        assertTrue(put.contains(">Integer<") && !put.contains("INTEGER"), put);
    }

    @Test
    void rawJsonReplacesTypedFields() {
        var created = run(writes, 0, "body.title=ignored&__raw_json=%7B%22title%22%3A%22Raw%22%2C%22quantity%22%3A1%7D");
        assertEquals(201, created.status(), created.body());
        assertTrue(created.body().contains("Raw") && !created.body().contains("ignored"), created.body());
        assertEquals(400, run(writes, 0, "__raw_json=%7Bnope").status());
    }

    @Test
    void invalidInputIsReportedWithoutEvaluating() {
        assertEquals(400, run(writes, 0, "body.title=Desk&body.quantity=three").status());
        assertEquals(400, run(writes, 0, "body.title=Desk&body.quantity=99999999999999999999").status());
        assertEquals(400, run(writes, 2, "path.id=7&body.active=maybe").status());
        assertEquals(400, run(writes, 3, "path.id=").status());
        assertEquals(400, run(writes, 3, "path.id=..").status());
        assertEquals(400, run(writes, 3, "").status());
        assertEquals(400, run(writes, 3, "path.id=%zz").status());
        assertEquals(400, run(writes, 3, "path.id=%FF").status());
        assertEquals(415, writes.handle("POST", "/web/routes/0/run", "{}", "application/json", true).status());
        assertEquals(413, run(writes, 0, "body.title=" + "a".repeat(FormDecoder.MAX_BYTES)).status());

        // Missing fields reach the interpreter, which names the input.
        var missing = run(writes, 0, "body.title=Desk");
        assertEquals(400, missing.status());
        assertTrue(missing.body().contains("missing_input") && missing.body().contains("quantity"), missing.body());
    }

    @Test
    void pathAndQueryValuesAreEncodedOnce() {
        int hello = routeIndex(greeting, "/api/hello/{name}");
        var slash = run(greeting, hello, "path.name=a%2Fb%3Fc&query.visits=2");
        assertTrue(slash.body().contains("/api/hello/a%2Fb%3Fc?visits=2"), slash.body());
        var plus = run(greeting, hello, "path.name=a%2Bb+c&query.visits=2");
        assertEquals(200, plus.status(), plus.body());
        assertTrue(plus.body().contains("Hello, a+b c"), plus.body());
        var twice = run(greeting, hello, "path.name=Ada&query.visits=1&query.visits=2");
        assertEquals(400, twice.status());
        assertTrue(twice.body().contains("duplicate_query"), twice.body());
    }

    @Test
    void escapesInputInFragmentsAndFullPages() {
        String form = "path.title=%3Cscript%3Ealert(1)%3C%2Fscript%3E";
        for (boolean hx : new boolean[]{true, false}) {
            var response = shop.handle("POST", "/web/routes/0/run", form, FORM, hx);
            assertEquals(!hx, response.body().startsWith("<!doctype html>"));
            assertFalse(response.body().contains(XSS), response.body());
        }
        // A name without a slash reaches the response body instead of failing to match.
        var echoed = run(shop, 0, "path.title=%3Cimg+src%3Dx%3E");
        assertEquals(200, echoed.status(), echoed.body());
        assertTrue(echoed.body().contains("&lt;img src=x&gt;") && !echoed.body().contains("<img"), echoed.body());
        assertFalse(get(shop, "/web/resources/%3Cscript%3E").body().contains("<script>"));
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
        // Markers that Tailwind reads from other selectors and never emits on their own.
        missing.removeAll(Set.of("dark", "group"));
        assertEquals(Set.of(), missing);
    }

    private WebResponse[] pages() {
        int hello = routeIndex(greeting, "/api/hello/{name}");
        return new WebResponse[]{
                get(shop, "/web"), get(writes, "/web"), get(shop, "/web/resources/Item"), get(shop, "/web/types/ItemView"),
                get(shop, "/web/routes/0"), get(writes, "/web/routes/0"), get(writes, "/web/routes/1"),
                get(greeting, "/web/routes/" + hello), get(shop, "/web/nope"),
                run(writes, 0, "body.title=Desk&body.quantity=3"), run(writes, 1, "path.id=7&body.title=Desk&body.active=true"),
                run(writes, 0, "body.title=Desk"), run(writes, 0, "body.quantity=x"), run(writes, 3, "path.id=7")};
    }

    private static int routeIndex(WebUi ui, String path) {
        for (int index = 0; ; index++) {
            var page = get(ui, "/web/routes/" + index);
            assertEquals(200, page.status(), "No route for " + path);
            if (page.body().contains("<title>GET " + path)) return index;
        }
    }

    private static WebResponse get(WebUi ui, String target) {
        return ui.handle("GET", target, null, null, false);
    }

    private static WebResponse run(WebUi ui, int index, String form) {
        return ui.handle("POST", "/web/routes/" + index + "/run", form, FORM, true);
    }

    private static Program shop() {
        var project = new ResourceChecker();
        var items = project.newScope();
        project.type("resources/items/types/item_view.jgl", """
                type ItemView
                    has title as Text
                end
                """);
        items.definition("resources/items/item.jgl", """
                resource Item
                    endpoint GET "/{title}" returns ItemView
                        allow public
                        accepts title as Text from path
                        return {"title": title} with 200
                    end
                end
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
