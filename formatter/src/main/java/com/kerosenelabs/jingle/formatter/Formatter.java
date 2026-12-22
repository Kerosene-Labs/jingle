package com.kerosenelabs.jingle.formatter;

import com.kerosenelabs.jingle.Lexer;
import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;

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

    private Formatter() {}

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
        List<Token> tokens = Lexer.scan(trimmed);
        var sb = new StringBuilder(trimmed.length() + 8);
        Token prev = null;
        for (Token token : tokens) {
            if (token.kind() == Kind.EOF || token.kind() == Kind.NEWLINE) break;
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
        if (next.kind() == Kind.COMMENT) return true;
        // Punctuation rules.
        if (n.equals(",") || n.equals(":") || n.equals(")") || n.equals("]") || n.equals("}")) return false;
        if (p.equals("(") || p.equals("[") || p.equals("{")) return false;
        if (p.equals(",") || p.equals(":")) return true;
        // Function call or variant constructor: identifier or result/optional keyword immediately followed by '('.
        if (n.equals("(") && (prev.kind() == Kind.NAME
                || p.equals("success") || p.equals("failure") || p.equals("present"))) return false;
        return true;
    }
}
