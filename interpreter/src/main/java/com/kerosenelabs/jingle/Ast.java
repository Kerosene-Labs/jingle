package com.kerosenelabs.jingle;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Checked, source-bearing tree. Name tokens identify declarations across files and scopes.
 * A call points to its declaration, never a copy of the body. All lists are frozen at linking.
 * A declaration ends at its last real token. Its boundary is the DEDENT closing its block. That is placed at the next
 * token, or just past the last line at end of file.
 *
 * @param scopes checked top-level file/resource scopes in the project
 * @param shapes declared resource/model shape definitions keyed by canonical name
 */
record Ast(List<Scope> scopes, Map<String, Shape> shapes) {
    /** Type descriptor for expressions, parameters, fields, and return values. */
    sealed interface Type {
        /**
         * Returns the canonical Jingle source spelling of this type.
         *
         * @return type spelling
         */
        String spelling();

        /**
         * Returns the nesting depth of composite types (0 for scalars).
         *
         * @return type nesting depth
         */
        default int depth() { return 0; }
    }

    /** Built-in primitive and validated scalar types. */
    enum Scalar implements Type {
        TEXT("Text"), INTEGER("Number"), BOOLEAN("Boolean"),
        EMAIL("Email"), URL("URL"), TIMESTAMP("Timestamp"), DECIMAL("Decimal");

        private final String spelling;

        /**
         * Creates a scalar type with its Jingle source spelling.
         *
         * @param spelling Jingle source keyword
         */
        Scalar(String spelling) { this.spelling = spelling; }

        /**
         * Returns the Jingle source spelling for this scalar type.
         *
         * @return scalar type keyword
         */
        public String spelling() { return spelling; }
    }

    /**
     * Homogeneous list type ({@code List of T}).
     *
     * @param element element type
     */
    record ListType(Type element) implements Type {
        /**
         * Returns the Jingle spelling {@code List of <element>}.
         *
         * @return formatted list type spelling
         */
        public String spelling() { return "List of " + element.spelling(); }

        /**
         * Returns one plus the element type's nesting depth.
         *
         * @return list type depth
         */
        public int depth() { return element.depth() + 1; }
    }

    /**
     * Discriminated outcome type ({@code Result of T or E}).
     *
     * @param success value type on the success branch
     * @param failure value type on the failure branch
     */
    record ResultType(Type success, Type failure) implements Type {
        /**
         * Returns the Jingle spelling {@code Result of <success> or <failure>}.
         *
         * @return formatted result type spelling
         */
        public String spelling() { return "Result of " + success.spelling() + " or " + failure.spelling(); }

        /**
         * Returns one plus the maximum depth of the success and failure types.
         *
         * @return result type depth
         */
        public int depth() { return Math.max(success.depth(), failure.depth()) + 1; }
    }

    /**
     * Nullable/optional wrapper type ({@code Optional of T}).
     *
     * @param element wrapped value type
     */
    record OptionalType(Type element) implements Type {
        /**
         * Returns the Jingle spelling {@code Optional of <element>}.
         *
         * @return formatted optional type spelling
         */
        public String spelling() { return "Optional of " + element.spelling(); }

        /**
         * Returns one plus the element type's nesting depth.
         *
         * @return optional type depth
         */
        public int depth() { return element.depth() + 1; }
    }

    /**
     * Structural object literal type mapping field names to field types.
     *
     * @param fields ordered field types keyed by field name
     * @param depth  precomputed structural nesting depth
     */
    record ObjectType(Map<String, Type> fields, int depth) implements Type {
        /**
         * Returns a JSON-like structural spelling of all fields and their types.
         *
         * @return formatted object type spelling
         */
        public String spelling() {
            var result = new StringJoiner(", ", "{", "}");
            fields.forEach((name, type) -> {
                var key = new String(JsonStringEncoder.getInstance().quoteAsString(name));
                result.add("\"" + key + "\": " + type.spelling());
            });
            return result.toString();
        }
    }

    /** Source location from which an endpoint input binding is extracted. */
    enum Source { PATH, QUERY, BODY }

    /** Comparison operators supported in Jingle expressions. */
    enum Operator { EQUAL, NOT_EQUAL, LESS, GREATER, LESS_OR_EQUAL, GREATER_OR_EQUAL }

    /** Boolean logical operators supported in Jingle expressions. */
    enum LogicalOperator { AND, OR }

    /** Integer arithmetic operators supported in Jingle expressions. */
    enum MathOperator { PLUS, MINUS, TIMES, DIVIDED_BY }

