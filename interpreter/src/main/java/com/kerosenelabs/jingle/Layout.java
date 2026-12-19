package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Turns four-space indentation into INDENT and DEDENT tokens so the parser only sees block markers. */
final class Layout {
    private static final int WIDTH = 4;
    private static final Set<String> OPENERS = Set.of("web", "resource", "type", "function", "endpoint",
            "for", "if", "else", "match", "on");

    private Layout() {}

    static List<Token> of(String source, String file) {
        var lines = source.split("\r\n|\r|\n", -1);
        var out = new ArrayList<Token>();
        var raw = Lexer.scan(source, file);
        int level = 0;
        boolean opens = false;
        int i = 0;
        while (i < raw.size()) {
            var first = raw.get(i);
            if (first.kind() == Kind.EOF) {
                break;
            }
            if (first.kind() == Kind.COMMENT || first.kind() == Kind.NEWLINE) {
                if (first.kind() == Kind.NEWLINE) {
                    out.add(first);
                }
                i++;
                continue;
            }
            // Lexer drops whitespace, so a line's first token sits at its indentation width.
            int found = first.column();
            var space = lines[first.line()].substring(0, found);
            if (space.indexOf('\t') >= 0) {
                throw fail(first, space, "Use spaces for indentation, not tabs.");
            }
            int expected = level + (opens ? WIDTH : 0);
            if (opens ? found != expected : found > level) {
                throw fail(first, space, "Expected " + expected + " spaces before this statement, found " + found + ".");
            }
            if (found % WIDTH != 0) {
                throw fail(first, space, "Expected " + found / WIDTH * WIDTH + " spaces before this statement, found "
                        + found + ".");
            }
            if (opens) {
                out.add(marker(Kind.INDENT, first));
            } else {
                for (int d = (level - found) / WIDTH; d > 0; d--) {
                    out.add(marker(Kind.DEDENT, first));
                }
            }
            level = found;
            var second = raw.get(i + 1);
            opens = OPENERS.contains(first.text()) || first.text().equals("import") && second.text().equals("java");
            while (raw.get(i).kind() != Kind.NEWLINE && raw.get(i).kind() != Kind.EOF) {
                if (raw.get(i).kind() != Kind.COMMENT) {
                    out.add(raw.get(i));
                }
                i++;
            }
        }
        var eof = raw.getLast();
        if (opens) {
            throw new SourceError(eof, "JGL003", "Add a body indented 4 spaces under this line.");
        }
        if (eof.column() > 0) {
            out.add(new Token(Kind.NEWLINE, "", eof.line(), eof.column(), file));
        }
        for (int d = level / WIDTH; d > 0; d--) {
            out.add(marker(Kind.DEDENT, eof));
        }
        out.add(eof);
        return List.copyOf(out);
    }

    private static Token marker(Kind kind, Token at) {
        return new Token(kind, "", at.line(), at.column(), at.file());
    }

    private static SourceError fail(Token first, String space, String message) {
        return new SourceError(new Token(Kind.INVALID, space, first.line(), 0, first.file()), "JGL003", message);
    }
}
