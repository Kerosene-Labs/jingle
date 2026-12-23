package com.kerosenelabs.jingle.syntax;

import java.util.List;
import java.util.Objects;

/**
 * Stateful, forward-moving cursor over a laid-out list of {@link Token}s.
 *
 * <p>Provides composable matching, expectation, and block-boundary primitives so individual
 * sub-parsers (access rules, fields, types, endpoints) stay concise and free of manual index
 * manipulation.</p>
 */
public final class TokenStream {
    private final List<Token> tokens;
    private int position;

    /**
     * Wraps a laid-out token list starting at index {@code 0}.
     *
     * @param tokens non-empty immutable token list ending with {@link TokenKind#EOF}
     * @throws NullPointerException     if {@code tokens} is {@code null}
     * @throws IllegalArgumentException if {@code tokens} is empty
     */
    public TokenStream(List<Token> tokens) {
        Objects.requireNonNull(tokens, "tokens must not be null");
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("tokens must contain at least EOF");
        }
        this.tokens = List.copyOf(tokens);
    }

    /**
     * Returns the token at the current cursor position without advancing.
     *
     * @return current token, clamped to {@link TokenKind#EOF}
     */
    public Token current() {
        return tokens.get(Math.min(position, tokens.size() - 1));
    }

    /**
     * Returns the token at {@code offset} tokens ahead of the current cursor position.
     *
     * @param offset non-negative lookahead offset
     * @return token at {@code position + offset}, clamped to {@link TokenKind#EOF}
     */
    public Token peek(int offset) {
        return tokens.get(Math.min(position + offset, tokens.size() - 1));
    }

    /**
     * Consumes and returns the current token, staying at {@link TokenKind#EOF} once reached.
     *
     * @return consumed token
     */
    public Token advance() {
        Token token = current();
        if (position < tokens.size() - 1) {
            position++;
        }
        return token;
    }

    /**
     * Reports whether the current token has the given {@link TokenKind}.
     *
     * @param kind token kind to check
     * @return {@code true} if {@code current().kind() == kind}
     */
    public boolean at(TokenKind kind) {
        return current().kind() == kind;
    }

    /**
     * Reports whether the current token's raw text exactly equals {@code text}.
     *
     * @param text expected token text
     * @return {@code true} if {@code current().isText(text)}
     */
    public boolean at(String text) {
        return current().isText(text);
    }

    /**
     * Consumes the current token if its text matches {@code text}.
     *
     * @param text expected token text
     * @return {@code true} if matched and consumed
     */
    public boolean take(String text) {
        if (!at(text)) return false;
        advance();
        return true;
    }

    /**
     * Requires the current token to match {@code text}, advancing past it.
     *
     * @param text expected token text
     * @return consumed token
     * @throws SyntaxException with code {@code SYN001} if the current token does not match
     */
    public Token expect(String text) {
        if (!at(text)) {
            throw syntaxError("Expected '" + text + "'.");
        }
        return advance();
    }

    /**
     * Requires the current token to be of {@code kind}, advancing past it.
     *
     * @param kind        expected token kind
     * @param description human-readable label for the error message
     * @return consumed token
     * @throws SyntaxException with code {@code SYN001} if the token kind does not match
     */
    public Token expect(TokenKind kind, String description) {
        if (!at(kind)) {
            throw syntaxError("Expected " + description + ".");
        }
        return advance();
    }

    /** Consumes zero or more consecutive {@link TokenKind#NEWLINE} tokens. */
    public void skipNewlines() {
        while (at(TokenKind.NEWLINE)) {
            advance();
        }
    }

    /**
     * Asserts that the current logical line has ended (at {@link TokenKind#NEWLINE} or {@link TokenKind#EOF})
     * and skips any following blank lines.
     *
     * @throws SyntaxException with code {@code SYN001} if trailing tokens remain on the line
     */
    public void endLine() {
        if (!at(TokenKind.NEWLINE) && !at(TokenKind.EOF)) {
            throw syntaxError("Expected the end of the line.");
        }
        skipNewlines();
    }

    /**
     * Consumes a {@link TokenKind#INDENT} token opening a nested block.
     *
     * @throws SyntaxException with code {@code SYN001} if no indented block begins here
     */
    public void openBlock() {
        if (!at(TokenKind.INDENT)) {
            throw syntaxError("Expected an indented block.");
        }
        advance();
    }

    /**
     * Consumes and returns the {@link TokenKind#DEDENT} token closing the current block.
     *
     * @return the closing {@code DEDENT} token
     * @throws SyntaxException with code {@code SYN001} if the block does not end here
     */
    public Token closeBlock() {
        if (!at(TokenKind.DEDENT)) {
            throw syntaxError("Expected the end of this block.");
        }
        return advance();
    }

    /**
     * Returns the last non-newline token before the current cursor position (or token {@code 0}
     * if at the start of the stream).
     *
     * @return preceding non-newline token
     */
    public Token previousLineEnd() {
        int i = Math.min(position - 1, tokens.size() - 1);
        while (i > 0 && tokens.get(i).kind() == TokenKind.NEWLINE) {
            i--;
        }
        return tokens.get(Math.max(0, i));
    }

    /**
     * Returns the best token for anchoring a syntax error, falling back to
     * {@link #previousLineEnd()} when positioned at a synthetic {@link TokenKind#DEDENT}.
     *
     * @return error anchor token
     */
    public Token errorSite() {
        return at(TokenKind.DEDENT) ? previousLineEnd() : current();
    }

    /**
     * Creates a {@link SyntaxException} with code {@code SYN001} anchored at {@link #errorSite()}.
     *
     * @param message concise error description
     * @return new exception instance
     */
    public SyntaxException syntaxError(String message) {
        return new SyntaxException(errorSite(), "SYN001", message);
    }

    /**
     * Strips surrounding double quotes from a {@link TokenKind#STRING} token and advances past it.
     *
     * @return unquoted string text (escapes preserved verbatim)
     * @throws SyntaxException with code {@code SYN001} if the current token is not a string literal,
     *                         or {@code SYN002} if the string literal is missing its closing quote
     */
    public String consumeStringLiteral() {
        Token token = current();
        if (token.kind() != TokenKind.STRING) {
            throw new SyntaxException(token, "SYN001", "Expected a quoted string literal.");
        }
        String raw = token.text();
        if (raw.length() < 2 || raw.charAt(raw.length() - 1) != '"') {
            throw new SyntaxException(token, "SYN002", "Close the string literal with '\"'.");
        }
        advance();
        return raw.substring(1, raw.length() - 1);
    }

    /**
     * Reports whether the cursor has reached {@link TokenKind#EOF}.
     *
     * @return {@code true} if {@code current().kind() == TokenKind.EOF}
     */
    public boolean isAtEnd() {
        return at(TokenKind.EOF);
    }
}
