package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Token;
import com.kerosenelabs.jingle.syntax.SourceFile;
import com.kerosenelabs.jingle.syntax.SyntaxException;

import java.util.List;

/**
 * Compatibility adapter delegating indentation layout to {@link JingleGrammar#LAYOUT} in {@code jingle-syntax}.
 * Turns four-space indentation into {@code INDENT} and {@code DEDENT} tokens so the parser only sees block markers.
 */
final class Layout {
    private Layout() {}

    static List<Token> of(String source, String file) {
        var sourceFile = new SourceFile(file, source);
        try {
            return JingleGrammar.LAYOUT.apply(sourceFile, JingleGrammar.SCANNER.tokenize(sourceFile)).stream()
                    .map(Lexer::fromSyntax)
                    .toList();
        } catch (SyntaxException e) {
            throw new SourceError(Lexer.fromSyntax(e.token()), e.diagnostic().code(), e.diagnostic().message());
        }
    }
}
