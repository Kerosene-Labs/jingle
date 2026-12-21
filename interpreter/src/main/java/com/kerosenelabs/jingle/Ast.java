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
 */
record Ast(List<Scope> scopes, Map<String, Shape> shapes) {
    sealed interface Type {
        String spelling();
        default int depth() { return 0; }
    }

    enum Scalar implements Type {
        TEXT("Text"), INTEGER("Number"), BOOLEAN("Boolean"),
        EMAIL("Email"), URL("URL"), TIMESTAMP("Timestamp"), DECIMAL("Decimal");

        private final String spelling;
        Scalar(String spelling) { this.spelling = spelling; }
        public String spelling() { return spelling; }
    }

    record ListType(Type element) implements Type {
        public String spelling() { return "List of " + element.spelling(); }
        public int depth() { return element.depth() + 1; }
    }

    record ResultType(Type success, Type failure) implements Type {
        public String spelling() { return "Result of " + success.spelling() + " or " + failure.spelling(); }
        public int depth() { return Math.max(success.depth(), failure.depth()) + 1; }
    }

    record OptionalType(Type element) implements Type {
        public String spelling() { return "Optional of " + element.spelling(); }
        public int depth() { return element.depth() + 1; }
    }

    record ObjectType(Map<String, Type> fields, int depth) implements Type {
        public String spelling() {
            var result = new StringJoiner(", ", "{", "}");
            fields.forEach((name, type) -> {
                var key = new String(JsonStringEncoder.getInstance().quoteAsString(name));
                result.add("\"" + key + "\": " + type.spelling());
            });
            return result.toString();
        }
    }

    enum Source { PATH, QUERY, BODY }
    enum Operator { EQUAL, NOT_EQUAL, LESS, GREATER, LESS_OR_EQUAL, GREATER_OR_EQUAL }
    enum LogicalOperator { AND, OR }
    enum MathOperator { PLUS, MINUS, TIMES, DIVIDED_BY }

    record Shape(Token name, Map<String, Property> fields, List<String> choices, Token end) {
        Shape(Token name, Map<String, Property> fields, Token end) {
            this(name, fields, List.of(), end);
        }
        boolean isChoice() { return !choices.isEmpty(); }
    }
    record Property(Token name, Type type) {}
    /** One name requested from another file. The path token keeps its quotes and escapes. */
    record Import(Token name, Token path) {}
    /** The imported name at its import line and at its declaration. */
    record LinkedImport(Token name, Token declaration) {}
    /** Scheduled background job declared inside a resource block. */
    record Job(String schedule, Token target, Token origin) {}

    /** The web console shows a scope marked web. Every scope keeps its API routes. */
    record Scope(Token resource, boolean web, Token end, List<LinkedImport> imports, List<Definition> definitions,
                 List<Endpoint> endpoints, Persistence.Declaration persistence, List<Job> jobs) {
        Scope(Token resource, boolean web, Token end, List<LinkedImport> imports, List<Definition> definitions,
              List<Endpoint> endpoints) {
            this(resource, web, end, imports, definitions, endpoints, null, List.of());
        }
        Scope(Token resource, boolean web, Token end, List<LinkedImport> imports, List<Definition> definitions,
              List<Endpoint> endpoints, Persistence.Declaration persistence) {
            this(resource, web, end, imports, definitions, endpoints, persistence, List.of());
        }
    }
    record Definition(Token name, List<Property> parameters, boolean function, Type type,
                      List<Statement> statements, Expression value, FunctionBody body, Token end, boolean usesJava,
                      Token boundary) {
        Definition(Token name, List<Property> parameters, boolean function, Type type,
                   List<Statement> statements, Expression value, Token end, boolean usesJava, Token boundary) {
            this(name, parameters, function, type, statements, value, null, end, usesJava, boundary);
        }
        boolean fallible() {
            return value instanceof JavaBinding binding && !binding.failures().isEmpty();
        }
    }