    /**
     * Named response record {@code type} or enumerated {@code choice} declaration.
     *
     * @param name    type or choice name token
     * @param fields  declared fields keyed by name (empty for choice types)
     * @param choices allowed string choices (empty for record types)
     * @param end     last token of the declaration
     */
    record Shape(Token name, Map<String, Property> fields, List<String> choices, Token end) {
        /**
         * Creates a record {@link Shape} with no choice values.
         *
         * @param name   type name token
         * @param fields declared fields
         * @param end    last token of the declaration
         */
        Shape(Token name, Map<String, Property> fields, Token end) {
            this(name, fields, List.of(), end);
        }

        /**
         * Reports whether this shape declares a {@code choice} rather than a record {@code type}.
         *
         * @return {@code true} if this shape has choice options
         */
        boolean isChoice() { return !choices.isEmpty(); }
    }

    /**
     * Named, typed binding such as a parameter, local variable, loop item, or shape field.
     *
     * @param name declaration name token
     * @param type declared Jingle type
     */
    record Property(Token name, Type type) {}
    /**
     * One name requested from another file. The path token keeps its quotes and escapes.
     *
     * @param name imported declaration name token
     * @param path quoted path literal token
     */
    record Import(Token name, Token path) {}

    /**
     * Links an imported name at its import line to its target declaration token.
     *
     * @param name        import statement identifier token
     * @param declaration resolved declaration token in the target file
     */
    record LinkedImport(Token name, Token declaration) {}

    /**
     * Scheduled background job declared inside a resource block.
     *
     * @param schedule normalized interval or cron schedule string
     * @param target   zero-argument target function token
     * @param origin   {@code every} or {@code schedule} keyword token
     */
    record Job(String schedule, Token target, Token origin) {}

    /**
     * A resource or standalone module scope. {@code web} controls whether the web console shows the
     * resource; every scope keeps its API routes.
     *
     * @param resource    resource name token, or {@code null} for standalone files
     * @param web         whether the resource is marked {@code web}
     * @param end         last token of the resource header
     * @param imports     linked file imports
     * @param definitions top-level constants, functions, and Java bindings
     * @param endpoints   declared and generated endpoints
     * @param persistence persistent resource declaration, or {@code null}
     * @param jobs        scheduled background jobs
     */
    record Scope(Token resource, boolean web, Token end, List<LinkedImport> imports, List<Definition> definitions,
                 List<Endpoint> endpoints, Persistence.Declaration persistence, List<Job> jobs) {
        /**
         * Creates a scope without persistence metadata or scheduled jobs.
         *
         * @param resource    resource name token, or {@code null} for standalone files
         * @param web         whether the resource is marked {@code web}
         * @param end         last token of the resource header
         * @param imports     linked file imports
         * @param definitions top-level constants and functions
         * @param endpoints   declared endpoints
         */
        Scope(Token resource, boolean web, Token end, List<LinkedImport> imports, List<Definition> definitions,
              List<Endpoint> endpoints) {
            this(resource, web, end, imports, definitions, endpoints, null, List.of());
        }

        /**
         * Creates a scope without scheduled jobs.
         *
         * @param resource    resource name token, or {@code null} for standalone files
         * @param web         whether the resource is marked {@code web}
         * @param end         last token of the resource header
         * @param imports     linked file imports
         * @param definitions top-level constants and functions
         * @param endpoints   declared endpoints
         * @param persistence persistent resource declaration, or {@code null}
         */
        Scope(Token resource, boolean web, Token end, List<LinkedImport> imports, List<Definition> definitions,
              List<Endpoint> endpoints, Persistence.Declaration persistence) {
            this(resource, web, end, imports, definitions, endpoints, persistence, List.of());
        }
    }

