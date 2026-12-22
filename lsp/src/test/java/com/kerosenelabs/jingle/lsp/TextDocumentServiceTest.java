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

    private TextDocumentService service() throws IOException {
        return new TextDocumentService(DOC, new Workspace.Snapshot(DOC.unit(),
                Map.of("t.jgl", DOC), false));
    }

    private static JsonNode position(int line, int character) throws Exception {
        return JSON.readTree("""
                {"position":{"line":$LINE,"character":$CHAR}}
                """.replace("$LINE", String.valueOf(line)).replace("$CHAR", String.valueOf(character)));
    }

    private static JsonNode range(int endLine, int endCharacter) throws Exception {
        return JSON.readTree("""
                {"range":{"start":{"line":0,"character":0},"end":{"line":$LINE,"character":$CHAR}}}
                """.replace("$LINE", String.valueOf(endLine)).replace("$CHAR", String.valueOf(endCharacter)));
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void advertisesEveryCapability() {
        var capabilities = TextDocumentService.capabilities();
        assertEquals(true, capabilities.get("hoverProvider"));
        assertTrue(capabilities.size() >= 14);
        assertEquals(18, capabilities.size());
    }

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

    @Test
    void rejectsUnknownMethods() throws Exception {
        var service = service();
        var failed = assertThrows(UnsupportedOperationException.class,
                () -> service.request("textDocument/unknown", JSON.readTree("{}")));
        assertNotNull(failed);
    }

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

    @Test
    void answersSignatureHelpAndQuickFixes() throws Exception {
        var service = service();
        service.request("textDocument/signatureHelp", position(2, 12));
        assertNotNull(service.request("textDocument/codeAction", range(1, 0)));
    }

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
