package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Program;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import com.kerosenelabs.jingle.ui.Console;
import com.kerosenelabs.jingle.ui.HtmlRenderer;
import com.kerosenelabs.jingle.Inspection;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Render every console page from a catalog-style project. */
class HtmlRendererTest {

    /**
     * Loads and parses the store example item resource as a {@link Program}.
     *
     * @return parsed store example program
     * @throws IOException if reading the example file fails
     */
    private static Program shop() throws IOException {
        var file = java.nio.file.Files.readString(java.nio.file.Path.of("../docs/examples/store/resources/items/item.jgl"));
        return Program.parse(file);
    }

    /**
     * Builds a {@link Console} view for the store example program.
     *
     * @return console metadata for {@link #shop()}
     * @throws IOException if loading the store example fails
     */
    private static Console console() throws IOException {
        return Console.of(Inspection.of(shop()), "Corner shop");
    }

    /**
     * Verifies the rendered home page includes a document title and navigation links.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void rendersTheHomePage() throws Exception {
        var renderer = new HtmlRenderer(console());
        var home = renderer.home();
        assertTrue(home.contains("<title>"));
        assertTrue(home.contains("href="));
    }

    /**
     * Verifies action wrapper pages include supplied panel HTML and evaluated endpoint outcomes render content markup.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void rendersActionAndContentPages() throws Exception {
        var renderer = new HtmlRenderer(console());
        renderer.setHasAudit(true);
        var section = console().sections().getFirst();
        var action = section.first();
        var page = renderer.action(section, action, "Panel text");
        assertTrue(page.contains("Panel text"));
        var outcome = shop().evaluate("/api/items");
        var content = renderer.content(outcome, action);
        assertTrue(content.contains("</"));
    }

    /**
     * Verifies form, message, and login templates render expected HTML markup and supplied text.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void rendersFormsMessagesAndLogin() throws Exception {
        var renderer = new HtmlRenderer(console());
        var section = console().sections().getFirst();
        var action = section.first();
        var form = renderer.form(section, action, Map.of("in.title", "Desk"), Map.of(), "Created");
        assertTrue(form.contains("</form>"));
        assertTrue(renderer.message("Not found", "No page here.").contains("No page here."));
        assertTrue(renderer.login("Sign in failed").contains("Sign in failed"));
    }

    /**
     * Verifies collection pages, populated HTML tables, and empty missing-outcome tables render cleanly.
     *
     * @throws Exception if loading the example project fails
     */
    @Test
    void rendersCollectionsAndTables() throws Exception {
        var renderer = new HtmlRenderer(console());
        var section = console().sections().getFirst();
        var page = renderer.collection(section, "<tr><td>Desk</td></tr>", section.first(),
                List.of(Map.of("href", "items/create-item", "label", "Create an item")));
        assertTrue(page.contains("Create an item"));
        var listed = Program.parse("""
                web resource Item
                    endpoint GET "/"
                        allow public
                        let items as List of {"title": Text} be [{"title": "Desk"}, {"title": "Lamp"}]
                        return {"items": items} with 200
                """);
        var outcome = listed.evaluate("/api/items");
        var table = renderer.collectionTable(section, outcome, false);
        assertTrue(table.contains("<td>"));
        var missing = shop().evaluate("/api/missing");
        var empty = renderer.collectionTable(section, missing, true);
        assertTrue(!empty.contains("<tr>"));
    }
}