    /**
     * Top-level shared constant, Jingle function, or Java-bound function declaration.
     *
     * @param name       declaration name token
     * @param parameters parameter declarations (empty for shared constants)
     * @param function   {@code true} for a function, {@code false} for a shared constant
     * @param type       declared value or return type
     * @param statements body statements for simple functions (empty when {@code body} is present)
     * @param value      return expression or Java binding for simple functions/constants
     * @param body       branching function body, or {@code null} for expression-valued definitions
     * @param end        last real token of the definition
     * @param usesJava   whether the definition invokes a Java binding
     * @param boundary   closing {@code DEDENT} boundary token
     */
    record Definition(Token name, List<Property> parameters, boolean function, Type type,
                      List<Statement> statements, Expression value, FunctionBody body, Token end, boolean usesJava,
                      Token boundary) {
        /**
         * Creates a simple expression-valued definition without a branching {@link FunctionBody}.
         *
         * @param name       declaration name token
         * @param parameters parameter declarations
         * @param function   {@code true} for a function
         * @param type       declared value or return type
         * @param statements body statements
         * @param value      return or constant expression
         * @param end        last real token of the definition
         * @param usesJava   whether the definition invokes a Java binding
         * @param boundary   closing {@code DEDENT} boundary token
         */
        Definition(Token name, List<Property> parameters, boolean function, Type type,
                   List<Statement> statements, Expression value, Token end, boolean usesJava, Token boundary) {
            this(name, parameters, function, type, statements, value, null, end, usesJava, boundary);
        }

        /**
         * Reports whether this definition wraps a Java binding that declares mapped failure variants.
         *
         * @return {@code true} if the binding can fail into {@code match} arms
         */
        boolean fallible() {
            return value instanceof JavaBinding binding && !binding.failures().isEmpty();
        }
    }

    /**
     * Function body supporting local bindings and {@code if / else if / else} returning the declared type.
     *
     * @param statements statements executed before {@code result}
     * @param result     terminal return expression or conditional branch
     */
    record FunctionBody(List<Statement> statements, FunctionResult result) {}
    /** Terminal node of a {@link FunctionBody}. */
    sealed interface FunctionResult permits FunctionReturn, FunctionBranch {}

    /**
     * Direct return expression at the end of a {@link FunctionBody}.
     *
     * @param value returned expression
     */
    record FunctionReturn(Expression value) implements FunctionResult {}

    /**
     * Conditional {@code if / else} branch inside a {@link FunctionBody}.
     *
     * @param condition boolean guard expression
     * @param yes       branch evaluated when {@code condition} is {@code true}
     * @param no        branch evaluated when {@code condition} is {@code false}
     */
    record FunctionBranch(Expression condition, FunctionBody yes, FunctionBody no) implements FunctionResult {}

