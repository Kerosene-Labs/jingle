package com.kerosenelabs.jingle.formatter;

import com.kerosenelabs.jingle.syntax.LexerRules;
import com.kerosenelabs.jingle.syntax.Scanner;
import com.kerosenelabs.jingle.syntax.Token;
import com.kerosenelabs.jingle.syntax.TokenKind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Zero-config canonical formatter for Jingle ({@code .jgl}) source files.
 * Normalizes line endings (LF), indentation (4 spaces per block level), blank lines,
 * trailing whitespace, and token spacing while preserving strings and comments verbatim.
 */
public final class Formatter {
    private static final String INDENT = "    ";
    private static final Scanner LEXER = new Scanner(LexerRules.of(
            java.util.Set.of(
                    "persistent", "resource", "type", "has", "function", "returns",
                    "import", "java", "fails", "on", "match", "success", "failure", "present", "absent",
                    "endpoint", "GET", "POST", "PUT", "PATCH", "DELETE", "allow", "public", "web",
                    "accepts", "as", "from", "path", "query", "body", "let", "be", "if", "else", "is",
                    "for", "each", "in", "add", "to", "of", "not", "and", "or", "less", "greater", "than",
                    "plus", "minus", "times", "divided", "by", "return", "with"),
            java.util.Set.of("Text", "Number", "Boolean", "List", "Email", "URL", "Timestamp", "Decimal")));

    private Formatter() {}

    /**
     * Formats Jingle source text canonically with 4-space indentation, LF line endings,
     * normalized token spacing, and no trailing blank lines.
     *
     * @param source raw Jingle source text, or {@code null}
     * @return canonically formatted source text, or an empty string if {@code source} is blank
     */
    public static String format(String source) {
        if (source == null || source.isEmpty()) return "";
        String[] rawLines = source.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
        int baseIndent = Integer.MAX_VALUE;
        for (String raw : rawLines) {
            if (!raw.strip().isEmpty()) {
                baseIndent = Math.min(baseIndent, leadingColumns(raw));
            }
        }
        if (baseIndent == Integer.MAX_VALUE) return "";

        var out = new ArrayList<String>(rawLines.length);
        Deque<Integer> indentStack = new ArrayDeque<>();
        indentStack.push(0);
        boolean previousBlank = true; // suppresses leading blank lines

        for (String raw : rawLines) {
            int rawIndent = leadingColumns(raw) - baseIndent;
            String trimmed = raw.strip();
            if (trimmed.isEmpty()) {
                if (!previousBlank) {
                    out.add("");
                    previousBlank = true;
                }
                continue;
            }
            int level = normalizeIndent(indentStack, rawIndent);
            String formattedLine = formatLine(trimmed);
            out.add(INDENT.repeat(level) + formattedLine);
            previousBlank = false;
        }

        // Remove trailing blank lines.
        while (!out.isEmpty() && out.getLast().isEmpty()) {
            out.removeLast();
        }
        if (out.isEmpty()) return "";
        return String.join("\n", out) + "\n";
    }

    private static int leadingColumns(String line) {
        int col = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') col++;
            else if (c == '\t') col += 4 - (col % 4);
            else break;
        }
        return col;
    }

    private static int normalizeIndent(Deque<Integer> stack, int rawIndent) {
        int top = stack.peek();
        if (rawIndent > top) {
            stack.push(rawIndent);
        } else {
            while (stack.size() > 1 && rawIndent < stack.peek()) {
                stack.pop();
            }
            if (rawIndent != stack.peek()) {
                // Unaligned dedent: preserve relative nesting by pushing onto the closest outer level.
                stack.push(rawIndent);
            }
        }
        return stack.size() - 1;
    }

    private static String formatLine(String trimmed) {
        if (trimmed.startsWith("#")) return trimmed;
        List<Token> tokens = LEXER.tokenize(trimmed);
        var sb = new StringBuilder(trimmed.length() + 8);
        Token prev = null;
        for (Token token : tokens) {
            if (token.kind() == TokenKind.EOF || token.kind() == TokenKind.NEWLINE) break;
            if (prev != null && needsSpace(prev, token)) {
                sb.append(' ');
            }
            sb.append(token.text());
            prev = token;
        }
        return sb.toString();
    }

    private static boolean needsSpace(Token prev, Token next) {
        String p = prev.text();
        String n = next.text();
        // Comments always sit one space after the preceding code token.
        if (next.kind() == TokenKind.COMMENT) return true;
        // Punctuation rules.
        if (n.equals(",") || n.equals(":") || n.equals(")") || n.equals("]") || n.equals("}")) return false;
        if (p.equals("(") || p.equals("[") || p.equals("{")) return false;
        if (p.equals(",") || p.equals(":")) return true;
        // Function call or variant constructor: identifier or result/optional keyword immediately followed by '('.
        if (n.equals("(") && (prev.kind() == TokenKind.NAME
                || p.equals("success") || p.equals("failure") || p.equals("present"))) return false;
        return true;
    }
}
