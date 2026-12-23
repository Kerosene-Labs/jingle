package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * What the console offers: the endpoints of web resources, grouped into a navigation section for
 * each resource.
 *
 * @param name     human-readable application display name
 * @param sections ordered console sections
 */
record Console(String name, List<Section> sections) {
    /**
     * A console navigation section corresponding to one resource or endpoint group.
     *
     * @param slug       URL path segment(s) under {@code /web}
     * @param label      human-readable section title
     * @param group      optional parent directory group slug
     * @param groupLabel optional human-readable group title
     * @param actions    operations belonging to this section
     */
    record Section(String slug, String label, String group, String groupLabel, List<Action> actions) {
        /**
         * Creates an ungrouped section.
         *
         * @param slug    URL path segment(s) under {@code /web}
         * @param label   human-readable section title
         * @param actions operations belonging to this section
         */
        Section(String slug, String label, List<Action> actions) {
            this(slug, label, null, null, actions);
        }

        /**
         * Returns the base {@code /web} path for this section.
         *
         * @return section URL path
         */
        String href() {
            return Program.WEB_PREFIX + "/" + slug;
        }

        /**
         * Returns the default action shown when opening this section: the first no-input {@code GET}
         * view action if present, otherwise the first declared action.
         *
         * @return default section action
         */
        Action first() {
            return actions.stream().filter(Action::view).findFirst().orElse(actions.getFirst());
        }

        /**
         * Finds an action within this section by its URL slug.
         *
         * @param slug action slug
         * @return matching action, or {@code null} if not found
         */
        Action action(String slug) {
            return actions.stream().filter(action -> action.slug().equals(slug)).findFirst().orElse(null);
        }
    }

    /**
     * A single console operation within a {@link Section}.
     *
     * @param operation inspected route metadata
     * @param slug      unique URL slug for this action within its section
     * @param label     human-readable button/tab label
     * @param noun      what the action works on (such as {@code "item"}), or {@code null} when unspecified
     * @param done      completion sentence shown after a write succeeds, or {@code null} for reads
     */
    record Action(Inspection.Operation operation, String slug, String label, String noun, String done) {
        /**
         * Returns whether this action is a no-input {@code GET} that renders immediately on load.
         *
         * @return {@code true} for parameterless {@code GET} actions
         */
        boolean view() {
            return operation.method().equals("GET") && operation.inputs().isEmpty();
        }

        /**
         * Returns whether this action mutates state (any HTTP method other than {@code GET}).
         *
         * @return {@code true} for non-GET operations
         */
        boolean write() {
            return !operation.method().equals("GET");
        }

        /**
         * Returns whether this action uses the {@code DELETE} HTTP method.
         *
         * @return {@code true} for DELETE operations
         */
        boolean delete() {
            return operation.method().equals("DELETE");
        }

        /**
         * Returns the {@code /web} URL path for invoking this action inside {@code section}.
         *
         * @param section owning section
         * @return action URL path
         */
        String href(Section section) {
            return section.href() + "/" + slug;
        }

        /**
         * Returns a copy of this action disambiguated with a numeric suffix.
         *
         * @param copy copy index (2, 3, ...)
         * @return renamed action
         */
        Action renamed(int copy) {
            return new Action(operation, slug + "-" + copy, label + " (" + copy + ")", noun, done);
        }
    }

    /**
     * Builds the console section and action tree from the web-visible routes in {@code inspection}.
     *
     * @param inspection checked program inspection metadata
     * @param name       display name for the application
     * @return constructed console model
     */
    static Console of(Inspection inspection, String name) {
        var groups = new LinkedHashMap<String, List<Inspection.Operation>>();
        for (var operation : inspection.routes()) {
            if (!operation.web()) continue;
            groups.computeIfAbsent(resourceSlug(operation), ignored -> new ArrayList<>()).add(operation);
        }
        var sections = new ArrayList<Section>();
        groups.forEach((slug, operations) -> {
            var used = new HashSet<String>();
            var actions = new ArrayList<Action>();
            for (var operation : operations) {
                var action = action(slug, operation, operations);
                var unique = action;
                for (int copy = 2; !used.add(unique.slug()); copy++) unique = action.renamed(copy);
                actions.add(unique);
            }
            int slash = slug.lastIndexOf('/');
            String group = slash < 0 ? null : slug.substring(0, slash);
            String leaf = slash < 0 ? slug : slug.substring(slash + 1);
            String groupLabel = group == null ? null : Wording.label(group.replace('/', ' '));
            sections.add(new Section(slug, Wording.label(leaf), group, groupLabel, List.copyOf(actions)));
        });
        return new Console(name, List.copyOf(sections));
    }

