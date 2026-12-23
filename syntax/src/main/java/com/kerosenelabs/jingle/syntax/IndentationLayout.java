package com.kerosenelabs.jingle.syntax;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Language-agnostic indentation layout pass that converts significant leading spaces into
 * synthetic {@link TokenKind#INDENT} and {@link TokenKind#DEDENT} tokens.
 *
 * <p>Tabs in leading whitespace are rejected so block nesting is unambiguous across editors.
 * Comments are omitted from the laid-out token stream because parsers operate on structural tokens.</p>
 */
public final class IndentationLayout {
    private final LayoutConfig config;

    /**
     * Creates a layout pass configured with the given {@link LayoutConfig}.
     *
     * @param config non-null layout configuration
     */
    public IndentationLayout(LayoutConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    /**
     * Convenience constructor using neutral diagnostic codes and no multi-word openers.
     *
     * @param width        positive number of spaces per nesting level
     * @param blockOpeners keywords that require an indented body on the following line
     */
    public IndentationLayout(int width, Set<String> blockOpeners) {
        this(LayoutConfig.simple(width, blockOpeners));
    }

    /**
     * Returns the {@link LayoutConfig} governing this pass.
     *
     * @return non-null layout configuration
     */
    public LayoutConfig config() {
        return config;
    }

    /**
     * Applies indentation layout to a raw token list produced by {@link Scanner}.
     *
     * @param sourceFile original source document (used to inspect leading whitespace and line lengths)
     * @param rawTokens  token list ending in {@link TokenKind#EOF}
     * @return immutable token list with comments removed and {@code INDENT}/{@code DEDENT} markers inserted
     * @throws SyntaxException if tabs, bad indentation depth, deprecated terminators, or empty blocks occur
     */
    public List<Token> apply(SourceFile sourceFile, List<Token> rawTokens) {
        Objects.requireNonNull(sourceFile, "sourceFile must not be null");
        Objects.requireNonNull(rawTokens, "rawTokens must not be null");
        var lines = sourceFile.lines();
        var out = new ArrayList<Token>(rawTokens.size());
        int width = config.width();
        int level = 0;
        boolean opens = false;
        int headerLine = 0;
        int headerEnd = 0;
        int i = 0;

        while (i < rawTokens.size()) {
            var first = rawTokens.get(i);
            if (first.kind() == TokenKind.EOF) {
                break;
            }
            if (first.kind() == TokenKind.COMMENT || first.kind() == TokenKind.NEWLINE) {
                if (first.kind() == TokenKind.NEWLINE) {
                    out.add(first);
                }
                i++;
                continue;
            }
            if (config.deprecatedTerminator() != null && first.isText(config.deprecatedTerminator())) {
                String msg = config.deprecatedTerminatorMessage() != null
                        ? config.deprecatedTerminatorMessage()
                        : "Remove '" + config.deprecatedTerminator() + "'. Indentation already closes this block.";
                throw new SyntaxException(first, config.syntaxErrorCode(), msg);
            }

            int found = first.column();
            String space = lines.get(first.line()).substring(0, found);
            if (space.indexOf('\t') >= 0) {
                throw indentError(first, space, "Use spaces for indentation, not tabs.");
            }
            int expected = level + (opens ? width : 0);
            if (opens ? found != expected : found > level || found % width != 0) {
                String hint = opens && found <= level ? " The line above needs an indented body." : "";
                throw indentError(first, space,
                        "Expected " + expected + " spaces before this statement, found " + found + "." + hint);
            }

            if (opens) {
                out.add(marker(TokenKind.INDENT, first));
            } else {
                for (int d = (level - found) / width; d > 0; d--) {
                    out.add(marker(TokenKind.DEDENT, first));
                }
            }
            level = found;
            Token second = rawTokens.get(i + 1);
            opens = config.blockOpeners().contains(first.text())
                    || config.extraBlockOpener().test(first, second);
            headerLine = first.line();
            headerEnd = lines.get(headerLine).length();

            while (rawTokens.get(i).kind() != TokenKind.NEWLINE && rawTokens.get(i).kind() != TokenKind.EOF) {
                Token current = rawTokens.get(i);
                if (current.kind() != TokenKind.COMMENT) {
                    out.add(current);
                } else {
                    headerEnd = current.column();
                }
                i++;
            }
        }

        Token eof = rawTokens.getLast();
        if (opens) {
            int end = lines.get(headerLine).substring(0, headerEnd).stripTrailing().length();
            throw new SyntaxException(
                    new Token(TokenKind.INVALID, "", headerLine, end, sourceFile.name()),
                    config.indentErrorCode(),
                    "Add a body indented " + width + " spaces under this line.");
        }
        if (eof.column() > 0) {
            out.add(new Token(TokenKind.NEWLINE, "", eof.line(), eof.column(), sourceFile.name()));
        }
        for (int d = level / width; d > 0; d--) {
            out.add(new Token(TokenKind.DEDENT, "", eof.line() + 1, 0, sourceFile.name()));
        }
        out.add(eof);
        return List.copyOf(out);
    }

    /**
     * Creates a zero-length synthetic layout marker ({@link TokenKind#INDENT} or
     * {@link TokenKind#DEDENT}) anchored at {@code anchor}'s source position.
     *
     * @param kind   synthetic token kind to emit
     * @param anchor first non-trivia token on the line triggering the indentation change
     * @return synthetic layout marker token
     */
    private static Token marker(TokenKind kind, Token anchor) {
        return new Token(kind, "", anchor.line(), anchor.column(), anchor.file());
    }

    /**
     * Builds a {@link SyntaxException} highlighting the offending leading whitespace prefix on
     * {@code first}'s line using {@link LayoutConfig#indentErrorCode()}.
     *
     * @param first   first non-trivia token on the mis-indented line
     * @param space   leading whitespace slice from column {@code 0} up to {@code first.column()}
     * @param message actionable explanation of the indentation error
     * @return new syntax exception anchored at column {@code 0} of the offending line
     */
    private SyntaxException indentError(Token first, String space, String message) {
        return new SyntaxException(
                new Token(TokenKind.INVALID, space, first.line(), 0, first.file()),
                config.indentErrorCode(),
                message);
    }
}
