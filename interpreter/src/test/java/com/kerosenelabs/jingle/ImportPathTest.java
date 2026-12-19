package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ImportPathTest {
    private static final String REPORT = "resources/reports/report.jgl";

    private static Token path(String text) {
        return new Token(Kind.STRING, '"' + text + '"', 0, 18, REPORT);
    }

    private static SourceError rejects(String text) {
        var error = assertThrows(SourceError.class, () -> ImportPath.resolve(path(text), text, REPORT));
        assertEquals("JGL205", error.diagnostic().code());
        assertEquals(REPORT, error.file());
        assertEquals(19, error.diagnostic().column());
        assertEquals(text.length() + 2, error.diagnostic().length());
        return error;
    }

    @ParameterizedTest
    @CsvSource({"./lib/labels, resources/reports/lib/labels.jgl", "types/status, types/status.jgl",
            "resources/orders/types/total, resources/orders/types/total.jgl"})
    void resolvesBothForms(String text, String target) {
        assertEquals(target, ImportPath.resolve(path(text), text, REPORT));
        assertEquals(text, ImportPath.spelling(REPORT, target));
    }

    @Test
    void givesTheRelativeFormForAProjectPathBelowTheFile() {
        assertTrue(rejects("resources/reports/lib/labels").getMessage().contains("\"./lib/labels\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../orders/order", "/types/status", "types\\status", "types//status", "types/./status",
            "./lib/labels.jgl", "./", "", ".", "./../orders/order", "types/status/"})
    void rejectsOtherPaths(String text) {
        rejects(text);
    }

    @Test
    void spellsPathsOutsideTheDirectoryFromTheProjectRoot() {
        assertEquals("resources/reports/service",
                ImportPath.spelling("resources/reports/lib/labels.jgl", "resources/reports/service.jgl"));
        assertEquals("./c", ImportPath.spelling("a.jgl", "c.jgl"));
        // A directory that only shares a prefix is not below the importing file.
        assertEquals("resources/reports_old/types/a",
                ImportPath.spelling(REPORT, "resources/reports_old/types/a.jgl"));
    }

    @Test
    void keepsNamesWithoutTheExtensionWhole() {
        assertEquals("./a", ImportPath.spelling("b", "a"));
        assertEquals("./values", ImportPath.spelling("b", "values"));
    }

    @Test
    void writesOnlyLinesThatResolveToTheDeclaration() {
        assertEquals("import label from \"./lib/labels\"",
                ImportPath.line(REPORT, new Token(Kind.NAME, "label", 0, 9, "resources/reports/lib/labels.jgl")));
        for (String file : List.of("values", "/tmp/values.jgl", "file:///tmp/values.jgl", "../values.jgl")) {
            assertNull(ImportPath.line(REPORT, new Token(Kind.NAME, "label", 0, 9, file)), file);
        }
    }
}
