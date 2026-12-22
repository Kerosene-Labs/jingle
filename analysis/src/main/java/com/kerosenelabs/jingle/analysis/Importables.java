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

/** Names one file could import. Reads tokens instead of parsing, so it works while files are unfinished. */
public final class Importables {
    /** The path as it is written between the quotes. */
    public record Candidate(String name, String path) {}

    private Importables() {}

    /** Candidates in path order, without the file's own names. Texts are keyed by project-relative path. */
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

    /** The path between the quotes of a complete import line. */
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

    /** Type files declare types. Other files declare helpers, one level deeper inside a resource. */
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
