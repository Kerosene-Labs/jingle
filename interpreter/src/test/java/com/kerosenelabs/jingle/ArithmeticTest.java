package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests integer arithmetic operators ({@code plus}, {@code minus}, {@code times},
 * {@code divided by}), operator precedence, runtime overflow/division-by-zero safety,
 * and compile-time operand type checking.
 */
class ArithmeticTest {

    /**
     * Verifies that {@code plus}, {@code minus}, {@code times}, and {@code divided by}
     * compute exact 64-bit integer results across positive, negative, and zero operands.
     *
     * @param a    the left operand passed via query parameter
     * @param b    the right operand passed via query parameter
     * @param sum  expected value of {@code a plus b}
     * @param diff expected value of {@code a minus b}
     * @param prod expected value of {@code a times b}
     * @param quot expected value of {@code a divided by b}
     */
    @ParameterizedTest
    @CsvSource({
            "10, 4, 14, 6, 40, 2",
            "-3, 2, -1, -5, -6, -1",
            "0, 5, 5, -5, 0, 0"
    })
    void computesPlusMinusTimesAndDividedBy(int a, int b, long sum, long diff, long prod, long quot) {
        var program = Program.parse("""
                endpoint GET "/math"
                    allow public
                    accepts a as Number from query
                    accepts b as Number from query
                    return {"sum": a plus b, "diff": a minus b, "prod": a times b, "quot": a divided by b} with 200
                """);
        var body = program.evaluate("/api/math?a=" + a + "&b=" + b).response().body();
        assertEquals(sum, body.get("sum"));
        assertEquals(diff, body.get("diff"));
        assertEquals(prod, body.get("prod"));
        assertEquals(quot, body.get("quot"));
    }

    /**
     * Verifies standard arithmetic precedence, parenthesized grouping, and interaction
     * with equality comparisons and logical {@code and}.
     */
    @Test
    void respectsPrecedenceAndParentheses() {
        var program = Program.parse("""
                endpoint GET "/prec"
                    allow public
                    let a as Number be 2 plus 3 times 4
                    let b as Number be (2 plus 3) times 4
                    let c as Number be 20 minus 12 divided by 4
                    let d as Boolean be 2 plus 3 is 5 and 10 divided by 2 is 5
                    return {"a": a, "b": b, "c": c, "d": d} with 200
                """);
        var body = program.evaluate("/api/prec").response().body();
        assertEquals(14L, body.get("a"));
        assertEquals(20L, body.get("b"));
        assertEquals(17L, body.get("c"));
        assertEquals(true, body.get("d"));
    }

    /**
     * Verifies that division by zero returns HTTP 400 with code {@code division_by_zero}
     * and signed 64-bit overflow returns HTTP 400 with code {@code number_overflow}.
     */
    @Test
    void handlesDivisionByZeroAndOverflowSafely() {
        var program = Program.parse("""
                endpoint GET "/div"
                    allow public
                    accepts a as Number from query
                    accepts b as Number from query
                    return {"q": a divided by b} with 200
                endpoint GET "/add"
                    allow public
                    accepts a as Number from query
                    accepts b as Number from query
                    return {"s": a plus b} with 200
                """);

        var divZero = program.evaluate("/api/div?a=10&b=0");
        assertEquals(400, divZero.response().status());
        assertEquals("division_by_zero", divZero.failure().code());

        var overflow = program.evaluate("/api/add?a=9223372036854775807&b=1");
        assertEquals(400, overflow.response().status());
        assertEquals("number_overflow", overflow.failure().code());
    }

    /**
     * Verifies that non-{@code Number} operands and the malformed {@code divided}
     * operator (missing {@code by}) are rejected at parse time with {@link SourceError}.
     */
    @Test
    void rejectsNonNumberArithmeticOperands() {
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Number be "hi" plus 1
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Number be 1 times true
                    return {"x": x} with 200
                """));
        assertThrows(SourceError.class, () -> Program.parse("""
                endpoint GET "/bad"
                    allow public
                    let x as Number be 10 divided 2
                    return {"x": x} with 200
                """));
    }
}
