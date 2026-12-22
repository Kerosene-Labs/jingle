package com.kerosenelabs.jingle.lsp;

import com.kerosenelabs.jingle.Lexer;
import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;
import com.kerosenelabs.jingle.SemanticModel.Position;
import com.kerosenelabs.jingle.SemanticModel.Span;
import com.kerosenelabs.jingle.analysis.Rename.Edit;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Edits to the import lines of one file that otherwise parses. Line numbers are zero-based. */
final class ImportEdits {
    private static final Pattern LINE_ENDING = Pattern.compile("\r\n|\r|\n");
    private final String file;
    private final String eol;
    private final String[] lines;
    private final List<List<Token>> tokens = new ArrayList<>();

    /**
     * Tokenizes {@code text} line by line to prepare import insertion, replacement, and removal edits.
     *
     * @param file project-relative file path
     * @param text current document contents
     */
    ImportEdits(String file, String text) {
        this.file = file;
        lines = LINE_ENDING.split(text, -1);
        var ending = LINE_ENDING.matcher(text);
        eol = ending.find() ? ending.group() : "\n";
        for (int line = 0; line < lines.length; line++) tokens.add(new ArrayList<>());
        for (var token : Lexer.scan(text)) {
            if (token.kind() != Kind.NEWLINE && token.kind() != Kind.EOF) tokens.get(token.line()).add(token);
        }
    }

    /** Add a line after the last import. Without one, start the imports above the first declaration and its comment. */
    Edit insert(String statement) {
        int last = lines.length - 1;
        while (last >= 0 && !isImport(last)) last--;
        if (last >= 0) return edit(new Position(last + 1, 0), new Position(last + 1, 0), statement + eol);
        int first = 0;
        while (tokens.get(first).isEmpty() || isComment(first)) first++;
        while (first > 0 && isComment(first - 1)) first--;
        return edit(new Position(first, 0), new Position(first, 0), statement + eol + eol);
    }

    /** Rewrite the statement on a line. Keep its comment and line ending. */
    Edit replace(int line, String statement) {
        var code = tokens.get(line).stream().filter(token -> token.kind() != Kind.COMMENT).toList();
        var end = code.getLast();
        return edit(new Position(line, code.getFirst().column()),
                new Position(line, end.column() + end.text().length()), statement);
    }

    /** Delete a whole line. The only import also takes the blank line that set it apart. */
    Edit remove(int line) {
        int next = line + 1;
        boolean only = true;
        for (int other = 0; other < lines.length; other++) only &= other == line || !isImport(other);
        if (only && next < lines.length && lines[next].isBlank()) next++;
        int last = lines.length - 1;
        var end = next <= last ? new Position(next, 0) : new Position(last, lines[last].length());
        return edit(new Position(line, 0), end, "");
    }

    /** An import from another Jingle file. A Java import is a declaration. */
    private boolean isImport(int line) {
        var code = tokens.get(line);
        return code.size() > 1 && code.getFirst().text().equals("import") && !code.get(1).text().equals("java");
    }

    private boolean isComment(int line) {
        return !tokens.get(line).isEmpty() && tokens.get(line).getFirst().kind() == Kind.COMMENT;
    }

    private Edit edit(Position start, Position end, String text) {
        return new Edit(new Span(file, start, end), text);
    }
}