    /** Function body supporting local bindings and {@code if / else if / else} returning the declared type. */
    record FunctionBody(List<Statement> statements, FunctionResult result) {}
    sealed interface FunctionResult permits FunctionReturn, FunctionBranch {}
    record FunctionReturn(Expression value) implements FunctionResult {}
    record FunctionBranch(Expression condition, FunctionBody yes, FunctionBody no) implements FunctionResult {}
    record Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType, Token end,
                    Token boundary, Storage.Operation storage, String access) {
        Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType,
                 Token end, Token boundary) {
            this(path, inputs, block, origin, returns, responseType, end, boundary, null, "public");
        }
        Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType,
                 Token end, Token boundary, Storage.Operation storage) {
            this(path, inputs, block, origin, returns, responseType, end, boundary, storage, "public");
        }
        String name() { return path.method() + " " + path.template(); }
    }
    record Binding(Token name, Type type, Source source, boolean optional) {
        Binding(Token name, Type type, Source source) { this(name, type, source, false); }
    }

    record Block(List<Statement> statements, Result result, Token boundary) {}
    sealed interface Statement permits Local, Loop {}
    record Local(Property declaration, Expression expression) implements Statement {}
    record Loop(Property item, Expression source, List<Statement> statements, Expression body,
                Token target, Property destination, Token last, Token boundary) implements Statement {}
    sealed interface Result permits Branch, Match, Return {}
    record Match(Call call, Map<String, Block> arms, Property payload, Property failurePayload) implements Result {
        Match(Call call, Map<String, Block> arms, Property payload) {
            this(call, arms, payload, null);
        }
    }
    record Branch(Expression condition, Block yes, Block no) implements Result {}
    record Return(List<Field> fields, Token closingBrace, Token status) implements Result {
        boolean typedSuccess() { return status.text().equals("200") || status.text().equals("201"); }
    }
    record Field(Token key, String name, Expression expression) {}

    sealed interface Expression permits JavaBinding, ArrayLiteral, ObjectLiteral, Literal, Variable, Shared, Call,
            Join, Arithmetic, Comparison, Not, Logical, Grouped, ResultLiteral, OptionalLiteral {
        Type type();
        Token first();
        default Token last() { return first(); }
    }

    record ArrayLiteral(Token first, List<Expression> elements, ListType type, Token last) implements Expression {}
    record ObjectLiteral(Token first, List<Field> fields, ObjectType type, Token last) implements Expression {}
    record Literal(Token first, Type type, Object value) implements Expression {}
    record Variable(Token first, Property declaration) implements Expression {
        public Type type() { return declaration.type(); }
    }
    record Shared(Token first, Definition declaration) implements Expression {
        public Type type() { return declaration.type(); }
    }
    record Call(Token first, Definition declaration, List<Expression> arguments,
                List<Token> separators, Token last) implements Expression {
        public Type type() { return declaration.type(); }
    }
    record Join(List<Expression> parts) implements Expression {
        public Type type() { return Scalar.TEXT; }
        public Token first() { return parts.getFirst().first(); }
        public Token last() { return parts.getLast().last(); }
    }
    record Arithmetic(Expression left, MathOperator operator, Expression right) implements Expression {
        public Type type() { return Scalar.INTEGER; }
        public Token first() { return left.first(); }
        public Token last() { return right.last(); }
    }
    record Comparison(Expression left, Operator operator, Expression right) implements Expression {
        public Type type() { return Scalar.BOOLEAN; }
        public Token first() { return left.first(); }
        public Token last() { return right.last(); }
    }
    record Not(Token first, Expression operand) implements Expression {
        public Type type() { return Scalar.BOOLEAN; }
        public Token last() { return operand.last(); }
    }
    record Logical(Expression left, LogicalOperator operator, Expression right) implements Expression {
        public Type type() { return Scalar.BOOLEAN; }
        public Token first() { return left.first(); }
        public Token last() { return right.last(); }
    }
    record Grouped(Token first, Expression inner, Token last) implements Expression {
        public Type type() { return inner.type(); }
    }
    record ResultLiteral(Token first, boolean success, Expression value, ResultType type, Token last) implements Expression {}
    record OptionalLiteral(Token first, Expression value, OptionalType type, Token last) implements Expression {}
}
