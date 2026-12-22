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
    static final int INDENT_WIDTH = 4;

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

    static final Scanner SCANNER = new Scanner(LEXER_RULES);
    static final IndentationLayout LAYOUT = new IndentationLayout(LAYOUT_CONFIG);

    private JingleGrammar() {}
}
