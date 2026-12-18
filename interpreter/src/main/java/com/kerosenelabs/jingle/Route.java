package com.kerosenelabs.jingle;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Templates use whole segments. Two intersecting templates would make dispatch order significant. */
record Route(List<String> segments, Set<String> parameters) {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z][a-zA-Z0-9_]*)}");
    private static final Pattern STATIC = Pattern.compile("[a-zA-Z0-9_-]+");

    static Route parse(Lexer.Token token, String path) {
        if (!path.startsWith("/")) {
            throw new SourceError(token, "JGL101", "Start the route with /.");
        }
        List<String> segments = path.equals("/") ? List.of() : List.of(path.substring(1).split("/", -1));
        Set<String> parameters = new LinkedHashSet<>();
        for (String segment : segments) {
            var placeholder = PLACEHOLDER.matcher(segment);
            if (placeholder.matches()) {
                if (!parameters.add(placeholder.group(1))) {
                    throw new SourceError(token, "JGL102", "Repeated path parameter " + segment + ".");
                }
            } else if (!STATIC.matcher(segment).matches()) {
                throw new SourceError(token, "JGL101", "Use literal path segments or whole {name} parameters.");
            }
        }
        return new Route(segments, parameters);
    }

    boolean overlaps(Route other) {
        if (segments.size() != other.segments.size()) {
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
