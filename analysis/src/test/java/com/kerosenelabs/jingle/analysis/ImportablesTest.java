package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.analysis.Importables.Candidate;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Tests discovery, visibility, and path formatting of importable declarations. */
class ImportablesTest {
    private static final String REPORT = "resources/reports/report.jgl";
    private static final String LABELS = "resources/reports/lib/labels.jgl";

    private static final Map<String, String> PROJECT = Map.of(
            REPORT, """
                    import label from "./lib/labels"
                    web resource Report
                        let title as Text be "Reports"
                        endpoint GET "/"
                            allow public
                            let local as Text be title
                            return {"label": label(local)} with 200
                    """,
            LABELS, """
                    # function ignored returns Text
                    function label returns Text
                        accepts name as Text
                        let prefix as Text be "Report for "
                        return prefix + name
                    let suffix as Text be "!"
                    """,
            "resources/reports/lib/java.jgl", """
                    import java "java.lang.Long.toString" as digits
                        accepts value as Number
                        returns Text
                    """,
            "resources/reports/types/summary.jgl", "type Summary\n    has label as Text\n",
            "types/status.jgl", "type Status\n    has ready as Boolean\n",
            "resources/orders/order.jgl", "resource Order\n    let code as Text be \"x\"\n",
            "resources/orders/lib/secrets.jgl", "let secret as Text be \"x\"\n",
            "resources/orders/types/total.jgl", "type Total\n    has label as Text\n");

    /**
     * Overlays {@code changes} onto the shared fixture project and returns the unique import candidates visible from {@code file}.
     *
     * @param file workspace-relative path of the importing file
     * @param changes file overrides to apply on top of {@link #PROJECT}
     * @return the deduplicated set of import candidates offered to {@code file}
     */
    private static Set<Candidate> from(String file, Map<String, String> changes) {
        var texts = new HashMap<>(PROJECT);
        texts.putAll(changes);
        var found = Importables.of(texts, file);
        assertEquals(found.size(), Set.copyOf(found).size(), "No candidate repeats");
        return Set.copyOf(found);
    }

    /** Verifies functions, constants, Java imports, local types, shared types, and sibling resource types are all discovered with expected import paths. */
    @Test
    void findsEveryKindOfDeclarationAndSpellsItsPath() {
        assertEquals(Set.of(new Candidate("label", "./lib/labels"), new Candidate("suffix", "./lib/labels"),
                new Candidate("digits", "./lib/java"), new Candidate("Summary", "./types/summary"),
                new Candidate("Status", "types/status"), new Candidate("Total", "resources/orders/types/total")),
                from(REPORT, Map.of()));
    }

    /** Verifies relative vs. project-root path spelling per importing file and exclusion of names already declared locally to prevent collisions. */
    @Test
    void spellsPathsForTheImportingFileAndLeavesOutItsOwnNames() {
        assertEquals(Set.of(new Candidate("secret", "./lib/secrets"), new Candidate("Total", "./types/total"),
                new Candidate("Summary", "resources/reports/types/summary"), new Candidate("Status", "types/status")),
                from("resources/orders/order.jgl", Map.of()));
        assertEquals(Set.of(new Candidate("title", "resources/reports/report"), new Candidate("digits", "./java")),
                from(LABELS, Map.of()));
        // An own name hides the same name elsewhere, because importing it would collide.
        assertFalse(from(REPORT, Map.of(REPORT, "resource Report\n    let suffix as Text be \"?\"\n"))
                .contains(new Candidate("suffix", "./lib/labels")));
    }

    /** Verifies helper files are not offered type imports because only endpoints may reference types. */
    @Test
    void offersNoTypesToHelperFiles() {
        // Only an endpoint can name a type, so a type import in a helper file is always unused.
        assertEquals(Set.of(new Candidate("title", "./report"), new Candidate("label", "./lib/labels"),
                new Candidate("suffix", "./lib/labels"), new Candidate("digits", "./lib/java")),
                from("resources/reports/service.jgl", Map.of()));
        assertEquals(Set.of(new Candidate("title", "resources/reports/report"), new Candidate("digits", "resources/reports/lib/java"),
                new Candidate("label", "resources/reports/lib/labels"), new Candidate("suffix", "resources/reports/lib/labels")),
                from("resources/reports/lib/text/more.jgl", Map.of()));
    }

    /** Verifies candidate discovery remains resilient when either the importing file or a target helper contains incomplete syntax. */
    @Test
    void worksWhileFilesAreUnfinished() {
        var expected = from(REPORT, Map.of());
        for (String text : List.of("import la", "import label from \"", "", "import label from \"./lib/labels\"\nresource\n  \tlet")) {
            assertEquals(expected, from(REPORT, Map.of(REPORT, text)), text);
        }
        var broken = Map.of(LABELS, "function label returns\nlet\nfunction\nlet suffix as Text be \"unfinished");
        assertEquals(expected, from(REPORT, broken));
    }

    /** Verifies misplaced helpers inside another resource's {@code types/} directory remain private and are never offered for import. */
    @Test
    void neverListsAPrivateHelperOfAnotherResource() {
        // A misplaced helper in a type file isn't importable, so it stays private too.
        var found = from(REPORT, Map.of("resources/orders/types/misplaced.jgl", "let secret as Text be \"x\""));
        assertEquals(from(REPORT, Map.of()), found);
    }

    /** Verifies no import candidates are offered inside type definition files, where imports are disallowed. */
    @Test
    void offersNothingWhereImportsAreNotAllowed() {
        assertEquals(Set.of(), from("types/status.jgl", Map.of()));
        assertEquals(Set.of(), from("resources/reports/types/summary.jgl", Map.of()));
    }

    /** Verifies files with unreachable paths (such as backslash segments) are excluded from import suggestions. */
    @Test
    void leavesOutFilesThatNoPathReaches() {
        assertEquals(from(REPORT, Map.of()), from(REPORT, Map.of("resources/reports/lib/a\\b.jgl", "let odd as Text be \"x\"")));
    }
}
