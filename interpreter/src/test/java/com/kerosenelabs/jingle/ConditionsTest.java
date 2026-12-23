package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests inclusive ordered comparisons, boolean logical operators and precedence,
 * short-circuit evaluation, {@code else if} chains, semantic guards, and invalid
 * condition syntax/type rejection.
 */
class ConditionsTest {

    /**
     * Verifies {@code is less than or equal to} and {@code is greater than or equal to}
     * at boundary values below, equal to, and above the threshold.
     *
     * @param value input number passed as query parameter {@code n}
     * @param le    expected result of {@code n is less than or equal to 10}
     * @param ge    expected result of {@code n is greater than or equal to 10}
     */
    @ParameterizedTest
    @CsvSource({
            "0, true, false",
            "10, true, true",
            "20, false, true"
    })
    void supportsInclusiveOrderedComparisons(int value, boolean le, boolean ge) {
        var program = Program.parse("""
                endpoint GET "/check"
                    allow public
                    accepts n as Number from query
                    let le as Boolean be n is less than or equal to 10
                    let ge as Boolean be n is greater than or equal to 10
                    return {"le": le, "ge": ge} with 200
                """);
        var body = program.evaluate("/api/check?n=" + value).response().body();
        assertEquals(le, body.get("le"));
        assertEquals(ge, body.get("ge"));
    }

    /**
     * Verifies precedence ({@code not} tighter than {@code and} tighter than {@code or}),
     * parenthesized grouping, negated disjunction, and double negation.
     */
    @Test
    void supportsLogicalOperatorsPrecedenceAndGrouping() {
        var program = Program.parse("""
                endpoint GET "/logic"
                    allow public
                    accepts a as Boolean from query
                    accepts b as Boolean from query
                    accepts c as Boolean from query
                    let prec as Boolean be a or b and not c
                    let grouped as Boolean be (a or b) and not c
                    let negated as Boolean be not (a or b)
                    let dbl as Boolean be not not a
                    return {"prec": prec, "grouped": grouped, "negated": negated, "dbl": dbl} with 200
                """);
        var body = program.evaluate("/api/logic?a=true&b=false&c=true").response().body();
        assertEquals(true, body.get("prec"));
        assertEquals(false, body.get("grouped"));
        assertEquals(false, body.get("negated"));
        assertEquals(true, body.get("dbl"));
    }

    /**
     * Verifies that {@code and} and {@code or} short-circuit and do not invoke a
     * right-hand function that would otherwise trigger a text-expansion failure.
     */
    @Test
    void shortCircuitsAndAndOr() {
        var program = Program.parse("""
                let big as Text be "aaaaaaaaaa"
                function boom returns Boolean
                    accepts s as Text
                    let a as Text be s + s + s + s + s + s + s + s + s + s
                    let b as Text be a + a + a + a + a + a + a + a + a + a
                    let c as Text be b + b + b + b + b + b + b + b + b + b
                    let d as Text be c + c + c + c + c + c + c + c + c + c
                    let e as Text be d + d + d + d + d + d + d + d + d + d
                    let f as Text be e + e + e + e + e + e + e + e + e + e
                    return f is ""
                endpoint GET "/sc"
                    allow public
                    accepts flag as Boolean from query
                    let andRes as Boolean be flag and boom(big)
                    let orRes as Boolean be (not flag) or boom(big)
                    return {"andRes": andRes, "orRes": orRes} with 200
                """);
        var body = program.evaluate("/api/sc?flag=false").response().body();
        assertEquals(false, body.get("andRes"));
        assertEquals(true, body.get("orRes"));
    }

    /**
     * Verifies multi-branch {@code if} / {@code else if} / {@code else} chains in both
     * functions and endpoints across all classification ranges.
     *
     * @param value    input number passed as query parameter {@code n}
     * @param expected expected branch label returned by both endpoint and function
     */
    @ParameterizedTest
    @CsvSource({
            "-5, negative",
            "0, zero",
            "5, small",
            "50, medium",
            "500, large"
    })
    void supportsElseIfChainsInEndpointsAndFunctions(int value, String expected) {
        var program = Program.parse("""
                function classify returns Text
                    accepts n as Number
                    if n is less than 0
                        let label as Text be "negative"
                        return label
                    else if n is 0
                        return "zero"
                    else if n is greater than or equal to 1 and n is less than or equal to 10
                        return "small"
                    else if n is less than 100
                        return "medium"
                    else
                        return "large"
                endpoint GET "/grade"
                    allow public
                    accepts n as Number from query
                    if n is less than 0
                        return {"endpoint": "negative", "fn": classify(n)} with 200
                    else if n is 0
                        return {"endpoint": "zero", "fn": classify(n)} with 200
                    else if n is less than or equal to 10
                        return {"endpoint": "small", "fn": classify(n)} with 200
                    else if n is less than 100
                        return {"endpoint": "medium", "fn": classify(n)} with 200
                    else
                        return {"endpoint": "large", "fn": classify(n)} with 200
                """);
        var body = program.evaluate("/api/grade?n=" + value).response().body();
        assertEquals(expected, body.get("endpoint"));
        assertEquals(expected, body.get("fn"));
    }

    /**
     * Verifies that shared boolean declarations accept compound conditions and that
     * {@code equal} remains usable as an ordinary identifier outside comparison phrases.
     */
    @Test
    void supportsSharedConditionInitializersAndContextualEqualIdentifier() {
        var program = Program.parse("""
                let equal as Boolean be (1 is less than or equal to 2) and not (3 is greater than or equal to 4)
                let fallback as Boolean be false or equal
                endpoint GET "/shared"
                    allow public
                    return {"equal": equal, "fallback": fallback} with 200
                """);
        var body = program.evaluate("/api/shared").response().body();
        assertEquals(true, body.get("equal"));
        assertEquals(true, body.get("fallback"));
    }

    /**
     * Verifies that {@link SemanticModel} records symbols and references for functions
     * containing chained {@code if} / {@code else if} / {@code else} branches.
     */
    @Test
    void buildsSemanticGuardsForFunctionBranches() {
        var program = Program.parse("""
                function clampLabel returns Text
                    accepts n as Number
                    if n is less than 0
                        return "low"
                    else if n is greater than 10
                        return "high"
                    else
                        return "ok"
                endpoint GET "/c"
                    allow public
                    accepts n as Number from query
                    return {"label": clampLabel(n)} with 200
                """);
        var model = SemanticModel.of(program);
        assertFalse(model.symbols().isEmpty());
        assertFalse(model.references().isEmpty());
    }

    /**
     * Verifies that non-boolean logical operands, ordered comparisons on {@code Text},
     * malformed comparison syntax, unclosed parentheses, and mismatched branch return
     * types are rejected with {@link SourceError}.
     */
    @Test
    void rejectsInvalidConditionTypesAndSyntax() {
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Boolean be 1 and true
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Boolean be true or "nope"
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Boolean be not 5
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Boolean be "a" is less than or equal to "b"
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Boolean be 1 is less than or 2
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Boolean be (true and false
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                function bad returns Text
                    accepts n as Number
                    if n is 0
                        return "zero"
                    else
                        return 42
                endpoint GET "/bad"
                    allow public
                    return {"v": bad(0)} with 200
                """));
    }
}
