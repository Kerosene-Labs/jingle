package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests resolution, canonical spelling, validation errors, and generated import lines
 * in {@link ImportPath}.
 */
final class ImportPathTest {
    /** Sample importing file path used as the resolution anchor. */
    private static final String REPORT = "resources/reports/report.jgl";

    /**
     * Constructs a synthetic quoted string token on line 0 at column 18 of {@link #REPORT}.
     *
     * @param text raw import path without surrounding quotes
     * @return string literal token for {@link ImportPath#resolve}
     */
    private static Token path(String text) {
        return new Token(Kind.STRING, '"' + text + '"', 0, 18, REPORT);
    }

    /**
     * Asserts that {@link ImportPath#resolve} rejects {@code text} with {@code JGL205}
     * pointing at the quoted token span in {@link #REPORT}.
     *
     * @param text invalid import path text
     * @return the thrown {@link SourceError} for further message assertions
     */
    private static SourceError rejects(String text) {
        var error = assertThrows(SourceError.class, () -> ImportPath.resolve(path(text), text, REPORT));
        assertEquals("JGL205", error.diagnostic().code());
        assertEquals(REPORT, error.file());
        assertEquals(19, error.diagnostic().column());
        assertEquals(text.length() + 2, error.diagnostic().length());
        return error;
    }

    /**
     * Verifies round-trip resolution and spelling for both relative ({@code ./}) and
     * project-root import paths.
     *
     * @param text   import path spelling inside source code
     * @param target resolved project-relative {@code .jgl} file path
     */
    @ParameterizedTest
    @CsvSource({"./lib/labels, resources/reports/lib/labels.jgl", "types/status, types/status.jgl",
            "resources/orders/types/total, resources/orders/types/total.jgl"})
    void resolvesBothForms(String text, String target) {
        assertEquals(target, ImportPath.resolve(path(text), text, REPORT));
        assertEquals(text, ImportPath.spelling(REPORT, target));
    }

    /**
     * Verifies that a project-root path pointing beneath the importing file's directory
     * is rejected with a hint suggesting the {@code ./} relative form.
     */
    @Test
    void givesTheRelativeFormForAProjectPathBelowTheFile() {
        assertTrue(rejects("resources/reports/lib/labels").getMessage().contains("\"./lib/labels\""));
    }

    /**
     * Verifies rejection of parent traversal, leading slashes, backslashes, duplicate or
     * trailing slashes, explicit {@code .jgl} extensions, and empty/dot segments.
     *
     * @param text invalid import path to reject
     */
    @ParameterizedTest
    @ValueSource(strings = {"../orders/order", "/types/status", "types\\status", "types//status", "types/./status",
            "./lib/labels.jgl", "./", "", ".", "./../orders/order", "types/status/"})
    void rejectsOtherPaths(String text) {
        rejects(text);
    }

    /**
     * Verifies that targets outside the importing directory (including sibling directories
     * that only share a name prefix) are spelled from the project root.
     */
    @Test
    void spellsPathsOutsideTheDirectoryFromTheProjectRoot() {
        assertEquals("resources/reports/service",
                ImportPath.spelling("resources/reports/lib/labels.jgl", "resources/reports/service.jgl"));
        assertEquals("./c", ImportPath.spelling("a.jgl", "c.jgl"));
        // A directory that only shares a prefix is not below the importing file.
        assertEquals("resources/reports_old/types/a",
                ImportPath.spelling(REPORT, "resources/reports_old/types/a.jgl"));
    }

    /**
     * Verifies that source names lacking a {@code .jgl} extension are preserved intact
     * when formatted as relative import spellings.
     */
    @Test
    void keepsNamesWithoutTheExtensionWhole() {
        assertEquals("./a", ImportPath.spelling("b", "a"));
        assertEquals("./values", ImportPath.spelling("b", "values"));
    }

    /**
     * Verifies that {@link ImportPath#line} emits an {@code import} statement only for
     * project-reachable {@code .jgl} declaration paths and returns {@code null} otherwise.
     */
    @Test
    void writesOnlyLinesThatResolveToTheDeclaration() {
        assertEquals("import label from \"./lib/labels\"",
                ImportPath.line(REPORT, new Token(Kind.NAME, "label", 0, 9, "resources/reports/lib/labels.jgl")));
        for (String file : List.of("values", "/tmp/values.jgl", "file:///tmp/values.jgl", "../values.jgl")) {
            assertNull(ImportPath.line(REPORT, new Token(Kind.NAME, "label", 0, 9, file)), file);
        }
    }
}
