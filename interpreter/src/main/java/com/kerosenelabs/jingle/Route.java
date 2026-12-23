package com.kerosenelabs.jingle;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Parsed HTTP route template using whole path segments. Two intersecting templates are rejected at
 * compile time so dispatch order is never significant.
 *
 * @param method     HTTP method handled by this route
 * @param segments   normalized path segments (literal strings or {@code {name}} placeholders)
 * @param parameters extracted placeholder parameter tokens keyed by parameter name
 */
record Route(Program.Method method, List<String> segments, Map<String, Lexer.Token> parameters) {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z][a-zA-Z0-9_]*)}");
    private static final Pattern STATIC = Pattern.compile("[a-zA-Z0-9_-]+");

    /**
     * Parses and validates a route template relative to a resource prefix.
     *
     * @param method HTTP method handled by this route
     * @param token  string token containing the route template literal
     * @param local  decoded route string relative to {@code prefix}
     * @param prefix resource path prefix (empty string or leading-slash path)
     * @return parsed route with extracted path parameter tokens
     * @throws SourceError with {@code JGL101} or {@code JGL102} on malformed segments or duplicate parameters
     */
    static Route parse(Program.Method method, Lexer.Token token, String local, String prefix) {
        if (!local.startsWith("/")) {
            throw new SourceError(token, "JGL101", "Start the route with /.");
        }
        String path = !prefix.isEmpty() && local.equals("/") ? prefix : prefix + local;
        List<String> segments = path.equals("/") ? List.of() : List.of(path.substring(1).split("/", -1));
        for (String segment : segments) {
            if (!PLACEHOLDER.matcher(segment).matches() && !STATIC.matcher(segment).matches()) {
                throw new SourceError(token, "JGL101", "Use literal path segments or whole {name} parameters.");
            }
        }
        var parameters = new LinkedHashMap<String, Lexer.Token>();
        var matcher = PLACEHOLDER.matcher(local);
        int decoded = 0;
        int raw = 1; // Skip the opening quote. A JSON escape may occupy two or six source units.
        while (matcher.find()) {
            String name = matcher.group(1);
            if (parameters.containsKey(name)) {
                throw new SourceError(token, "JGL102", "Repeated path parameter {" + name + "}.");
            }
            while (decoded < matcher.start(1)) {
                raw = next(token.text(), raw);
                decoded++;
            }
            int start = raw;
            while (decoded < matcher.end(1)) {
                raw = next(token.text(), raw);
                decoded++;
            }
            var parameter = new Lexer.Token(Lexer.wordKind(name), token.text().substring(start, raw),
                    token.line(), token.column() + start, token.file());
            if (parameter.kind() != Lexer.Kind.NAME) {
                throw new SourceError(parameter, "JGL101", "Use a path parameter name that is not a reserved word.");
            }
            parameters.put(name, parameter);
        }
        return new Route(method, segments, Collections.unmodifiableMap(parameters));
    }

    /**
     * Advances {@code offset} past one decoded character in a raw JSON string literal, handling
     * six-unit Unicode escapes and two-character escapes.
     *
     * @param source raw quoted string token text
     * @param offset current UTF-16 offset into {@code source}
     * @return offset immediately after the escape or literal character
     */
    private static int next(String source, int offset) {
        if (source.charAt(offset) != '\\') return offset + 1;
        return offset + (source.charAt(offset + 1) == 'u' ? 6 : 2);
    }

    /**
     * Returns the canonical route template string starting with {@code /}.
     *
     * @return normalized route template
     */
    String template() {
        return "/" + String.join("/", segments);
    }

    /**
     * Reports whether this route and {@code other} share the same HTTP method and can match
     * at least one identical request path.
     *
     * @param other another route to compare against
     * @return {@code true} if the two routes overlap
     */
    boolean overlaps(Route other) {
        if (method != other.method || segments.size() != other.segments.size()) {
            return false;
        }
        for (int i = 0; i < segments.size(); i++) {
            String a = segments.get(i);
            String b = other.segments.get(i);
            if (!a.startsWith("{") && !b.startsWith("{") && !a.equals(b)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Matches decoded request path segments against this route template and captures path parameters.
     *
     * @param parts decoded request path segments (without the {@code /api} prefix)
     * @return captured parameter values keyed by parameter name, or {@code null} if the path does not match
     */
    Map<String, String> match(List<String> parts) {
        if (segments.size() != parts.size()) {
            return null;
        }
        var captures = new HashMap<String, String>();
        for (int i = 0; i < segments.size(); i++) {
            String segment = segments.get(i);
            if (segment.startsWith("{")) {
                captures.put(segment.substring(1, segment.length() - 1), parts.get(i));
            } else if (!segment.equals(parts.get(i))) {
                return null;
            }
        }
        return captures;
    }
}
