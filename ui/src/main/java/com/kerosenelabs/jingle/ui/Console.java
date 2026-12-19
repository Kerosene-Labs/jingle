package com.kerosenelabs.jingle.ui;

import com.kerosenelabs.jingle.Inspection;
import com.kerosenelabs.jingle.Program;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

/** What the console offers: the endpoints of web resources and single files, grouped by leading path segment. */
record Console(String name, List<Section> sections) {
    record Section(String slug, String label, List<Action> actions) {
        String href() {
            return Program.WEB_PREFIX + "/" + slug;
        }

        /** The section opens on content that needs no input when it has any. */
        Action first() {
            return actions.stream().filter(Action::view).findFirst().orElse(actions.getFirst());
        }

        Action action(String slug) {
            return actions.stream().filter(action -> action.slug().equals(slug)).findFirst().orElse(null);
        }
    }

    /**
     * @param noun what the action works on, such as item, or null when the path does not say
     * @param done the sentence shown after a write succeeds
     */
    record Action(Inspection.Operation operation, String slug, String label, String noun, String done) {
        /** A GET without inputs loads with the page. */
        boolean view() {
            return operation.method().equals("GET") && operation.inputs().isEmpty();
        }

        boolean write() {
            return !operation.method().equals("GET");
        }

        boolean delete() {
            return operation.method().equals("DELETE");
        }

        String href(Section section) {
            return section.href() + "/" + slug;
        }

        Action renamed(int copy) {
            return new Action(operation, slug + "-" + copy, label + " (" + copy + ")", noun, done);
        }
    }

    static Console of(Inspection inspection, String name) {
        var groups = new LinkedHashMap<String, List<Inspection.Operation>>();
        for (var operation : inspection.routes()) {
            if (!operation.web()) continue;
            var segments = segments(operation);
            String slug = segments.isEmpty() || parameter(segments.getFirst()) ? "home" : segments.getFirst();
            groups.computeIfAbsent(slug, ignored -> new ArrayList<>()).add(operation);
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
            sections.add(new Section(slug, Wording.label(slug), List.copyOf(actions)));
        });
        return new Console(Wording.label(name), List.copyOf(sections));
    }

    Section section(String slug) {
        return sections.stream().filter(section -> section.slug().equals(slug)).findFirst().orElse(null);
    }

    private static Action action(String slug, Inspection.Operation operation, List<Inspection.Operation> siblings) {
        var segments = segments(operation);
        // The last literal names what the endpoint works on: comments in /items/{id}/comments/{comment}.
        int last = segments.size() - 1;
        while (last >= 0 && parameter(segments.get(last))) last--;
        String subject = last < 0 ? slug : segments.get(last);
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

    private static Action write(Inspection.Operation operation, String verb, String done, String noun, String plain) {
        String subject = noun == null ? plain : noun;
        return named(operation, verb + " " + subject, subject, subject + " " + done);
    }

    private static Action named(Inspection.Operation operation, String label, String noun, String done) {
        return new Action(operation, Wording.slug(label), Wording.sentence(label), noun,
                done == null ? null : Wording.sentence(done));
    }

    private static List<String> segments(Inspection.Operation operation) {
        String path = operation.path().substring(Program.API_PREFIX.length());
        return path.isEmpty() ? List.of() : List.of(path.substring(1).split("/"));
    }

    private static boolean parameter(String segment) {
        return segment.startsWith("{");
    }
}
