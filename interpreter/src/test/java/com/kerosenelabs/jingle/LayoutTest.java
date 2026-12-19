package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class LayoutTest {
    private static String shape(String source) {
        return Layout.of(source, "x.jgl").stream().filter(t -> t.kind() != Kind.EOF)
                .map(t -> switch (t.kind()) {
                    case INDENT -> ">";
                    case DEDENT -> "<";
                    case NEWLINE -> ";";
                    default -> t.text();
                }).collect(Collectors.joining(" "));
    }

    @Test void marksNestedBlocksAndClosesThemAtEndOfFile() {
        assertEquals("if a ; > return b ; < else ; > return c ; <", shape("if a\n    return b\nelse\n    return c"));
    }

    @Test void marksImportJavaAsOpeningABlock() {
        assertEquals("import java Foo ; > x ; <", shape("import java Foo\n    x"));
    }

    @Test void ignoresBlankAndCommentLinesAtAnyDepth() {
        assertEquals("if a ; ; ; > return b ; ; <", shape("if a\n\t\n  # note\n    return b\n \t"));
    }

    @ParameterizedTest @ValueSource(strings = {"\n", "\r\n", "\r"})
    void acceptsEveryLineEnding(String line) {
        assertEquals("if a ; > return b ; <", shape("if a" + line + "    return b" + line));
    }

    @Test void placesDedentsAtTheNextToken() {
        var dedent = Layout.of("if a\n    return b\n\nelse\n    return c", "x.jgl").stream()
                .filter(t -> t.kind() == Kind.DEDENT).findFirst().orElseThrow();
        assertEquals(List.of(3, 0), List.of(dedent.line(), dedent.column()));
    }

    @ParameterizedTest @CsvSource({"'', 1, 12", "'\\n', 2, 0", "'\\n    ', 2, 4"})
    void placesDedentsAfterTheLastLineAtEndOfFile(String tail, int line, int column) {
        var tokens = Layout.of("if a\n    return b" + tail.replace("\\n", "\n"), "x.jgl");
        var dedent = tokens.get(tokens.size() - 2);
        assertEquals(new Lexer.Token(Kind.DEDENT, "", line + 1, 0, "x.jgl"), dedent);
        assertEquals(new Lexer.Token(Kind.EOF, "", line, column, "x.jgl"), tokens.getLast());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            'if a\\n      return b' | 2 | 1 | 6 | Expected 4 spaces before this statement, found 6.
            'if a\\n        return b' | 2 | 1 | 8 | Expected 4 spaces before this statement, found 8.
            'if a\\nreturn b' | 2 | 1 | 0 | Expected 4 spaces before this statement, found 0. The line above needs an indented body.
            'if a\\n\\n# note\\nreturn b' | 4 | 1 | 0 | Expected 4 spaces before this statement, found 0. The line above needs an indented body.
            'if a\\n    if b\\n    return c' | 3 | 1 | 4 | Expected 8 spaces before this statement, found 4. The line above needs an indented body.
            'if a\\n    if b\\n  return c' | 3 | 1 | 2 | Expected 8 spaces before this statement, found 2. The line above needs an indented body.
            'if a\\n  return b' | 2 | 1 | 2 | Expected 4 spaces before this statement, found 2.
            'if a\\n    if b\\n      return c' | 3 | 1 | 6 | Expected 8 spaces before this statement, found 6.
            'let a\\n    let b' | 2 | 1 | 4 | Expected 0 spaces before this statement, found 4.
            '  let a' | 1 | 1 | 2 | Expected 0 spaces before this statement, found 2.
            'if a\\n\\treturn b' | 2 | 1 | 1 | Use spaces for indentation, not tabs.
            'if a\n    if b\n        let c\n      let d' | 4 | 1 | 6 | Expected 8 spaces before this statement, found 6.
            'if a' | 1 | 5 | 0 | Add a body indented 4 spaces under this line.
            'if a\\n' | 1 | 5 | 0 | Add a body indented 4 spaces under this line.
            'if a\\n\\n  # note\\n' | 1 | 5 | 0 | Add a body indented 4 spaces under this line.
            'if a # note' | 1 | 5 | 0 | Add a body indented 4 spaces under this line.
            'web resource Thing\\n    endpoint GET "/"\\n' | 2 | 21 | 0 | Add a body indented 4 spaces under this line.
            """)
    void rejects(String source, int line, int column, int length, String message) {
        var error = assertThrows(SourceError.class, () -> Layout.of(source.replace("\\n", "\n").replace("\\t", "\t"),
                "x.jgl"));
        assertEquals(new SourceError.Diagnostic("JGL003", line, column, length, message), error.diagnostic());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            'if a\\n    return b\\nend' | 3 | 1
            'if a\\nend' | 2 | 1
            'if a\\n    end' | 2 | 5
            'if a\\n    return b\\n    end' | 3 | 5
            'if a\\n    return b\\n        end' | 3 | 9
            'if a\\n    return b\\n  end\\nend' | 3 | 3
            'if a\\n    if b\\n        return c\\n   end # why\\nend' | 4 | 4
            'end' | 1 | 1
            'let a\\nend b' | 2 | 1
            """)
    void reportsTheFirstLineThatStartsWithEnd(String source, int line, int column) {
        var error = assertThrows(SourceError.class, () -> Layout.of(source.replace("\\n", "\n"), "x.jgl"));
        assertEquals(new SourceError.Diagnostic("JGL001", line, column, 3,
                "Remove 'end'. Indentation already closes this block."), error.diagnostic());
    }

    @Test void allowsEndLaterInALine() {
        assertEquals("let end be end ; ending ;", shape("let end be end\nending"));
    }
}
