package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.syntax.IndentationLayout;
import com.kerosenelabs.jingle.syntax.LayoutConfig;
import com.kerosenelabs.jingle.syntax.LexerRules;
import com.kerosenelabs.jingle.syntax.Scanner;

import java.util.Set;

/**
 * Jingle-specific configuration supplied to the language-agnostic {@code jingle-syntax} toolkit.
 */
final class JingleGrammar {
    /** Number of leading space characters representing one indentation level. */
    static final int INDENT_WIDTH = 4;

    /** Keyword and built-in type vocabulary passed to {@link Scanner}. */
    static final LexerRules LEXER_RULES = LexerRules.of(
            Set.of(
                    "persistent", "resource", "type", "has", "function", "returns",
                    "import", "java", "fails", "on", "match", "success", "failure", "present", "absent",
                    "endpoint", "GET", "POST", "PUT", "PATCH", "DELETE", "allow", "public", "web",
                    "accepts", "as", "from", "path", "query", "body", "let", "be", "if", "else", "is",
                    "for", "each", "in", "add", "to", "of", "not", "and", "or", "less", "greater", "than",
                    "plus", "minus", "times", "divided", "by", "return", "with"
            ),
            Set.of("Text", "Number", "Boolean", "List", "Email", "URL", "Timestamp", "Decimal")
    );

    /** Indentation layout rules including block openers, {@code import java} handling, and {@code end} diagnostics. */
    static final LayoutConfig LAYOUT_CONFIG = new LayoutConfig(
            INDENT_WIDTH,
            Set.of(
                    "persistent", "web", "resource", "type", "choice", "access",
                    "function", "endpoint", "for", "if", "else", "match", "on", "every", "schedule"
            ),
            (first, second) -> first.isText("import") && second.isText("java"),
            "end",
            "Remove 'end'. Indentation already closes this block.",
            "JGL001",
            "JGL003"
    );

    /** Shared stateless lexical scanner configured with {@link #LEXER_RULES}. */
    static final Scanner SCANNER = new Scanner(LEXER_RULES);
    /** Shared indentation layout pass configured with {@link #LAYOUT_CONFIG}. */
    static final IndentationLayout LAYOUT = new IndentationLayout(LAYOUT_CONFIG);

    /** Prevents instantiation of this grammar configuration holder. */
    private JingleGrammar() {}
}
