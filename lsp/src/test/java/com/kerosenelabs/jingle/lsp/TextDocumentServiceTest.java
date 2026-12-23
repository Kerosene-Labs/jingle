package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kerosenelabs.jingle.lsp.TextDocumentService;
import com.kerosenelabs.jingle.lsp.Workspace;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Drive every document request against a standalone file. */
class TextDocumentServiceTest {
    private static final String TEXT = """
            resource Home
                endpoint GET "/"
                    allow public
                    return {"message": "Hello"} with 200
            """;

    private static final Workspace.Document DOC = new Workspace.Document("file:///t.jgl",
            new Workspace.Unit(null, "t.jgl"), "t.jgl", TEXT, 1);

    /**
     * Creates a {@link TextDocumentService} backed by the standalone fixture document {@link #DOC}.
     *
     * @return a configured document service instance
     * @throws IOException if building the workspace snapshot fails
     */
    private TextDocumentService service() throws IOException {
        return new TextDocumentService(DOC, new Workspace.Snapshot(DOC.unit(),
                Map.of("t.jgl", DOC), false));
    }

    /**
     * Builds a JSON params object containing a zero-based LSP {@code position}.
     *
     * @param line zero-based line index
     * @param character zero-based character offset
     * @return parsed JSON node with a {@code position} field
     * @throws Exception if JSON parsing fails
     */
    private static JsonNode position(int line, int character) throws Exception {
        return JSON.readTree("""
                {"position":{"line":$LINE,"character":$CHAR}}
                """.replace("$LINE", String.valueOf(line)).replace("$CHAR", String.valueOf(character)));
    }

