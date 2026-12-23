package com.kerosenelabs.jingle.syntax;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Tests the configurable lexer, indentation layout engine, token stream cursor, and diagnostic spans in the syntax module. */
class JingleSyntaxTest {
    private static final LexerRules RULES = LexerRules.of(
            Set.of("module", "fn", "if", "return"),
            Set.of("Str", "Int", "Bool")
    );
    private static final LayoutConfig LAYOUT_CONFIG = new LayoutConfig(
            4,
            Set.of("module", "fn", "if"),
            (first, second) -> first.isText("use") && second.isText("block"),
            "end",
            "Remove 'end'. Indentation already closes this block.",
            "SYN001",
            "SYN003"
    );

    private final Scanner scanner = new Scanner(RULES);
    private final IndentationLayout layout = new IndentationLayout(LAYOUT_CONFIG);

    /** Verifies {@link Scanner} tokenizes comments, keywords, names, strings, EOF, and word classifications from configured {@link LexerRules}. */
    @Test
    void tokenizesAnyConfiguredLanguage() {
        var source = new SourceFile("demo.dsl", """
                # comment line
                module Demo
                    fn greet
                        return "hi"
                """);
        var tokens = scanner.tokenize(source);
        assertEquals(TokenKind.COMMENT, tokens.getFirst().kind());
        assertEquals(TokenKind.EOF, tokens.getLast().kind());
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == TokenKind.KEYWORD && t.isText("module")));
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == TokenKind.NAME && t.isText("Demo")));
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == TokenKind.STRING && t.isText("\"hi\"")));
        assertEquals(TokenKind.TYPE, scanner.classifyWord("Str"));
        assertEquals(TokenKind.BOOLEAN, scanner.classifyWord("true"));
        assertEquals(TokenKind.NAME, scanner.classifyWord("other"));
    }

    /** Verifies {@link IndentationLayout} inserts indent/dedent tokens and rejects tabs, stray {@code end} tokens, and unclosed blocks with configured codes. */
    @Test
    void appliesIndentationLayoutAndEnforcesConfiguredRules() {
        var source = SourceFile.anonymous("""
                module Demo
                    fn greet
                        return "hi"
                """);
        var laidOut = layout.apply(source, scanner.tokenize(source));
        assertTrue(laidOut.stream().anyMatch(t -> t.kind() == TokenKind.INDENT));
        assertTrue(laidOut.stream().anyMatch(t -> t.kind() == TokenKind.DEDENT));

        var tabErr = assertThrows(SyntaxException.class,
                () -> layout.apply(SourceFile.anonymous("module Demo\n\tfn greet\n"),
                        scanner.tokenize("module Demo\n\tfn greet\n")));
        assertEquals("SYN003", tabErr.diagnostic().code());

        var endErr = assertThrows(SyntaxException.class,
                () -> layout.apply(SourceFile.anonymous("module Demo\n    fn greet\n        return \"x\"\nend\n"),
                        scanner.tokenize("module Demo\n    fn greet\n        return \"x\"\nend\n")));
        assertEquals("SYN001", endErr.diagnostic().code());

        var unclosed = assertThrows(SyntaxException.class,
                () -> layout.apply(SourceFile.anonymous("module Demo\n"),
                        scanner.tokenize("module Demo\n")));
        assertEquals("SYN003", unclosed.diagnostic().code());
    }

    /** Verifies multi-word block openers and {@link TokenStream} consumption helpers through block open, string reading, and close. */
    @Test
    void supportsMultiWordBlockOpenersAndTokenStreamCursor() {
        var source = SourceFile.anonymous("""
                use block
                    return "ok"
                """);
        var stream = new TokenStream(layout.apply(source, scanner.tokenize(source)));
        assertTrue(stream.take("use"));
        stream.expect("block");
        stream.endLine();
        stream.openBlock();
        assertTrue(stream.take("return"));
        assertEquals("ok", stream.consumeStringLiteral());
        stream.endLine();
        stream.closeBlock();
        assertTrue(stream.isAtEnd());
    }

    /** Verifies {@link SourceSpan#of(Token)} computes exact bounds and {@link SyntaxDiagnostic#format()} renders 1-based line and column numbers. */
    @Test
    void buildsSpansAndFormattedDiagnostics() {
        var token = new Token(TokenKind.NAME, "widget", 2, 4, "app.dsl");
        var span = SourceSpan.of(token);
        assertEquals(new SourceSpan("app.dsl", 2, 4, 2, 10), span);

        var diag = SyntaxDiagnostic.at(token, "SYN001", "Unexpected token.");
        assertEquals("[SYN001] app.dsl:3:5 Unexpected token.", diag.format());
    }
}
