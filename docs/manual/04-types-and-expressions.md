# Chapter 4 — Values, types and expressions

[Contents](README.md) · [Previous](03-project-structure.md) · [Next](05-functions-and-control-flow.md)

## Learning objectives

Understand Jingle's basic source rules, write typed bindings, choose appropriate value types, and reason about expressions without depending on implicit conversions.

## 4.1 The source language

Files use UTF-8 and the `.jgl` extension. One statement occupies a line; four spaces per indentation level define blocks, not braces or an `end` keyword. Blank lines and comments do not change indentation. Use `#` for comments outside strings. Identifiers are case-sensitive and begin with a letter, followed by letters, digits or underscores; reserved words cannot be used as identifiers.

Curly braces still have a purpose: they represent JSON-shaped object values, not control-flow blocks. Double-quoted strings use JSON escapes. There are no line continuations, so a long object expression stays on one line in the current language.

## 4.2 Scalars

| Type | Meaning | Example value |
| --- | --- | --- |
| `Text` | Unicode string | `"Member services"` |
| `Number` | Signed 64-bit integer | `1200` |
| `Boolean` | True or false | `true` |
| `Email` | Validated email text | `"ada@example.test"` |
| `URL` | Validated HTTP/HTTPS URL text | `"https://example.test"` |
| `Timestamp` | UTC instant, normalized | `"2026-01-01T00:00:00Z"` |
| `Decimal` | Exact plain decimal string with up to 15 integral and 4 fractional digits | `"19.9500"` |

The latter four validated scalar types use string representations in JSON and are validated in their declared contexts. An Email is not evidence of ownership of the mailbox. A URL's syntactic validity is not an authorization to fetch it. For stored fields, UUID and inline or reusable choices are also available (chapter 7).

`Number` is not a floating-point type. `Decimal` is not a general decimal arithmetic operator system: arithmetic operators operate on Number. For calculations such as money, use explicit integer minor units where appropriate (as the CRM examples do), keep rounding policy explicit, and use reviewed Java integration for computations the language cannot express safely.

## 4.3 Typed bindings and constants

The form is `let name as Type be expression`. For example, the greeting resource uses:

```jingle
let greeting as Text be "Hello, " + name
```

This is an excerpt: `name` comes from a previously declared path input. Jingle checks the expression against the declared type. Bindings cannot be arbitrarily reassigned or shadow another visible name. At top level, a shared `let` is immutable and evaluated lazily on the first valid matched request; it cannot depend on Java calls directly or transitively. Local lists can receive bounded additions in the loop form discussed in chapter 5.

## 4.4 Operators

| Expression | Meaning |
| --- | --- |
| `a + b` | Concatenate Text |
| `a plus b`, `a minus b` | Checked integer addition/subtraction |
| `a times b`, `a divided by b` | Checked integer multiplication/division |
| `a is b`, `a is not b` | Equality/inequality for matching types |
| `a is less than b`, `a is greater than b` | Strict integer comparisons |
| `a is less than or equal to b`, `a is greater than or equal to b` | Inclusive integer comparisons |
| `not a`, `a and b`, `a or b` | Boolean logic; and/or short-circuit |

Operator precedence from high to low: parentheses, text concatenation, multiply/divide, add/subtract, comparison, not, and, or. Comparisons cannot chain. Prefer parentheses around mixed arithmetic and logical expressions when the intent might be disputed.

There are no implicit conversions. A client sending JSON `"3"` does not supply a Number. An overflowing intermediate integer or division by zero fails evaluation, even if you thought the final result would fit. Integer division does not preserve fractional cents.

## 4.5 Object shapes

Use `type` to describe named response shapes. The catalog's [Summary](../examples/catalog/resources/reports/types/summary.jgl) is:

```jingle
type Summary
    has label as Text
```

A declaration `returns Summary` requires every 200 response branch to supply exactly that shape. Error returns have independent shapes. Objects can also be described inline using JSON-like property names and type expressions (e.g. `{"message": Text}`). A list can contain these objects. Type checking compares the keys and field types; object key order does not matter, whereas list order does.

Distinguish the response type above from persisted fields: `type Summary` does not create a database table. A persistent resource owns stored values and their constraints.

## 4.6 Lab: typed input versus business validation

```sh
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=2'
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=two'
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=0'
./jingle check fixtures/invalid/mixed-array.jgl
```

The first returns 200. The second is a runtime input conversion failure. The third is a valid integer but triggers the application's own 400 rule. The last is a static type error (`JGL109`) in a deliberately invalid source file.

In a copy of the greeting resource, change a local Text annotation to Number while leaving the concatenation. Check and repair by hand.

**Checkpoint:** Explain why a format-valid email, a positive number and an authorized request are three different kinds of guarantees.
