package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Tests source-snippet diagnostic formatting in both plain and ANSI-colored modes. */
class DiagnosticFormatTest {

    /** Verifies {@link Main#formatDiagnostic} renders diagnostic code, line snippet, caret pointer, and optional ANSI color codes. */
    @Test
    void formatsSourceSnippetCaretAndHintPlainAndColored() {
        SourceError error;
        try {
            Program.parse("""
                    endpoint GET "/x"
                        allow public
                        let n as Number be "oops"
                        return {"n": n} with 200
                    """);
            fail("expected SourceError");
            return;
        } catch (SourceError e) {
            error = e;
        }

        String line = "    let n as Number be \"oops\"";
        String plain = Main.formatDiagnostic(error, line, new Console(false));
        assertTrue(plain.contains("[" + error.diagnostic().code() + "]"), plain);
        assertTrue(plain.contains("3 | " + line), plain);
        assertTrue(plain.contains("^"), plain);
        assertFalse(plain.contains("\u001b["));

        String colored = Main.formatDiagnostic(error, line, new Console(true));
        assertTrue(colored.contains("\u001b[36m"), colored);
        assertTrue(colored.contains("\u001b[31m"), colored);
        assertTrue(colored.contains("^"), colored);
    }
}
