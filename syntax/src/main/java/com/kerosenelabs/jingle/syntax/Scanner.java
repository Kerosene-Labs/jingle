package com.kerosenelabs.jingle.syntax;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Language-agnostic, stateless, thread-safe lexical scanner configured via {@link LexerRules}.
 *
 * <p>The scanner is intentionally tolerant of unfinished strings and unrecognized characters
 * (emitting {@link TokenKind#INVALID}) so editors, formatters, and parsers can share a single
 * tokenization pass without throwing during scanning.</p>
 */
public final class Scanner {
    private final LexerRules rules;

    /**
     * Creates a scanner configured with the supplied {@link LexerRules}.
     *
     * @param rules non-null lexical rule table
     */
    public Scanner(LexerRules rules) {
        this.rules = Objects.requireNonNull(rules, "rules must not be null");
    }

    /**
     * Returns the {@link LexerRules} used by this scanner.
     *
     * @return non-null lexical rule table
     */
    public LexerRules rules() {
        return rules;
    }

    /**
     * Scans an unnamed source string into an immutable token list ending with {@link TokenKind#EOF}.
     *
     * @param source non-null source text
     * @return immutable token list
     */
    public List<Token> tokenize(String source) {
        return tokenize(SourceFile.anonymous(source));
    }

    /**
     * Scans a named source string into an immutable token list ending with {@link TokenKind#EOF}.
     *
     * @param source non-null source text
     * @param file   optional logical file name attached to emitted tokens
     * @return immutable token list
     */
    public List<Token> tokenize(String source, String file) {
        return tokenize(new SourceFile(file, source));
    }

    /**
     * Scans a {@link SourceFile} into an immutable list of {@link Token}s ending with {@link TokenKind#EOF}.
     *
     * @param sourceFile non-null source document
     * @return immutable token list
     */
    public List<Token> tokenize(SourceFile sourceFile) {
        Objects.requireNonNull(sourceFile, "sourceFile must not be null");
        String source = sourceFile.content();
        String file = sourceFile.name();
        List<Token> tokens = new ArrayList<>();
        int line = 0;
        int startOfLine = 0;
        int offset = 0;
        char commentPrefix = rules.commentPrefix();
        String punctuation = rules.punctuation();

        while (offset < source.length()) {
            int start = offset;
            char c = source.charAt(offset++);
            TokenKind kind;
            if (c == '\n' || c == '\r') {
                tokens.add(new Token(TokenKind.NEWLINE, "", line++, start - startOfLine, file));
                if (c == '\r' && offset < source.length() && source.charAt(offset) == '\n') {
                    offset++;
                }
                startOfLine = offset;
                continue;
            } else if (c == ' ' || c == '\t') {
                continue;
            } else if (c == commentPrefix) {
                kind = TokenKind.COMMENT;
                while (offset < source.length() && !isNewline(source.charAt(offset))) {
                    offset++;
                }
            } else if (c == '"') {
                kind = TokenKind.STRING;
                while (offset < source.length() && !isNewline(source.charAt(offset))) {
                    char next = source.charAt(offset++);
                    if (next == '"') {
                        break;
                    }
                    if (next == '\\' && offset < source.length() && !isNewline(source.charAt(offset))) {
                        offset++;
                    }
                }
            } else if (isLetter(c)) {
                while (offset < source.length() && isNamePart(source.charAt(offset))) {
                    offset++;
                }
                kind = rules.classifyWord(source.substring(start, offset));
            } else if (isDigit(c) || (c == '-' && offset < source.length() && isDigit(source.charAt(offset)))) {
                kind = TokenKind.INTEGER;
                while (offset < source.length() && isDigit(source.charAt(offset))) {
                    offset++;
                }
            } else {
                kind = punctuation.indexOf(c) >= 0 ? TokenKind.SYMBOL : TokenKind.INVALID;
            }
            tokens.add(new Token(kind, source.substring(start, offset), line, start - startOfLine, file));
        }
        tokens.add(new Token(TokenKind.EOF, "", line, offset - startOfLine, file));
        return List.copyOf(tokens);
    }

    /**
     * Classifies an identifier word according to this scanner's {@link LexerRules}.
     *
     * @param word non-empty identifier word
     * @return token classification
     */
    public TokenKind classifyWord(String word) {
        return rules.classifyWord(word);
    }

    /**
     * Reports whether {@code c} is an LF ({@code '\n'}) or CR ({@code '\r'}) line terminator.
     *
     * @param c character to test
     * @return {@code true} if {@code c} terminates a line
     */
    private static boolean isNewline(char c) {
        return c == '\n' || c == '\r';
    }

    /**
     * Reports whether {@code c} is an ASCII letter ({@code A-Z} or {@code a-z}).
     *
     * @param c character to test
     * @return {@code true} if {@code c} can start an identifier
     */
    private static boolean isLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    /**
     * Reports whether {@code c} is an ASCII decimal digit ({@code 0-9}).
     *
     * @param c character to test
     * @return {@code true} if {@code c} is an ASCII digit
     */
    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Reports whether {@code c} is valid as a continuation character of an identifier (ASCII letter,
     * ASCII digit, or underscore).
     *
     * @param c character to test
     * @return {@code true} if {@code c} can continue an identifier
     */
    private static boolean isNamePart(char c) {
        return isLetter(c) || isDigit(c) || c == '_';
    }
}
