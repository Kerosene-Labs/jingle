package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.ImportPath;
import com.kerosenelabs.jingle.Lexer;
import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Discovers declarations that a Jingle source file could import.
 *
 * <p>Operates directly on lexer tokens rather than full AST parsing so import completions remain
 * available while source files are incomplete or contain syntax errors.
 */
public final class Importables {
    /**
     * An importable symbol name paired with its relative import path.
     *
     * @param name declared identifier name
     * @param path quoted import path literal without surrounding quotes
     */
    public record Candidate(String name, String path) {}

    /** Prevents instantiation of this static utility class. */
    private Importables() {}

    /**
     * Returns import candidates for {@code file} in deterministic path order, excluding the file's
     * own declarations, private helpers from other resources, and type files when importing into a
     * helper file.
     *
     * @param texts map of project-relative file paths to source contents
     * @param file  project-relative path of the file receiving the import
     * @return immutable list of import candidates, or an empty list for type files
     */
    public static List<Candidate> of(Map<String, String> texts, String file) {
        if (isTypeFile(file)) return List.of();
        boolean helper = ImportPath.isHelperFile(file);
        var own = declarations(file, texts.getOrDefault(file, "")).stream().map(Token::text).collect(Collectors.toSet());
        var found = new ArrayList<Candidate>();
        new TreeMap<>(texts).forEach((target, source) -> {
            if (target.equals(file) || helper && isTypeFile(target) || ImportPath.isPrivate(file, target)) return;
            for (var name : declarations(target, source)) {
                String line = ImportPath.line(file, name);
                if (line != null && !own.contains(name.text())) found.add(new Candidate(name.text(), path(line)));
            }
        });
        return List.copyOf(found);
    }

    /**
     * Extracts the import path located between the first and last double quotes of a complete import statement.
     *
     * @param line complete Jingle import line containing a quoted path
     * @return unquoted import path string
     */
    public static String path(String line) {
        return line.substring(line.indexOf('"') + 1, line.lastIndexOf('"'));
    }

    /**
     * Returns whether the given project-relative path designates a Jingle type definition file.
     *
     * @param file project-relative file path, or {@code null}
     * @return {@code true} if {@code file} lives under {@code types/} or a resource {@code types/} directory
     */
    public static boolean isTypeFile(String file) {
        if (file == null) return false;
        if (file.startsWith("types/")) return true;
        if (!file.startsWith("resources/")) return false;
        var steps = file.split("/");
        for (int i = 1; i < steps.length - 1; i++) {
            if (steps[i].equals("lib")) return false;
            if (steps[i].equals("types")) return i >= 2;
        }
        return false;
    }

    /**
     * Scans top-level declarations in {@code source} using indentation and keyword heuristics.
     *
     * <p>Type files expose {@code type} and {@code choice} declarations at the expected indent level.
     * Other files expose {@code function}, {@code let}, and {@code import java "target" as name}
     * declarations, indented by four spaces inside a {@code resource}, {@code web}, or
     * {@code persistent} block.
     *
     * @param file   project-relative file path
     * @param source file contents to tokenize
     * @return name tokens declared by {@code file}
     */
    private static List<Token> declarations(String file, String source) {
        boolean types = isTypeFile(file);
        var names = new ArrayList<Token>();
        int indent = 0;
        int line = -1;
        var tokens = Lexer.scan(source, file);
        for (int i = 0; i < tokens.size(); i++) {
            var first = tokens.get(i);
            if (first.line() == line) continue;
            line = first.line();
            if (first.kind() != Kind.KEYWORD && !(types && first.kind() == Kind.NAME && first.text().equals("choice"))) {
                continue;
            }
            if (first.column() == 0) indent = List.of("resource", "web", "persistent").contains(first.text()) ? 4 : 0;
            if (first.column() != indent) continue;
            // A name follows its keyword, or comes last in: import java "target" as name
            int name = switch (first.text()) {
                case "type", "choice" -> types ? i + 1 : -1;
                case "function", "let" -> types ? -1 : i + 1;
                case "import" -> !types && i + 1 < tokens.size() && tokens.get(i + 1).text().equals("java") ? i + 4 : -1;
                default -> -1;
            };
            if (name >= 0 && name < tokens.size() && tokens.get(name).kind() == Kind.NAME
                    && tokens.get(name).line() == line) names.add(tokens.get(name));
        }
        return names;
    }
}
