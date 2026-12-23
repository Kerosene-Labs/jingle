package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.kerosenelabs.jingle.Lexer.Token;

/** Import paths and source keys use forward slashes. Each target has one valid path from a given file. */
public final class ImportPath {
    private static final String EXTENSION = ".jgl";
    private static final String BELOW = "./";

    /** Prevents instantiation of this import-path utility. */
    private ImportPath() {}

    /**
     * Resolves and validates the canonical source key named by an import statement.
     * The {@code text} must be the decoded string literal; this method never accesses the filesystem.
     *
     * @param path string literal token used for {@code JGL205} diagnostics
     * @param text decoded import path text
     * @param from source key of the importing file
     * @return canonical target source key ending in {@code .jgl}
     * @throws SourceError with {@code JGL205} if segments are invalid, {@code .jgl} is included, or spelling is non-canonical
     */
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

    /**
     * Computes the source key a path appears to intend, even if it violates canonicalization rules.
     * Intended only for selecting repair suggestions.
     *
     * @param text decoded import path text
     * @param from source key of the importing file
     * @return best-effort target source key ending in {@code .jgl}
     */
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

    /**
     * Returns the complete import statement line for {@code declaration} from {@code from}, or
     * {@code null} when no valid canonical path reaches the declaration's source key.
     *
     * @param from        source key of the importing file
     * @param declaration target declaration token
     * @return formatted {@code import Name from "..."} line, or {@code null}
     */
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

    /**
     * Reports whether {@code target} belongs to a different resource and is not inside that resource's
     * {@code types/} directory. The target file need not exist.
     *
     * @param from   source key of the importing file
     * @param target candidate target source key
     * @return {@code true} if the target is private to another resource
     */
    public static boolean isPrivate(String from, String target) {
        String owner = resource(target);
        // These directories are lowercase, so different letter case is a misspelling. It gets a correction instead.
        return owner != null && !owner.equalsIgnoreCase(resource(from)) && !isResourceType(target);
    }

    /**
     * Reports whether {@code file} holds resource helpers ({@code service.jgl} or files under {@code lib/}),
     * which declare no endpoints and therefore cannot use response types.
     *
     * @param file project-relative source key, or {@code null}
     * @return {@code true} if {@code file} is a resource helper file
     */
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

    /**
     * Returns {@code true} if {@code file} resides under a resource's {@code types/} directory (and not {@code lib/}).
     *
     * @param file candidate source key
     * @return {@code true} if the path is a resource type file
     */
    private static boolean isResourceType(String file) {
        var steps = file.split("/");
        for (int i = 1; i < steps.length - 1; i++) {
            if (steps[i].equalsIgnoreCase("lib")) return false;
            if (steps[i].equalsIgnoreCase("types")) return i >= 2;
        }
        return false;
    }

    /**
     * Extracts the owning resource directory prefix (e.g. {@code "resources/items"}) for {@code file},
     * or {@code null} if {@code file} is not under a resource directory.
     *
     * @param file source key, or {@code null}
     * @return resource directory prefix, or {@code null}
     */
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

    /**
     * Returns the parent directory prefix of {@code file}, including its trailing slash.
     *
     * @param file source key
     * @return directory prefix
     */
    private static String directory(String file) {
        return file.substring(0, file.lastIndexOf('/') + 1);
    }

    /**
     * Creates a {@code JGL205} invalid-import diagnostic anchored at {@code path}.
     *
     * @param path    offending path token
     * @param message diagnostic message
     * @return constructed {@link SourceError}
     */
    private static SourceError invalid(Token path, String message) {
        return new SourceError(path, "JGL205", message);
    }
}
