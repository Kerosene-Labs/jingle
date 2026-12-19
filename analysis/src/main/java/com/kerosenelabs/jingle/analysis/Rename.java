package com.kerosenelabs.jingle.analysis;

import com.kerosenelabs.jingle.Lexer;
import com.kerosenelabs.jingle.SemanticModel;
import com.kerosenelabs.jingle.SemanticModel.Span;
import com.kerosenelabs.jingle.SemanticModel.Symbol;
import com.kerosenelabs.jingle.SourceError;
import com.kerosenelabs.jingle.project.Sources;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

/** Preview a rename in memory. Reject edits that would silently rebind any use, even in another file. */
public final class Rename {
    public record Edit(Span at, String newText) {}

    private Rename() {}

    public static boolean supported(Symbol symbol) {
        return switch (symbol.kind()) {
            case RESOURCE, ENDPOINT -> false; // Would also require moving files or changing route templates.
            default -> true;
        };
    }

    public static List<Edit> preview(Sources.Snapshot snapshot, SemanticTools tools, Symbol target, String name) {
        if (!supported(target)) throw new IllegalArgumentException("Rename requires a source binding.");
        var tokens = Lexer.scan(name);
        if (tokens.size() != 2 || tokens.getFirst().kind() != Lexer.Kind.NAME || !tokens.getFirst().text().equals(name)) {
            throw new IllegalArgumentException("Use a Jingle identifier that is not a reserved word.");
        }
        var changes = new LinkedHashMap<String, List<Edit>>();
        for (Span site : tools.references(target, true)) {
            changes.computeIfAbsent(site.file(), ignored -> new ArrayList<>()).add(new Edit(site, name));
        }
        var sources = new HashMap<>(snapshot.texts());
        changes.forEach((file, replacements) -> sources.put(file, apply(sources.get(file), replacements)));
        try {
            var updated = SemanticModel.of(snapshot.recheck(sources));
            if (!bindings(tools.model()).equals(bindings(updated))) {
                throw new IllegalArgumentException("Rename would change how another name resolves.");
            }
        } catch (SourceError | IOException failure) {
            throw new IllegalArgumentException("Rename would invalidate the program. " + failure.getMessage());
        }
        return changes.values().stream().flatMap(List::stream).toList();
    }

    // Identifier edits preserve declaration order even when they move subsequent columns.
    private static List<Integer> bindings(SemanticModel model) {
        var ids = new HashMap<Span, Integer>();
        for (var symbol : model.symbols()) ids.put(symbol.at(), ids.size());
        return model.references().stream().map(ref -> ids.get(ref.target())).toList();
    }

    public static String apply(String text, List<Edit> edits) {
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            if (ch == '\r' || ch == '\n') starts.add(i + 1);
        }
        var result = new StringBuilder(text);
        var descending = Comparator.comparing((Edit edit) -> edit.at().start()).reversed();
        for (var edit : edits.stream().sorted(descending).toList()) {
            var start = edit.at().start();
            var end = edit.at().end();
            result.replace(starts.get(start.line()) + start.character(),
                    starts.get(end.line()) + end.character(), edit.newText());
        }
        return result.toString();
    }
}
