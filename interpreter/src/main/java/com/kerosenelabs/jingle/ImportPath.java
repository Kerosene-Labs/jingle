package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.kerosenelabs.jingle.Lexer.Token;

/** Import paths and source keys use forward slashes. Each target has one valid path from a given file. */
final class ImportPath {
    private static final String EXTENSION = ".jgl";
    private static final String BELOW = "./";

    private ImportPath() {}

    /** The source key an import names. Its text is the decoded path. This never looks for the file. */
    static String resolve(Token path, String text, String from) {
        boolean relative = text.startsWith(BELOW);
        String steps = relative ? text.substring(BELOW.length()) : text;
        for (String step : steps.split("/", -1)) {
            if (step.isEmpty() || step.equals(".") || step.equals("..") || step.contains("\\")) {
                throw invalid(path, "Start the path with './' or at the project root. Don't use '..', '\\' or empty segments.");
            }
        }
        if (steps.endsWith(EXTENSION)) throw invalid(path, "Leave " + EXTENSION + " out of the path.");
        String target = (relative ? directory(from) : "") + steps + EXTENSION;
        String spelling = spelling(from, target);
        if (!spelling.equals(text)) throw invalid(path, "Write this path as \"" + spelling + "\".");
        return target;
    }

    static String spelling(String from, String target) {
        String directory = directory(from);
        String path = target.substring(0, target.length() - EXTENSION.length());
        return path.startsWith(directory) ? BELOW + path.substring(directory.length()) : path;
    }

    /** The complete line that imports a declaration into a file. */
    static String line(String from, Token declaration) {
        var path = JsonStringEncoder.getInstance().quoteAsString(spelling(from, declaration.file()));
        return "import " + declaration.text() + " from \"" + new String(path) + "\"";
    }

    /** Whether the target belongs to another resource and isn't one of its types. The target needn't exist. */
    static boolean isPrivate(String from, String target) {
        String owner = resource(target);
        // Resource directories are lowercase, so different letter case is a misspelling, not another resource.
        return owner != null && !owner.equalsIgnoreCase(resource(from))
                && !target.startsWith("resources/" + owner + "/types/");
    }

    private static String resource(String file) {
        var steps = file.split("/");
        return steps.length > 2 && steps[0].equals("resources") ? steps[1] : null;
    }

    private static String directory(String file) {
        return file.substring(0, file.lastIndexOf('/') + 1);
    }

    private static SourceError invalid(Token path, String message) {
        return new SourceError(path, "JGL205", message);
    }
}
