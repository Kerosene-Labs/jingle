package com.kerosenelabs.jingle.lsp;

import com.kerosenelabs.jingle.analysis.Rename;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ImportEditsTest {
    private static final String LINE = "import label from \"./lib/labels\"";

    /** Sources are written with \n and checked with the given line ending. */
    private static void edits(String eol, String before, String after, Function<ImportEdits, Rename.Edit> edit) {
        String text = before.replace("\n", eol);
        var change = edit.apply(new ImportEdits("a.jgl", text));
        assertEquals(after.replace("\n", eol), Rename.apply(text, List.of(change)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void insertsAfterTheLastImportOrBeforeTheFirstDeclaration(String eol) {
        String other = "import Status from \"types/status\"";
        String[][] cases = {
                {"let a as Text be label", LINE + "\n\nlet a as Text be label"},
                {"\n\nlet a as Text be label\n", "\n\n" + LINE + "\n\nlet a as Text be label\n"},
                {other + "\n\nresource A", other + "\n" + LINE + "\n\nresource A"},
                {other + " # why\n\n# note\n" + other + "\nresource A",
                        other + " # why\n\n# note\n" + other + "\n" + LINE + "\nresource A"},
                {"# About the file\n\nresource A", "# About the file\n\n" + LINE + "\n\nresource A"},
                {"# About A\n# and more\nresource A", LINE + "\n\n# About A\n# and more\nresource A"},
                {"# About the file\n\n# About A\nresource A", "# About the file\n\n" + LINE + "\n\n# About A\nresource A"},
                {"import java \"x\" as y\n    returns Text\n", LINE + "\n\nimport java \"x\" as y\n    returns Text\n"},
                {other + "\nimport java \"x\" as y\n    returns Text",
                        other + "\n" + LINE + "\nimport java \"x\" as y\n    returns Text"},
        };
        for (var test : cases) {
            if (!test[0].contains("\n") && !eol.equals("\n")) continue; // Without a line ending there is none to match.
            edits(eol, test[0], test[1], edits -> edits.insert(LINE));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void replacesTheStatementAndKeepsItsComment(String eol) {
        edits(eol, "# top\nimport  label from \"../labels\"  # why\nresource A", "# top\n" + LINE + "  # why\nresource A",
                edits -> edits.replace(1, LINE));
        edits(eol, "\nimport label from \"../labels\"", "\n" + LINE, edits -> edits.replace(1, LINE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void removesTheLineAndOneBlankLineAfterTheLastImport(String eol) {
        String other = "import Status from \"types/status\"\n";
        edits(eol, LINE + "\n\nresource A\n", "resource A\n", edits -> edits.remove(0));
        edits(eol, LINE + " # why\n  \n\nresource A", "\nresource A", edits -> edits.remove(0));
        edits(eol, LINE + "\nresource A", "resource A", edits -> edits.remove(0));
        edits(eol, "# top\n\n" + LINE + "\n\nresource A", "# top\n\nresource A", edits -> edits.remove(2));
        edits(eol, LINE + "\n\nimport java \"x\" as y\n", "import java \"x\" as y\n", edits -> edits.remove(0));
        // Another import still needs the blank line between itself and the declarations.
        edits(eol, other + LINE + "\n\nresource A", other + "\nresource A", edits -> edits.remove(1));
        edits(eol, LINE + "\n\n" + other + "resource A", "\n" + other + "resource A", edits -> edits.remove(0));
        for (String end : new String[]{"", "\n", "\n\n", "\n  "}) {
            edits(eol, "# top\n" + LINE + end, "# top\n", edits -> edits.remove(1));
        }
    }
}
