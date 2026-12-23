package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable source facts projected from the checked tree, without request data or literal values.
 *
 * @param symbols         all declared symbols across the project
 * @param references      resolved references from usage sites to declarations
 * @param calls           resolved call sites with argument spans and effects
 * @param responses       recorded response-producing value sites
 * @param endpointAccess  optional endpoint span to declared access-rule summary
 * @param payloadVariants optional match-arm span to narrowed payload variant name
 */
public record SemanticModel(List<Symbol> symbols, List<Reference> references, List<CallSite> calls,
                            List<ResponseValue> responses, Map<Span, String> endpointAccess,
                            Map<Span, String> payloadVariants) {
    /** Normalizes all semantic index collections and maps to immutable copies. */
    public SemanticModel {
        symbols = List.copyOf(symbols);
        references = List.copyOf(references);
        calls = List.copyOf(calls);
        responses = List.copyOf(responses);
        endpointAccess = endpointAccess == null ? Map.of() : Map.copyOf(endpointAccess);
        payloadVariants = payloadVariants == null ? Map.of() : Map.copyOf(payloadVariants);
    }

    /**
     * Creates a semantic model without endpoint access or match-payload variant metadata.
     *
     * @param symbols    declared symbols
     * @param references resolved symbol references
     * @param calls      call sites with control-flow guards
     * @param responses  typed response field mappings
     */
    public SemanticModel(List<Symbol> symbols, List<Reference> references, List<CallSite> calls,
                         List<ResponseValue> responses) {
        this(symbols, references, calls, responses, Map.of(), Map.of());
    }

    /**
     * Returns the normalized access policy for the endpoint at {@code endpointSpan}.
     *
     * @param endpointSpan endpoint origin span
     * @return {@code "public"}, {@code "authenticated"}, or {@code "role:<name>"}
     */
    public String accessOf(Span endpointSpan) {
        return endpointAccess.getOrDefault(endpointSpan, "authenticated");
    }

    /**
     * Returns the match-arm variant name ({@code "success"}, {@code "present"}, or {@code "failure"})
     * associated with the payload symbol at {@code payloadSpan}.
     *
     * @param payloadSpan payload symbol span
     * @return payload variant name
     */
    public String payloadVariantOf(Span payloadSpan) {
        return payloadVariants.getOrDefault(payloadSpan, "success");
    }

    /** Classification of declared symbols in the semantic index. */
    public enum Kind { RESOURCE, TYPE, FIELD, ENDPOINT, FUNCTION, CONSTANT, PARAMETER, INPUT, LOCAL, ITERATOR, PAYLOAD }

    /** Classification of directed relationships between a reference site and its target declaration. */
    public enum Relation { READ, APPEND, CALL, RETURNS, FIELD, PLACEHOLDER, IMPORT, REFERENCES }

    /** Observable I/O or execution effects inferred for a symbol. */
    public enum Effect { READ_PATH, READ_QUERY, READ_BODY, RESPOND, JAVA, READ_STORAGE, WRITE_STORAGE }

    /**
     * Zero-based UTF-16 position within a file. End positions are exclusive.
     *
     * @param line      zero-based line index
     * @param character zero-based UTF-16 code-unit offset
     */
    public record Position(int line, int character) implements Comparable<Position> {
        /** {@inheritDoc} */
        @Override public int compareTo(Position other) {
            int order = Integer.compare(line, other.line);
            return order == 0 ? Integer.compare(character, other.character) : order;
        }
    }

    /**
     * Half-open source range within a single file.
     *
     * @param file  source key (empty string for anonymous sources)
     * @param start inclusive start position
     * @param end   exclusive end position
     */
    public record Span(String file, Position start, Position end) {
        /**
         * Reports whether {@code point} in {@code source} lies within this half-open span.
         *
         * @param source file key to match
         * @param point  cursor position to test
         * @return {@code true} if {@code source} matches and {@code start <= point < end}
         */
        public boolean contains(String source, Position point) {
            return file.equals(source) && start.compareTo(point) <= 0 && point.compareTo(end) < 0;
        }
    }

    /**
     * Declared symbol entry in the semantic index. Its {@code at} span serves as its identity;
     * {@code owner} links to the enclosing declaration; {@code visibility} bounds lexical bindings.
     * Other files see a top-level name only by importing it.
     *
     * @param name       symbol name
     * @param kind       symbol classification
     * @param type       Jingle type spelling
     * @param at         declaration name span (identity)
     * @param extent     full declaration extent span
     * @param owner      enclosing declaration span, or {@code null}
     * @param visibility lexical visibility span for locals/parameters/payloads, or {@code null}
     * @param effects    inferred observable effects
     */
    public record Symbol(String name, Kind kind, String type, Span at, Span extent, Span owner,
                         Span visibility, List<Effect> effects) {
        /** Freezes {@code effects} as an immutable copy. */
        public Symbol {
            effects = List.copyOf(effects);
        }
    }

    /**
     * Directed reference from a site to its resolved declaration, including cross-file links.
     * An import originates at its resource (or {@code null} in standalone sources) and is not a use.
     *
     * @param from     enclosing definition or resource span, or {@code null}
     * @param at       reference site span
     * @param target   resolved declaration span
     * @param relation kind of reference relationship
     */
    public record Reference(Span from, Span at, Span target, Relation relation) {}

    /**
     * Function parameter name and type spelling in a {@link Signature}.
     *
     * @param name parameter name
     * @param type Jingle type spelling
     */
    public record Parameter(String name, String type) {}

    /**
     * Function signature metadata used for call diagnostics and editor completion.
     *
     * @param name       function name
     * @param resultType declared return type spelling
     * @param parameters ordered parameter list
     */
    public record Signature(String name, String resultType, List<Parameter> parameters) {
        /** Freezes {@code parameters} as an immutable copy. */
        public Signature {
            parameters = List.copyOf(parameters);
        }

        /**
         * Builds a {@link Signature} from a checked {@link Definition}.
         *
         * @param function function definition
         * @return extracted signature
         */
        static Signature of(Definition function) {
            return new Signature(function.name().text(), function.type().spelling(), function.parameters().stream()
                    .map(p -> new Parameter(p.name().text(), p.type().spelling())).toList());
        }
    }

    /**
     * Call argument slot boundaries. Each argument starts immediately after its opening parenthesis
     * or comma token.
     *
     * @param file   source key containing the call
     * @param starts start positions of each argument slot
     * @param close  closing parenthesis or error position
     */
    public record ArgumentList(String file, List<Position> starts, Position close) {
        /** Freezes {@code starts} as an immutable copy. */
        public ArgumentList {
            starts = List.copyOf(starts);
        }

        /**
         * Builds an {@link ArgumentList} from separator tokens and a closing token.
         *
         * @param separators opening parenthesis and comma tokens
         * @param closing    closing parenthesis or error token
         * @return argument slot positions
         */
        static ArgumentList of(List<Token> separators, Token closing) {
            return new ArgumentList(at(separators.getFirst()).file(),
                    separators.stream().map(t -> at(t).end()).toList(), at(closing).start());
        }
    }

    /**
     * Pairing between a target parameter span and the call-site argument expression span.
     *
     * @param parameter  target parameter declaration span
     * @param expression argument expression span
     */
    public record Argument(Span parameter, Span expression) {}

    /**
     * Control-flow condition or match arm required to reach a call or response field.
     *
     * @param condition condition or matched call span
     * @param expected  expected boolean or primary-arm outcome
     * @param variant   match arm name, or {@code null} for {@code if / else} branches
     */
    public record Guard(Span condition, boolean expected, String variant) {}

    /**
     * A particular call expression paired with its argument mappings and enclosing control-flow guards.
     *
     * @param call      call reference record
     * @param positions argument slot boundaries
     * @param arguments parameter-to-expression pairings
     * @param guards    control-flow conditions required to reach this call
     */
    public record CallSite(Reference call, ArgumentList positions, List<Argument> arguments, List<Guard> guards) {
        /** Freezes {@code arguments} and {@code guards} as immutable copies. */
        public CallSite {
            arguments = List.copyOf(arguments);
            guards = List.copyOf(guards);
        }
    }

    /**
     * A field in a typed success response, paired with its value expression and enclosing control-flow guards.
     *
     * @param field      field reference record pointing to the declared shape field
     * @param expression value expression span
     * @param guards     control-flow conditions required to reach this return
     */
    public record ResponseValue(Reference field, Span expression, List<Guard> guards) {
        /** Freezes {@code guards} as an immutable copy. */
        public ResponseValue {
            guards = List.copyOf(guards);
        }
    }

    /**
     * Projects a {@link SemanticModel} from a checked {@link Program}.
     *
     * @param program checked program
     * @return immutable semantic model
     */
    public static SemanticModel of(Program program) {
        return linked(program.tree.scopes(), program.tree.shapes().values());
    }

    /**
     * Builds a {@link SemanticModel} from linked scopes and shapes when all names resolved.
     * A success response may still contain undeclared keys while a contract is being edited.
     *
     * @param scopes linked resource or standalone scopes
     * @param shapes project-wide declared shapes
     * @return sorted immutable semantic model
     */
    static SemanticModel linked(List<Scope> scopes, Iterable<Shape> shapes) {
        var index = new Index();
        for (var shape : shapes) index.shape(shape);
        var resources = new java.util.HashMap<String, Token>();
        for (var scope : scopes) {
            if (scope.persistence() != null) resources.put(scope.resource().text(), scope.resource());
        }
        for (var scope : scopes) index.scope(scope, resources);
        var order = Comparator.comparing(Span::file).thenComparing(Span::start);
        index.symbols.sort(Comparator.comparing(Symbol::at, order));
        index.references.sort(Comparator.comparing(Reference::at, order));
        index.calls.sort(Comparator.comparing(c -> c.call().at(), order));
        index.responses.sort(Comparator.comparing(r -> r.field().at(), order));
        return new SemanticModel(index.symbols, index.references, index.calls, index.responses,
                index.endpointAccess, index.payloadVariants);
    }

    /**
     * Converts a {@link Token} into a zero-based half-open {@link Span}.
     *
     * @param token source token
     * @return token span
     */
    static Span at(Token token) {
        return new Span(Objects.toString(token.file(), ""), new Position(token.line(), token.column()),
                new Position(token.line(), token.column() + token.text().length()));
    }

    /**
     * Creates a half-open span starting at {@code first} and ending at the exclusive end of {@code last}.
     *
     * @param first leading token
     * @param last  trailing token
     * @return combined span
     */
    private static Span through(Token first, Token last) {
        return new Span(at(first).file(), at(first).start(), at(last).end());
    }

    /**
     * Creates a half-open span starting at {@code first} and ending immediately before {@code boundary}.
     *
     * @param first    leading token
     * @param boundary exclusive boundary token (typically a closing {@code DEDENT})
     * @return combined span
     */
    private static Span until(Token first, Token boundary) {
        return new Span(at(first).file(), at(first).start(), at(boundary).start());
    }

    /** Stateful AST visitor collecting sorted symbols, references, calls, responses, access rules, and match variants. */
    private static final class Index {
        private final List<Symbol> symbols = new ArrayList<>();
        private final List<Reference> references = new ArrayList<>();
        private final List<CallSite> calls = new ArrayList<>();
        private final List<ResponseValue> responses = new ArrayList<>();
        private final List<Guard> guards = new ArrayList<>();
        private final Map<Span, String> endpointAccess = new java.util.HashMap<>();
        private final Map<Span, String> payloadVariants = new java.util.HashMap<>();

        /** Records a symbol declaration with no inferred effects. */
        private void declare(Token name, Kind kind, String type, Token end, Span owner, Span visibility) {
            symbols.add(new Symbol(name.text(), kind, type, at(name), through(name, end), owner, visibility, List.of()));
        }

        /** Indexes a declared {@code type} or {@code choice} shape and its fields. */
        void shape(Shape shape) {
            declare(shape.name(), Kind.TYPE, shape.name().text(), shape.end(), null, null);
            for (var field : shape.fields().values()) {
                declare(field.name(), Kind.FIELD, field.type().spelling(), field.name(), at(shape.name()), null);
            }
        }

        /** Indexes a resource or standalone scope, including persistent fields, imports, definitions, endpoints, and jobs. */
        void scope(Scope scope, Map<String, Token> resources) {
            Span owner = null;
            if (scope.resource() != null) {
                owner = at(scope.resource());
                declare(scope.resource(), Kind.RESOURCE, scope.resource().text(), scope.end(), null, null);
            }
            if (scope.persistence() != null) {
                for (var field : scope.persistence().fields()) {
                    declare(field.name(), Kind.FIELD, field.type().text(), field.type(), owner, null);
                    if (field.reference() != null) {
                        Token target = resources.get(field.reference().text());
                        if (target != null) references.add(new Reference(at(field.name()), at(field.reference()),
                                at(target), Relation.REFERENCES));
                    }
                }
            }
            for (var linked : scope.imports()) {
                references.add(new Reference(owner, at(linked.name()), at(linked.declaration()), Relation.IMPORT));
            }
            for (var definition : scope.definitions()) {
                var name = definition.name();
                var kind = definition.function() ? Kind.FUNCTION : Kind.CONSTANT;
                List<Effect> effects = definition.value() instanceof JavaBinding ? List.of(Effect.JAVA) : List.of();
                symbols.add(new Symbol(name.text(), kind, definition.type().spelling(), at(name),
                        through(name, definition.end()), owner, null, effects));
                for (var parameter : definition.parameters()) {
                    declare(parameter.name(), Kind.PARAMETER, parameter.type().spelling(), parameter.name(),
                            at(name), until(parameter.name(), definition.boundary()));
                }
                if (definition.body() != null) {
                    functionBody(at(name), definition.body(), definition.boundary());
                } else {
                    statements(at(name), definition.statements(), definition.boundary());
                    expression(at(name), definition.value());
                }
            }
            for (var endpoint : scope.endpoints()) endpoint(endpoint, owner);
            for (var job : scope.jobs()) {
                for (var definition : scope.definitions()) {
                    if (definition.name().text().equals(job.target().text())) {
                        references.add(new Reference(owner, at(job.target()), at(definition.name()), Relation.CALL));
                        break;
                    }
                }
            }
        }

        /** Indexes an endpoint symbol, its inputs, inferred effects, access policy, and body. */
        private void endpoint(Endpoint endpoint, Span owner) {
            var origin = at(endpoint.origin());
            var effects = new ArrayList<Effect>();
            if (endpoint.storage() != null) effects.add(switch (endpoint.storage()) {
                case FIND, LIST -> Effect.READ_STORAGE;
                case CREATE, UPDATE, REPLACE, DELETE -> Effect.WRITE_STORAGE;
            });
            for (var input : endpoint.inputs()) {
                var effect = switch (input.source()) {
                    case PATH -> Effect.READ_PATH;
                    case QUERY -> Effect.READ_QUERY;
                    case BODY -> Effect.READ_BODY;
                };
                if (!effects.contains(effect)) effects.add(effect);
                if (endpoint.storage() != null) continue;
                var inputAt = at(input.name());
                symbols.add(new Symbol(input.name().text(), Kind.INPUT, input.type().spelling(), inputAt, inputAt,
                        origin, until(input.name(), endpoint.boundary()), List.of(effect)));
                if (input.source() == Source.PATH) {
                    var placeholder = endpoint.path().parameters().get(input.name().text());
                    references.add(new Reference(origin, at(placeholder), inputAt, Relation.PLACEHOLDER));
                }
            }
            effects.add(Effect.RESPOND);
            String path = endpoint.name();
            Token result = endpoint.returns();
            endpointAccess.put(origin, endpoint.access());
            symbols.add(new Symbol(path, Kind.ENDPOINT, result == null ? "JSON" : result.text(), origin,
                    through(endpoint.origin(), endpoint.end()), owner, null, effects));
            if (result != null) {
                references.add(new Reference(origin, at(result), at(endpoint.responseType().name()), Relation.RETURNS));
            }
            if (endpoint.block() != null) block(origin, endpoint.block(), endpoint.responseType());
        }

        /** Indexes local bindings and list comprehension loops within a statement list. */
        private void statements(Span owner, List<Statement> statements, Token boundary) {
            for (var statement : statements) {
                switch (statement) {
                    case Local local -> {
                        var declaration = local.declaration();
                        var visibility = new Span(owner.file(), at(local.expression().last()).end(), at(boundary).start());
                        declare(declaration.name(), Kind.LOCAL, declaration.type().spelling(), local.expression().last(), owner, visibility);
                        expression(at(declaration.name()), local.expression());
                    }
                    case Loop loop -> {
                        var target = at(loop.destination().name());
                        references.add(new Reference(owner, at(loop.target()), target, Relation.APPEND));
                        var item = loop.item();
                        var visibility = new Span(owner.file(), at(loop.source().last()).end(), at(loop.boundary()).start());
                        declare(item.name(), Kind.ITERATOR, item.type().spelling(), loop.last(), target, visibility);
                        expression(at(item.name()), loop.source());
                        statements(target, loop.statements(), loop.boundary());
                        expression(target, loop.body());
                    }
                }
            }
        }

        /** Indexes an endpoint block, tracking control-flow guards across {@code match} and {@code if / else}. */
        private void block(Span owner, Block block, Shape responseType) {
            statements(owner, block.statements(), block.boundary());
            switch (block.result()) {
                case Match match -> {
                    var payload = match.payload();
                    boolean isPresent = !match.arms().containsKey("success");
                    var primaryArm = isPresent ? match.arms().get("present") : match.arms().get("success");
                    var visibility = new Span(owner.file(), at(payload.name()).end(), at(primaryArm.boundary()).start());
                    declare(payload.name(), Kind.PAYLOAD, payload.type().spelling(), payload.name(), owner, visibility);
                    payloadVariants.put(at(payload.name()), isPresent ? "present" : "success");
                    if (match.failurePayload() != null) {
                        var errPayload = match.failurePayload();
                        var failureArm = match.arms().get("failure");
                        var errVis = new Span(owner.file(), at(errPayload.name()).end(), at(failureArm.boundary()).start());
                        declare(errPayload.name(), Kind.PAYLOAD, errPayload.type().spelling(), errPayload.name(), owner, errVis);
                        payloadVariants.put(at(errPayload.name()), "failure");
                    }
                    expression(at(payload.name()), match.call());
                    var condition = through(match.call().first(), match.call().last());
                    match.arms().forEach((variant, arm) -> {
                        guards.add(new Guard(condition, variant.equals("success") || variant.equals("present"), variant));
                        block(owner, arm, responseType);
                        guards.removeLast();
                    });
                }
                case Branch branch -> {
                    expression(owner, branch.condition());
                    var condition = through(branch.condition().first(), branch.condition().last());
                    guards.add(new Guard(condition, true, null));
                    block(owner, branch.yes(), responseType);
                    guards.set(guards.size() - 1, new Guard(condition, false, null));
                    block(owner, branch.no(), responseType);
                    guards.removeLast();
                }
                case Return response -> {
                    for (var field : response.fields()) {
                        Property property = responseType == null ? null : responseType.fields().get(field.name());
                        if (property != null && response.typedSuccess()) {
                            Token target = property.name();
                            var key = field.key();
                            var site = new Span(owner.file(), new Position(key.line(), key.column() + 1),
                                    new Position(key.line(), key.column() + key.text().length() - 1));
                            var ref = new Reference(owner, site, at(target), Relation.FIELD);
                            references.add(ref);
                            var expression = field.expression();
                            responses.add(new ResponseValue(ref, through(expression.first(), expression.last()), guards));
                        }
                        expression(owner, field.expression());
                    }
                }
            }
        }

        /** Indexes a branching function body, tracking control-flow guards across {@code if / else}. */
        private void functionBody(Span owner, FunctionBody body, Token boundary) {
            statements(owner, body.statements(), boundary);
            switch (body.result()) {
                case FunctionReturn ret -> expression(owner, ret.value());
                case FunctionBranch branch -> {
                    expression(owner, branch.condition());
                    var condition = through(branch.condition().first(), branch.condition().last());
                    guards.add(new Guard(condition, true, null));
                    functionBody(owner, branch.yes(), boundary);
                    guards.set(guards.size() - 1, new Guard(condition, false, null));
                    functionBody(owner, branch.no(), boundary);
                    guards.removeLast();
                }
            }
        }

        /** Recursively indexes expression references and call sites. */
        private void expression(Span owner, Expression value) {
            switch (value) {
                case Literal ignored -> {}
                case JavaBinding ignored -> {}
                case ArrayLiteral array -> array.elements().forEach(element -> expression(owner, element));
                case ObjectLiteral object -> object.fields().forEach(field -> expression(owner, field.expression()));
                case Variable variable -> read(owner, variable.first(), variable.declaration().name());
                case Shared shared -> read(owner, shared.first(), shared.declaration().name());
                case Call call -> {
                    var ref = new Reference(owner, at(call.first()), at(call.declaration().name()), Relation.CALL);
                    references.add(ref);
                    var arguments = new ArrayList<Argument>();
                    for (int i = 0; i < call.arguments().size(); i++) {
                        var valueAt = call.arguments().get(i);
                        var parameter = call.declaration().parameters().get(i);
                        arguments.add(new Argument(at(parameter.name()), through(valueAt.first(), valueAt.last())));
                        expression(owner, valueAt);
                    }
                    calls.add(new CallSite(ref, ArgumentList.of(call.separators(), call.last()), arguments, guards));
                }
                case Join join -> join.parts().forEach(part -> expression(owner, part));
                case Arithmetic arithmetic -> {
                    expression(owner, arithmetic.left());
                    expression(owner, arithmetic.right());
                }
                case Comparison comparison -> {
                    expression(owner, comparison.left());
                    expression(owner, comparison.right());
                }
                case Not not -> expression(owner, not.operand());
                case Logical logical -> {
                    expression(owner, logical.left());
                    expression(owner, logical.right());
                }
                case Grouped grouped -> expression(owner, grouped.inner());
                case ResultLiteral literal -> expression(owner, literal.value());
                case OptionalLiteral literal -> {
                    if (literal.value() != null) expression(owner, literal.value());
                }
            }
        }

        /** Records a {@link Relation#READ} reference from {@code token} to {@code declaration}. */
        private void read(Span owner, Token token, Token declaration) {
            references.add(new Reference(owner, at(token), at(declaration), Relation.READ));
        }
    }
}
