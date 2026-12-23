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

/**
 * Constructs {@link Edit} operations against the import lines of a single Jingle file using
 * zero-based line and column coordinates.
 */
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

    /**
     * Creates an edit inserting {@code statement} after the last existing Jingle import, or above the
     * first declaration (and any leading comment block attached to it) when no imports exist yet.
     *
     * @param statement import statement without trailing line ending
     * @return insertion edit preserving the document's line-ending style
     */
    Edit insert(String statement) {
        int last = lines.length - 1;
        while (last >= 0 && !isImport(last)) last--;
        if (last >= 0) return edit(new Position(last + 1, 0), new Position(last + 1, 0), statement + eol);
        int first = 0;
        while (tokens.get(first).isEmpty() || isComment(first)) first++;
        while (first > 0 && isComment(first - 1)) first--;
        return edit(new Position(first, 0), new Position(first, 0), statement + eol + eol);
    }

    /**
     * Creates an edit replacing the import statement tokens on zero-based {@code line} while
     * preserving any trailing comment and line ending.
     *
     * @param line      zero-based line index of the import statement
     * @param statement replacement import statement without trailing line ending
     * @return replacement edit covering only the code tokens
     */
    Edit replace(int line, String statement) {
        var code = tokens.get(line).stream().filter(token -> token.kind() != Kind.COMMENT).toList();
        var end = code.getLast();
        return edit(new Position(line, code.getFirst().column()),
                new Position(line, end.column() + end.text().length()), statement);
    }

    /**
     * Creates an edit deleting the entire zero-based {@code line}. When removing the file's only
     * import, also deletes a single immediately following blank separator line.
     *
     * @param line zero-based line index to remove
     * @return deletion edit with empty replacement text
     */
    Edit remove(int line) {
        int next = line + 1;
        boolean only = true;
        for (int other = 0; other < lines.length; other++) only &= other == line || !isImport(other);
        if (only && next < lines.length && lines[next].isBlank()) next++;
        int last = lines.length - 1;
        var end = next <= last ? new Position(next, 0) : new Position(last, lines[last].length());
        return edit(new Position(line, 0), end, "");
    }

    /**
     * Returns whether zero-based {@code line} begins with a Jingle file import rather than a Java import declaration.
     *
     * @param line zero-based line index
     * @return {@code true} if the line is a Jingle import statement
     */
    private boolean isImport(int line) {
        var code = tokens.get(line);
        return code.size() > 1 && code.getFirst().text().equals("import") && !code.get(1).text().equals("java");
    }

    /**
     * Returns whether the first token on zero-based {@code line} is a comment.
     *
     * @param line zero-based line index
     * @return {@code true} if the line starts with a {@link Kind#COMMENT} token
     */
    private boolean isComment(int line) {
        return !tokens.get(line).isEmpty() && tokens.get(line).getFirst().kind() == Kind.COMMENT;
    }

    /**
     * Wraps a span and replacement text into an {@link Edit} targeting this document's file path.
     *
     * @param start inclusive start position
     * @param end   exclusive end position
     * @param text  replacement text
     * @return constructed {@link Edit}
     */
    private Edit edit(Position start, Position end, String text) {
        return new Edit(new Span(file, start, end), text);
    }
}