    /**
     * Checked HTTP endpoint declaration (either Jingle-implemented or persistence-backed).
     *
     * @param path         parsed route template and HTTP method
     * @param inputs       declared path, query, and body bindings
     * @param block        executable endpoint body, or {@code null} for persistence endpoints
     * @param origin       {@code endpoint} keyword or persistence token
     * @param returns      response type token, or {@code null} when untyped
     * @param responseType resolved response {@link Shape}, or {@code null} when untyped
     * @param end          last real token of the endpoint
     * @param boundary     closing {@code DEDENT} boundary token
     * @param storage      storage operation for synthetic persistence endpoints, or {@code null}
     * @param access       normalized access rule ({@code "public"}, {@code "authenticated"}, or {@code "role:<name>"})
     */
    record Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType, Token end,
                    Token boundary, Storage.Operation storage, String access) {
        /**
         * Creates a public non-persistent endpoint.
         *
         * @param path         parsed route template
         * @param inputs       declared bindings
         * @param block        endpoint body block
         * @param origin       origin token
         * @param returns      response type token, or {@code null}
         * @param responseType resolved response shape, or {@code null}
         * @param end          last real token
         * @param boundary     closing boundary token
         */
        Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType,
                 Token end, Token boundary) {
            this(path, inputs, block, origin, returns, responseType, end, boundary, null, "public");
        }

        /**
         * Creates a public endpoint with an optional persistence operation.
         *
         * @param path         parsed route template
         * @param inputs       declared bindings
         * @param block        endpoint body block, or {@code null}
         * @param origin       origin token
         * @param returns      response type token, or {@code null}
         * @param responseType resolved response shape, or {@code null}
         * @param end          last real token
         * @param boundary     closing boundary token
         * @param storage      persistence operation, or {@code null}
         */
        Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType,
                 Token end, Token boundary, Storage.Operation storage) {
            this(path, inputs, block, origin, returns, responseType, end, boundary, storage, "public");
        }

        /**
         * Returns the human-readable endpoint identifier ({@code METHOD /template}).
         *
         * @return formatted endpoint name
         */
        String name() { return path.method() + " " + path.template(); }
    }

    /**
     * Endpoint input declaration extracted from path, query, or JSON body.
     *
     * @param name     input name token
     * @param type     declared Jingle type
     * @param source   input source
     * @param optional whether the input may be omitted
     */
    record Binding(Token name, Type type, Source source, boolean optional) {
        /**
         * Creates a required endpoint input binding.
         *
         * @param name   input name token
         * @param type   declared Jingle type
         * @param source input source
         */
        Binding(Token name, Type type, Source source) { this(name, type, source, false); }
    }

    /**
     * Sequence of statements ending in a control-flow or HTTP {@link Result}.
     *
     * @param statements statements executed in order
     * @param result     terminal branch, match, or return
     * @param boundary   closing {@code DEDENT} boundary token
     */
    record Block(List<Statement> statements, Result result, Token boundary) {}

    /** Executable statement inside a block, function, or loop. */
    sealed interface Statement permits Local, Loop {}

    /**
     * Local variable binding ({@code let name be expr}).
     *
     * @param declaration bound variable name and inferred type
     * @param expression  initializer expression
     */
    record Local(Property declaration, Expression expression) implements Statement {}

    /**
     * List comprehension loop ({@code for each item in source ... add expr to target}).
     *
     * @param item        loop element variable declaration
     * @param source      list expression iterated over
     * @param statements  per-element local statements
     * @param body        element expression appended to {@code destination}
     * @param target      target variable token at the {@code to} clause
     * @param destination resolved target list variable declaration
     * @param last        last token of the loop body
     * @param boundary    closing {@code DEDENT} boundary token
     */
    record Loop(Property item, Expression source, List<Statement> statements, Expression body,
                Token target, Property destination, Token last, Token boundary) implements Statement {}

    /** Terminal outcome of an endpoint {@link Block}. */
    sealed interface Result permits Branch, Match, Return {}

    /**
     * Pattern match over a {@code Result}, {@code Optional}, or fallible Java call.
     *
     * @param call           matched call expression
     * @param arms           arm blocks keyed by variant or {@code success}/{@code failure}/{@code present}/{@code absent}
     * @param payload        bound payload variable for {@code success} or {@code present}
     * @param failurePayload bound payload variable for {@code failure}, or {@code null}
     */
    record Match(Call call, Map<String, Block> arms, Property payload, Property failurePayload) implements Result {
        /**
         * Creates a match node without a separate failure payload variable.
         *
         * @param call    matched call expression
         * @param arms    arm blocks keyed by branch name
         * @param payload bound payload variable
         */
        Match(Call call, Map<String, Block> arms, Property payload) {
            this(call, arms, payload, null);
        }
    }

    /**
     * Conditional endpoint branch ({@code if ... else ...}).
     *
     * @param condition boolean condition expression
     * @param yes       block executed when true
     * @param no        block executed when false
     */
    record Branch(Expression condition, Block yes, Block no) implements Result {}

    /**
     * HTTP JSON response return ({@code return status with { ... }}).
     *
     * @param fields       ordered JSON response fields
     * @param closingBrace closing brace token for missing-field diagnostics
     * @param status       HTTP status code integer token
     */
    record Return(List<Field> fields, Token closingBrace, Token status) implements Result {
        /**
         * Reports whether this return uses a typed success status ({@code 200} or {@code 201}).
         *
         * @return {@code true} for {@code 200} or {@code 201}
         */
        boolean typedSuccess() { return status.text().equals("200") || status.text().equals("201"); }
    }

    /**
     * Key-value field inside an object literal or JSON response return.
     *
     * @param key        quoted key token
     * @param name       decoded field name
     * @param expression value expression
     */
    record Field(Token key, String name, Expression expression) {}

    /** Checked expression node carrying its static Jingle {@link Type} and source token bounds. */
    sealed interface Expression permits JavaBinding, ArrayLiteral, ObjectLiteral, Literal, Variable, Shared, Call,
            Join, Arithmetic, Comparison, Not, Logical, Grouped, ResultLiteral, OptionalLiteral {
        /**
         * Returns the statically checked Jingle type of this expression.
         *
         * @return expression type
         */
        Type type();

        /**
         * Returns the first source token of this expression.
         *
         * @return leading token
         */
        Token first();

        /**
         * Returns the last source token of this expression.
         *
         * @return trailing token
         */
        default Token last() { return first(); }
    }

    /**
     * Array literal expression ({@code [ ... ]}).
     *
     * @param first    opening {@code [} token
     * @param elements element expressions
     * @param type     checked list type
     * @param last     closing {@code ]} token
     */
    record ArrayLiteral(Token first, List<Expression> elements, ListType type, Token last) implements Expression {}

    /**
     * Object literal expression ({@code { ... }}).
     *
     * @param first  opening brace token
     * @param fields field entries
     * @param type   checked structural object type
     * @param last   closing brace token
     */
    record ObjectLiteral(Token first, List<Field> fields, ObjectType type, Token last) implements Expression {}

    /**
     * Scalar literal expression (text, number, boolean, or validated string scalar).
     *
     * @param first literal token
     * @param type  checked scalar type
     * @param value normalized runtime literal value
     */
    record Literal(Token first, Type type, Object value) implements Expression {}

    /**
     * Local variable, parameter, input, or payload reference.
     *
     * @param first       reference token
     * @param declaration target variable declaration
     */
    record Variable(Token first, Property declaration) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return declaration.type(); }
    }

    /**
     * Reference to a top-level shared constant definition.
     *
     * @param first       reference token
     * @param declaration target shared constant definition
     */
    record Shared(Token first, Definition declaration) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return declaration.type(); }
    }

    /**
     * Function call expression.
     *
     * @param first       function name token
     * @param declaration target function definition
     * @param arguments   argument expressions
     * @param separators  opening {@code (} and {@code ,} tokens for diagnostics
     * @param last        closing {@code )} token
     */
    record Call(Token first, Definition declaration, List<Expression> arguments,
                List<Token> separators, Token last) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return declaration.type(); }
    }

    /**
     * Text concatenation expression ({@code a + b}).
     *
     * @param parts flattened text expressions to concatenate
     */
    record Join(List<Expression> parts) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return Scalar.TEXT; }
        /** {@inheritDoc} */
        public Token first() { return parts.getFirst().first(); }
        /** {@inheritDoc} */
        public Token last() { return parts.getLast().last(); }
    }

    /**
     * Integer arithmetic expression.
     *
     * @param left     left operand
     * @param operator arithmetic operator
     * @param right    right operand
     */
    record Arithmetic(Expression left, MathOperator operator, Expression right) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return Scalar.INTEGER; }
        /** {@inheritDoc} */
        public Token first() { return left.first(); }
        /** {@inheritDoc} */
        public Token last() { return right.last(); }
    }

    /**
     * Relational or equality comparison expression.
     *
     * @param left     left operand
     * @param operator comparison operator
     * @param right    right operand
     */
    record Comparison(Expression left, Operator operator, Expression right) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return Scalar.BOOLEAN; }
        /** {@inheritDoc} */
        public Token first() { return left.first(); }
        /** {@inheritDoc} */
        public Token last() { return right.last(); }
    }

    /**
     * Logical negation expression ({@code not operand}).
     *
     * @param first   {@code not} keyword token
     * @param operand boolean operand expression
     */
    record Not(Token first, Expression operand) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return Scalar.BOOLEAN; }
        /** {@inheritDoc} */
        public Token last() { return operand.last(); }
    }

    /**
     * Short-circuit boolean expression ({@code and} / {@code or}).
     *
     * @param left     left boolean operand
     * @param operator logical operator
     * @param right    right boolean operand
     */
    record Logical(Expression left, LogicalOperator operator, Expression right) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return Scalar.BOOLEAN; }
        /** {@inheritDoc} */
        public Token first() { return left.first(); }
        /** {@inheritDoc} */
        public Token last() { return right.last(); }
    }

    /**
     * Parenthesized expression preserving source boundaries.
     *
     * @param first opening {@code (} token
     * @param inner enclosed expression
     * @param last  closing {@code )} token
     */
    record Grouped(Token first, Expression inner, Token last) implements Expression {
        /** {@inheritDoc} */
        public Type type() { return inner.type(); }
    }

    /**
     * {@code Result} value constructor ({@code success(x)} or {@code failure(x)}).
     *
     * @param first   constructor keyword token
     * @param success {@code true} for {@code success}, {@code false} for {@code failure}
     * @param value   wrapped payload expression
     * @param type    resolved {@link ResultType}
     * @param last    closing {@code )} token
     */
    record ResultLiteral(Token first, boolean success, Expression value, ResultType type, Token last) implements Expression {}

    /**
     * {@code Optional} value constructor ({@code present(x)} or {@code absent}).
     *
     * @param first constructor keyword token
     * @param value wrapped value expression, or {@code null} for {@code absent}
     * @param type  resolved {@link OptionalType}
     * @param last  closing {@code )} or {@code absent} token
     */
    record OptionalLiteral(Token first, Expression value, OptionalType type, Token last) implements Expression {}
}