    /**
     * Builds a JSON params object containing a range from {@code 0:0} to the given end position.
     *
     * @param endLine zero-based end line index
     * @param endCharacter zero-based end character offset
     * @return parsed JSON node with a {@code range} field
     * @throws Exception if JSON parsing fails
     */
    private static JsonNode range(int endLine, int endCharacter) throws Exception {
        return JSON.readTree("""
                {"range":{"start":{"line":0,"character":0},"end":{"line":$LINE,"character":$CHAR}}}
                """.replace("$LINE", String.valueOf(endLine)).replace("$CHAR", String.valueOf(endCharacter)));
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Verifies {@link TextDocumentService#capabilities()} advertises the full set of 18 supported LSP capabilities. */
    @Test
    void advertisesEveryCapability() {
        var capabilities = TextDocumentService.capabilities();
        assertEquals(true, capabilities.get("hoverProvider"));
        assertTrue(capabilities.size() >= 14);
        assertEquals(18, capabilities.size());
    }

    /**
     * Verifies semantic tokens, completion, document symbols, code lenses, folding ranges, document links, formatting, range formatting, and inlay hints all respond.
     *
     * @throws Exception if any document request fails
     */
    @Test
    void answersEveryDocumentRequest() throws Exception {
        var service = service();
        assertNotNull(service.request("textDocument/semanticTokens/full", JSON.readTree("{}")));
        assertNotNull(service.request("textDocument/completion", position(0, 0)));
        assertNotNull(service.request("textDocument/documentSymbol", JSON.readTree("{}")));
        assertNotNull(service.request("textDocument/codeLens", JSON.readTree("{}")));
        assertNotNull(service.request("textDocument/foldingRange", JSON.readTree("{}")));
        assertNotNull(service.request("textDocument/documentLink", JSON.readTree("{}")));
        assertNotNull(service.request("textDocument/formatting", JSON.readTree("{}")));
        assertNotNull(service.request("textDocument/rangeFormatting", range(1, 4)));
        assertNotNull(service.request("textDocument/inlayHint", range(3, 0)));
    }

    /**
     * Verifies unsupported LSP document methods throw {@link UnsupportedOperationException}.
     *
     * @throws Exception if constructing the service fails
     */
    @Test
    void rejectsUnknownMethods() throws Exception {
        var service = service();
        var failed = assertThrows(UnsupportedOperationException.class,
                () -> service.request("textDocument/unknown", JSON.readTree("{}")));
        assertNotNull(failed);
    }

    /**
     * Verifies hover, definition, references, prepareRename, rename validation, and prepareCallHierarchy respond on a valid position.
     *
     * @throws Exception if any document request fails
     */
    @Test
    void hoversDefinitionsAndRenames() throws Exception {
        var service = service();
        assertNotNull(service.request("textDocument/hover", position(1, 18)));
        assertNotNull(service.request("textDocument/definition", position(1, 18)));
        assertNotNull(service.request("textDocument/references",
                JSON.readTree("{\"position\":{\"line\":1,\"character\":18},\"context\":{\"includeDeclaration\":true}}")));
        service.request("textDocument/prepareRename", position(1, 18));
        assertThrows(IllegalArgumentException.class, () -> service.request("textDocument/rename",
                JSON.readTree("{\"position\":{\"line\":1,\"character\":18},\"newName\":\"Away\"}")));
        assertNotNull(service.request("textDocument/prepareCallHierarchy", position(1, 18)));
    }

    /**
     * Verifies outgoing and incoming call hierarchy requests accept an item returned by {@code prepareCallHierarchy}.
     *
     * @throws Exception if any call hierarchy request fails
     */
    @Test
    void followsTheCallHierarchy() throws Exception {
        var service = service();
        var prepared = service.request("textDocument/prepareCallHierarchy", position(1, 18));
        var item = JSON.valueToTree(prepared).get(0);
        assertNotNull(service.request("callHierarchy/outgoingCalls",
                JSON.readTree("{\"item\":" + JSON.writeValueAsString(item) + "}")));
        assertNotNull(service.request("callHierarchy/incomingCalls",
                JSON.readTree("{\"item\":" + JSON.writeValueAsString(item) + "}")));
    }

    /**
     * Verifies signature help and code action requests execute against the standalone fixture without error.
     *
     * @throws Exception if either request fails
     */
    @Test
    void answersSignatureHelpAndQuickFixes() throws Exception {
        var service = service();
        service.request("textDocument/signatureHelp", position(2, 12));
        assertNotNull(service.request("textDocument/codeAction", range(1, 0)));
    }

    /**
     * Verifies {@code textDocument/documentLink} omits traversal and symlink import targets while keeping in-project files.
     *
     * @param dir temporary directory containing the project and external target file
     * @throws Exception if fixture setup or request handling fails
     */
    @Test
    void documentLinksRefuseTraversalAndSymlinks(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var project = dir.resolve("app");
        var resDir = java.nio.file.Files.createDirectories(project.resolve("resources/items"));
        var typesDir = java.nio.file.Files.createDirectories(project.resolve("types"));
        var safeType = typesDir.resolve("status.jgl");
        java.nio.file.Files.writeString(safeType, "type Status\n    has ok as Boolean\n");
        var outside = dir.resolve("outside.jgl");
        java.nio.file.Files.writeString(outside, "type Secret\n    has s as Text\n");
        java.nio.file.Files.createSymbolicLink(typesDir.resolve("linked.jgl"), outside);

        String itemText = """
                import Status from "types/status"
                import Secret from "../outside"
                import Linked from "types/linked"

                resource Item
                    endpoint GET "/" returns Status
                        allow public
                        return {"ok": true} with 200
                """;
        var itemPath = resDir.resolve("item.jgl");
        java.nio.file.Files.writeString(itemPath, itemText);
        var unit = new Workspace.Unit(project, "resources/items/item.jgl");
        var doc = new Workspace.Document(itemPath.toUri().toString(), unit, "resources/items/item.jgl", itemText, 1);
        var svc = new TextDocumentService(doc, new Workspace.Snapshot(unit, Map.of("resources/items/item.jgl", doc), false));
        var links = JSON.valueToTree(svc.request("textDocument/documentLink", JSON.readTree("{}")));
        assertEquals(1, links.size());
        assertEquals(safeType.toAbsolutePath().normalize().toUri().toString(), links.get(0).path("target").asText());
    }
}
