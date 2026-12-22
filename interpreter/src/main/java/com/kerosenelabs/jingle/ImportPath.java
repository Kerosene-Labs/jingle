package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.kerosenelabs.jingle.Lexer.Token;

/** Import paths and source keys use forward slashes. Each target has one valid path from a given file. */
public final class ImportPath {
    private static final String EXTENSION = ".jgl";
    private static final String BELOW = "./";

    private ImportPath() {}

    /** The source key an import names. Its text is the decoded path. This never looks for the file. */
    static String resolve(Token path, String text, String from) {
        String steps = text.startsWith(BELOW) ? text.substring(BELOW.length()) : text;
        for (String step : steps.split("/", -1)) {
            if (step.isEmpty() || step.equals(".") || step.equals("..") || step.contains("\\")) {
                throw invalid(path, "Start the path with './' or at the project root. Don't use '..', '\\' or empty segments.");
            }
        }
        if (steps.endsWith(EXTENSION)) throw invalid(path, "Leave " + EXTENSION + " out of the path.");
        String target = requested(text, from);
        String spelling = spelling(from, target);
        if (!spelling.equals(text)) throw invalid(path, "Write this path as \"" + spelling + "\".");
        return target;
    }

    /** The source key a path seems to mean, even when it breaks the rules. Use it only to choose a repair. */
    static String requested(String text, String from) {
        String key = text.startsWith(BELOW) ? directory(from) + text.substring(BELOW.length()) : text;
        return key.endsWith(EXTENSION) ? key : key + EXTENSION;
    }

    /**
     * Computes the canonical import path spelling from {@code from} to {@code target}.
     *
     * @param from   source key of the importing file
     * @param target source key of the target file
     * @return relative {@code ./} path when in the same subtree, or project-root path otherwise
     */
    static String spelling(String from, String target) {
        String directory = directory(from);
        String path = target.endsWith(EXTENSION) ? target.substring(0, target.length() - EXTENSION.length()) : target;
        return path.startsWith(directory) ? BELOW + path.substring(directory.length()) : path;
    }

    /** The complete line that imports a declaration into a file, or null when no valid path reaches its source name. */
    public static String line(String from, Token declaration) {
        String path = spelling(from, declaration.file());
        try {
            if (!resolve(declaration, path, from).equals(declaration.file())) return null;
        } catch (SourceError unreachable) {
            return null;
        }
        return "import " + declaration.text() + " from \""
                + new String(JsonStringEncoder.getInstance().quoteAsString(path)) + "\"";
    }

    /** Whether the target belongs to another resource and isn't one of its types. The target needn't exist. */
    public static boolean isPrivate(String from, String target) {
        String owner = resource(target);
        // These directories are lowercase, so different letter case is a misspelling. It gets a correction instead.
        return owner != null && !owner.equalsIgnoreCase(resource(from)) && !isResourceType(target);
    }

    /** Whether a file holds a resource's helpers. It has no endpoints, so it can't use a type. */
    public static boolean isHelperFile(String file) {
        if (file == null || !file.startsWith("resources/")) return false;
        var steps = file.split("/");
        if (steps.length < 3) return false;
        if (steps[steps.length - 1].equals("service.jgl")) return true;
        for (int i = 2; i < steps.length - 1; i++) {
            if (steps[i].equals("lib")) return true;
        }
        return false;
    }

    private static boolean isResourceType(String file) {
        var steps = file.split("/");
        for (int i = 1; i < steps.length - 1; i++) {
            if (steps[i].equalsIgnoreCase("lib")) return false;
            if (steps[i].equalsIgnoreCase("types")) return i >= 2;
        }
        return false;
    }

    private static String resource(String file) {
        if (file == null) return null;
        var steps = file.split("/");
        if (steps.length <= 2 || !steps[0].equals("resources")) return null;
        for (int i = 1; i < steps.length - 1; i++) {
            if (steps[i].equalsIgnoreCase("lib") || steps[i].equalsIgnoreCase("types")) {
                return i >= 2 ? String.join("/", java.util.Arrays.copyOfRange(steps, 0, i)) : null;
            }
        }
        return String.join("/", java.util.Arrays.copyOfRange(steps, 0, steps.length - 1));
    }

    private static String directory(String file) {
        return file.substring(0, file.lastIndexOf('/') + 1);
    }

    private static SourceError invalid(Token path, String message) {
        return new SourceError(path, "JGL205", message);
    }
}