    /**
     * Derives the section slug (including any parent directory prefix) for {@code operation}.
     *
     * @param operation inspected route metadata
     * @return URL slug for the owning section
     */
    private static String resourceSlug(Inspection.Operation operation) {
        var segs = segments(operation);
        if (operation.resource() != null) {
            String dir = com.kerosenelabs.jingle.ResourceNames.directory(
                    com.kerosenelabs.jingle.ResourceNames.stem(operation.resource()));
            int idx = segs.indexOf(dir);
            if (idx >= 0) return String.join("/", segs.subList(0, idx + 1));
        }
        return segs.isEmpty() ? "home" : segs.getFirst();
    }

    /**
     * Looks up a section by its URL slug.
     *
     * @param slug section slug
     * @return matching section, or {@code null} if absent
     */
    Section section(String slug) {
        return sections.stream().filter(section -> section.slug().equals(slug)).findFirst().orElse(null);
    }

    /**
     * Builds an {@link Action} descriptor with a human-readable label, noun, and completion phrase
     * derived from the HTTP method and path segments.
     *
     * @param slug     owning section slug
     * @param operation target route metadata
     * @param siblings all operations belonging to the same section (used to disambiguate PUT vs PATCH)
     * @return constructed action descriptor
     */
    private static Action action(String slug, Inspection.Operation operation, List<Inspection.Operation> siblings) {
        var segs = segments(operation);
        // Strip leading section prefix so the noun/label uses the resource directory itself.
        int slash = slug.lastIndexOf('/');
        var segments = slash >= 0 && segs.size() > 1 ? segs.subList(slug.split("/").length - 1, segs.size()) : segs;
        String leaf = slash < 0 ? slug : slug.substring(slash + 1);
        // The last literal names what the endpoint works on: comments in /items/{id}/comments/{comment}.
        int last = segments.size() - 1;
        while (last >= 0 && parameter(segments.get(last))) last--;
        String subject = last < 0 ? leaf : segments.get(last);
        String noun = last <= 0 && operation.resource() != null
                ? Wording.words(operation.resource()) : Wording.singular(subject);
        String plain = Wording.words(subject);
        boolean one = last < segments.size() - 1;

        return switch (operation.method()) {
            case "GET" -> {
                if (operation.inputs().isEmpty()) yield named(operation, "View " + plain, noun, null);
                if (noun == null) yield named(operation, plain, null, null);
                yield named(operation, "Find " + (one ? noun : plain), noun, null);
            }
            case "POST" -> noun == null || one && last > 0
                    ? named(operation, noun == null ? plain : "Submit " + noun, noun, "Done")
                    : named(operation, "Add " + noun, noun, noun + " added");
            case "DELETE" -> write(operation, "Delete", "deleted", noun, plain);
            case "PUT" -> siblings.stream().anyMatch(other -> other.method().equals("PATCH") && other.path().equals(operation.path()))
                    ? write(operation, "Replace", "replaced", noun, plain)
                    : write(operation, "Update", "updated", noun, plain);
            default -> write(operation, "Update", "updated", noun, plain);
        };
    }

    /**
     * Builds a mutating {@link Action} descriptor from a verb and past-tense completion word.
     *
     * @param operation target route metadata
     * @param verb      imperative verb (e.g. {@code "Update"}, {@code "Delete"})
     * @param done      past-tense word (e.g. {@code "updated"}, {@code "deleted"})
     * @param noun      singular resource noun, or {@code null}
     * @param plain     fallback path word when {@code noun} is {@code null}
     * @return constructed action descriptor
     */
    private static Action write(Inspection.Operation operation, String verb, String done, String noun, String plain) {
        String subject = noun == null ? plain : noun;
        return named(operation, verb + " " + subject, subject, subject + " " + done);
    }

    /**
     * Creates an {@link Action} whose slug and capitalization are normalized via {@link Wording}.
     *
     * @param operation target route metadata
     * @param label     raw display label
     * @param noun      singular resource noun, or {@code null}
     * @param done      optional completion sentence
     * @return constructed action descriptor
     */
    private static Action named(Inspection.Operation operation, String label, String noun, String done) {
        return new Action(operation, Wording.slug(label), Wording.sentence(label), noun,
                done == null ? null : Wording.sentence(done));
    }

    /**
     * Splits the route path after {@link Program#API_PREFIX} into raw path segments.
     *
     * @param operation inspected route metadata
     * @return segment list (empty for the API root)
     */
    private static List<String> segments(Inspection.Operation operation) {
        String path = operation.path().substring(Program.API_PREFIX.length());
        return path.isEmpty() ? List.of() : List.of(path.substring(1).split("/"));
    }

    /**
     * Returns whether a route path segment represents a path parameter placeholder ({@code {name}}).
     *
     * @param segment raw route path segment
     * @return {@code true} if {@code segment} starts with an opening brace
     */
    private static boolean parameter(String segment) {
        return segment.startsWith("{");
    }
}
