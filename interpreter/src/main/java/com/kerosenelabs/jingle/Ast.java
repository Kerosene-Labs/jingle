package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Token;

import java.util.List;
import java.util.Map;

/**
 * Checked, source-bearing tree. Name tokens identify declarations across files and scopes.
 * A call points to its declaration, never a copy of the body. All lists are frozen at linking.
 */
record Ast(List<Scope> scopes, Map<String, Shape> shapes) {
    enum Type {
        TEXT("Text"), INTEGER("Integer"), BOOLEAN("Boolean");

        final String spelling;
        Type(String spelling) { this.spelling = spelling; }
    }
    enum Source { PATH, QUERY }
    enum Operator { EQUAL, NOT_EQUAL, LESS, GREATER }

    record Shape(Token name, Map<String, Property> fields, Token end) {}
    record Property(Token name, Type type) {}
    record Scope(Token resource, Token end, List<Definition> definitions, List<Endpoint> endpoints) {}
    record Definition(Token name, List<Property> parameters, boolean function, Type type, Expression value, Token end) {}
    record Endpoint(Route path, List<Binding> inputs, Block block, Token origin, Token returns, Shape responseType, Token end) {
        String name() { return "GET " + path.template(); }
    }
    record Binding(Token name, Type type, Source source) {}

    record Block(List<Local> locals, Result result, Token boundary) {}
    record Local(Token name, Expression expression) {}
    sealed interface Result permits Branch, Return {}
    record Branch(Expression condition, Block yes, Block no) implements Result {}
    record Return(List<Field> fields, Token closingBrace, Token status) implements Result {}
    record Field(Token key, String name, Expression expression) {}

    sealed interface Expression permits Literal, Variable, Shared, Call, Join, Comparison {
        Type type();
        Token first();
        default Token last() { return first(); }
    }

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
        public Type type() { return Type.TEXT; }
        public Token first() { return parts.getFirst().first(); }
        public Token last() { return parts.getLast().last(); }
    }
    record Comparison(Expression left, Operator operator, Expression right) implements Expression {
        public Type type() { return Type.BOOLEAN; }
        public Token first() { return left.first(); }
        public Token last() { return right.last(); }
    }
}
