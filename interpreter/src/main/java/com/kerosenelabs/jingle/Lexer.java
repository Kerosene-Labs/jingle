package com.kerosenelabs.jingle;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Tolerant of unfinished source so the editor and interpreter share one tokenization. */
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

    private static final Set<String> KEYWORDS = Set.of("persistent", "resource", "type", "has", "function", "returns",
            "import", "java", "fails", "on", "match", "success", "failure", "present", "absent",
            "endpoint", "GET", "POST", "PUT", "PATCH", "DELETE", "allow", "public", "web",
            "accepts", "as", "from", "path", "query", "body", "let", "be", "if", "else", "is",
            "for", "each", "in", "add", "to", "of", "not", "and", "or", "less", "greater", "than",
            "plus", "minus", "times", "divided", "by", "return", "with");

    private Lexer() {}

    public static List<Token> scan(String source) {
        return scan(source, null);
    }

    public static List<Token> scan(String source, String file) {
        List<Token> tokens = new ArrayList<>();
        int line = 0;
        int startOfLine = 0;
        int offset = 0;
        while (offset < source.length()) {
            int start = offset;
            char c = source.charAt(offset++);
            Kind kind;
            if (c == '\n' || c == '\r') {
                tokens.add(new Token(Kind.NEWLINE, "", line++, start - startOfLine, file));
                if (c == '\r' && offset < source.length() && source.charAt(offset) == '\n') {
                    offset++;
                }
                startOfLine = offset;
                continue;
            } else if (c == ' ' || c == '\t') {
                continue;
            } else if (c == '#') {
                kind = Kind.COMMENT;
                while (offset < source.length() && !newline(source.charAt(offset))) {
                    offset++;
                }
            } else if (c == '"') {
                kind = Kind.STRING;
                while (offset < source.length() && !newline(source.charAt(offset))) {
                    char next = source.charAt(offset++);
                    if (next == '"') {
                        break;
                    }
                    if (next == '\\' && offset < source.length() && !newline(source.charAt(offset))) {
                        offset++;
                    }
                }
            } else if (letter(c)) {
                while (offset < source.length() && namePart(source.charAt(offset))) {
                    offset++;
                }
                String word = source.substring(start, offset);
                kind = wordKind(word);
            } else if (digit(c) || c == '-' && offset < source.length() && digit(source.charAt(offset))) {
                kind = Kind.INTEGER;
                while (offset < source.length() && digit(source.charAt(offset))) {
                    offset++;
                }
            } else {
                kind = "{}[]:,+()".indexOf(c) >= 0 ? Kind.SYMBOL : Kind.INVALID;
            }
            tokens.add(new Token(kind, source.substring(start, offset), line, start - startOfLine, file));
        }
        tokens.add(new Token(Kind.EOF, "", line, offset - startOfLine, file));
        return List.copyOf(tokens);
    }

    static Kind wordKind(String word) {
        return switch (word) {
            case "Text", "Number", "Boolean", "List", "Email", "URL", "Timestamp", "Decimal" -> Kind.TYPE;
            case "true", "false" -> Kind.BOOLEAN;
            default -> KEYWORDS.contains(word) ? Kind.KEYWORD : Kind.NAME;
        };
    }

    private static boolean newline(char c) {
        return c == '\n' || c == '\r';
    }

    private static boolean letter(char c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean namePart(char c) {
        return letter(c) || digit(c) || c == '_';
    }
}
