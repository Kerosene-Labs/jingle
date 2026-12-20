package com.kerosenelabs.jingle;

import java.io.PrintStream;
import java.util.List;

/**
 * ANSI color styling and the Jingle ASCII/block logo for interactive terminals.
 * Honors {@code NO_COLOR}, {@code FORCE_COLOR}, {@code TERM=dumb}, and TTY detection.
 */
final class Console {
    private static final String RESET = "\u001b[0m";
    private static final String BOLD = "\u001b[1m";
    private static final String DIM = "\u001b[2m";
    private static final String RED = "\u001b[31m";
    private static final String GREEN = "\u001b[32m";
    private static final String YELLOW = "\u001b[33m";
    private static final String BLUE = "\u001b[34m";
    private static final String MAGENTA = "\u001b[35m";
    private static final String CYAN = "\u001b[36m";
    private static final String GOLD = "\u001b[38;5;214m";
    private static final String PURPLE_FG = "\u001b[38;5;54m";
    private static final String PURPLE_BG = "\u001b[48;5;54m";
    private static final String ACCENT_PURPLE = "\u001b[38;5;99m";

    /**
     * Pixel grid of {@code docs/assets/jingle-logo.png} (18 rows x 26 columns, rendered 2 rows per line
     * using half-blocks): {@code ' '} transparent, {@code '.'} purple badge, {@code '#'} gold bell/J.
     */
    private static final String[] LOGO_PIXELS = {
            "   ....................   ",
            " ........................ ",
            "..........................",
            ".......###..########......",
            "......#.##..########......",
            ".....#.#...#...#####......",
            "......#..####..#####......",
            "........#####..#####......",
            ".......######..#####......",
            "...........##..#####......",
            "...............#####......",
            "......#####....#####......",
            "......######..#####.......",
            ".......############.......",
            "........#########.........",
            "..........................",
            " ........................ ",
            "   ....................   "
    };

    private final boolean color;

    Console(boolean color) {
        this.color = color;
    }

    static Console detect() {
        return new Console(enabled(
                System.getenv("NO_COLOR"),
                System.getenv("FORCE_COLOR"),
                System.getenv("TERM"),
                System.console() != null));
    }

    static boolean enabled(String noColor, String forceColor, String term, boolean tty) {
        if (noColor != null && !noColor.isEmpty()) return false;
        if (forceColor != null && !forceColor.isEmpty() && !forceColor.equals("0")) return true;
        if ("dumb".equals(term)) return false;
        return tty;
    }

    boolean isColor() {
        return color;
    }

    String bold(String text) { return wrap(BOLD, text); }
    String dim(String text) { return wrap(DIM, text); }
    String red(String text) { return wrap(RED, text); }
    String green(String text) { return wrap(GREEN, text); }
    String yellow(String text) { return wrap(YELLOW, text); }
    String blue(String text) { return wrap(BLUE, text); }
    String magenta(String text) { return wrap(MAGENTA, text); }
    String cyan(String text) { return wrap(CYAN, text); }
    String gold(String text) { return wrap(GOLD, text); }
    String purple(String text) { return wrap(ACCENT_PURPLE, text); }

    String style(String text, String... codes) {
        if (!color) return text;
        var sb = new StringBuilder();
        for (String code : codes) sb.append(code);
        return sb.append(text).append(RESET).toString();
    }

    private String wrap(String code, String text) {
        return color ? code + text + RESET : text;
    }

    /** Renders the Jingle logo (9 terminal lines). */
    List<String> logoLines() {
        var lines = new java.util.ArrayList<String>(LOGO_PIXELS.length / 2);
        for (int row = 0; row < LOGO_PIXELS.length; row += 2) {
            String top = LOGO_PIXELS[row];
            String bot = LOGO_PIXELS[row + 1];
            var line = new StringBuilder();
            for (int col = 0; col < top.length(); col++) {
                char t = top.charAt(col);
                char b = bot.charAt(col);
                if (!color) {
                    boolean tf = t == '#';
                    boolean bf = b == '#';
                    line.append(tf && bf ? '█' : tf ? '▀' : bf ? '▄' : ' ');
                } else {
                    line.append(cell(t, b));
                }
            }
            lines.add(line.toString());
        }
        return lines;
    }

    private static String cell(char top, char bot) {
        if (top == ' ' && bot == ' ') return " ";
        if (top == '#' && bot == '#') return GOLD + PURPLE_BG + "█" + RESET;
        if (top == '#' && bot == '.') return GOLD + PURPLE_BG + "▀" + RESET;
        if (top == '.' && bot == '#') return GOLD + PURPLE_BG + "▄" + RESET;
        if (top == '.' && bot == '.') return PURPLE_BG + " " + RESET;
        if (top == '.' && bot == ' ') return PURPLE_FG + "▀" + RESET;
        if (top == ' ' && bot == '.') return PURPLE_FG + "▄" + RESET;
        if (top == '#' && bot == ' ') return GOLD + "▀" + RESET;
        return GOLD + "▄" + RESET;
    }

    /** Prints the logo next to the Jingle wordmark, tagline, and version. */
    void printBanner(PrintStream out, String version, String tagline) {
        var logo = logoLines();
        String[] side = {
                "",
                "",
                "   " + bold(gold("JINGLE")) + " " + dim("v" + version),
                "   " + purple(tagline),
                "   " + dim("─────────────────────────────"),
                "   " + dim("Interpreted · Typed · RESTful"),
                "",
                "",
                ""
        };
        for (int i = 0; i < logo.size(); i++) {
            out.println("  " + logo.get(i) + side[i]);
        }
        out.println();
    }
}
