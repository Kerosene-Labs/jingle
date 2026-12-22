package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.syntax.TokenKind;

import java.util.List;

/**
 * Compatibility facade delegating lexical scanning to {@link JingleGrammar#SCANNER} in {@code jingle-syntax}.
 * Tolerant of unfinished source so the editor and interpreter share one tokenization.
 */
public final class Lexer {
    public enum Kind { KEYWORD, TYPE, BOOLEAN, INTEGER, STRING, NAME, SYMBOL, COMMENT, INVALID, NEWLINE, INDENT, DEDENT, EOF }

    /** Positions are zero-based UTF-16 code units. Tokens never cross a line. */
    public record Token(Kind kind, String text, int line, int column, String file) {
        public Token(Kind kind, String text, int line, int column) {
            this(kind, text, line, column, null);
        }

        String location() {
            return (file == null ? "" : file + ":") + (line + 1) + ":" + (column + 1);
        }
    }

    private Lexer() {}

    public static List<Token> scan(String source) {
        return scan(source, null);
    }

    public static List<Token> scan(String source, String file) {
        return JingleGrammar.SCANNER.tokenize(source, file).stream().map(Lexer::fromSyntax).toList();
    }

    static Kind wordKind(String word) {
        return mapKind(JingleGrammar.SCANNER.classifyWord(word));
    }

    static Token fromSyntax(com.kerosenelabs.jingle.syntax.Token token) {
        return new Token(mapKind(token.kind()), token.text(), token.line(), token.column(), token.file());
    }

    static com.kerosenelabs.jingle.syntax.Token toSyntax(Token token) {
        return new com.kerosenelabs.jingle.syntax.Token(mapSyntaxKind(token.kind()), token.text(),
                token.line(), token.column(), token.file());
    }

    private static Kind mapKind(TokenKind kind) {
        return Kind.valueOf(kind.name());
    }

    private static TokenKind mapSyntaxKind(Kind kind) {
        return TokenKind.valueOf(kind.name());
    }
}
