# Chapter 5 — Functions, control flow and collections

[Contents](README.md) · [Previous](04-types-and-expressions.md) · [Next](06-rest-apis.md)

A well-designed application separates the decision it makes from the HTTP details around that decision. Jingle's helpers let you name decisions and check all the possible branches, without introducing a second object system.

## 5.1 Function declarations

Read the [catalog label helper](../examples/catalog/resources/reports/lib/labels.jgl). A function declares its return type and parameters explicitly:

```jingle
function label returns Text
    accepts name as Text
    return "Report for " + name
```

It can call other visible functions using parentheses and comma-separated positional arguments. It cannot implicitly read an endpoint's request variables. Dependencies must be passed as parameters or captured from visible immutable shared values. There is no general recursion: circular name dependencies are rejected.

Keep functions small enough to name in business terms. A reviewer should be able to follow the return expression, not infer its purpose from a name such as `handleData`.

## 5.2 Decisions and return paths

A branch is introduced with `if`; optional `else if` branches align at the same level; the final `else` covers the remaining case. An endpoint or function must produce a terminal result on every path. Read the following excerpt from the greeting example.

```jingle
if visits is less than 1
    return {"error": "Visits must be positive"} with 400
else
    return {"message": greeting, "visits": visits} with 200
```

Endpoint returns carry an HTTP status. Ordinary function returns carry their declared value type without a status. The compiler-like checker does not permit execution to simply fall past an incomplete branch.

Rather than nesting many conditions, use a sequence of clear cases with the highest-priority condition first. Evaluate boundary values on both sides of each threshold.

## 5.3 Representing recoverable failure

`Result of T or E` names a success payload type and a failure payload type. Use the success and failure variants in a function, then handle the result with an exhaustive match in the endpoint. For instance, the CRM [Deal](../examples/crm/resources/sales/deals/deal.jgl) calculates a quote with `validateQuote`, rejecting nonpositive quantities and prices.

```jingle
function validateQuote returns Result of Number or Text
    accepts seats as Number
    accepts pricePerSeatCents as Number
    if seats is less than or equal to 0 or pricePerSeatCents is less than or equal to 0
        return failure ("Seats and price per seat must be positive.")
    else
        return success (seats times pricePerSeatCents)
```

Its caller matches `on failure reason` and `on success subtotal`. The success arm computes the discount; the failure arm returns a business error. This is more explicit than a return value of -1 or an undocumented exception.

Use `Optional of T` for a value that may legitimately be absent. In the same Deal resource, `stageGuidance` returns `present (...)` for selected stages or `absent` otherwise. The endpoint matches `on present guidance` and `on absent`. Absence is not inherently an error; a particular endpoint may decide to respond with 404.

**Do not confuse three concepts:** absent optional result, failure result, and omitted optional database field. They express different contracts. Java exceptions crossing the boundary are treated separately (chapter 11).

## 5.4 Bounded collections

A list has an explicit element type: `List of Text`, `List of Number`, `List of List of Number` or an object shape. The [People](../examples/people/resources/people/person.jgl) helper demonstrates the canonical transformation:

```jingle
let greetings as List of Text be []
for each name in names
    let greeting as Text be "Hello, " + name
    add greeting to greetings
```

The source list is evaluated once. The destination is a local list declared at the appropriate loop nesting level; parameters and shared bindings cannot be used as mutable destinations. There is no arbitrary indexing or reassignment. An empty literal in a position without a binding annotation uses an explicit type annotation, like `[] as List of Text`.

The language also limits collection size, nested values, expression expansion, text size and function calls. These are runtime and checker guardrails, not a general resource quota for Java methods.

## 5.5 Lab: evaluate loops and decisions

```sh
./jingle eval docs/examples/people '/api/people?empty=false'
./jingle eval docs/examples/people '/api/people?empty=true'
```

The first response contains two objects with messages Hello, Ada and Hello, Lin; the second is an empty items list. Follow both branches manually.

Next, open the CRM Deal resource (no database needed to read it). Calculate the expected discount at 9, 10, 24, 25, 99 and 100 seats. Identify the branch at each threshold. Only run persistent CRM examples against a scratch database initialized as in chapter 15.

**Checkpoint:** Explain why a bounded loop is easier to reason about than a general while loop. List the valid observed outcomes of `validateQuote` and `stageGuidance`.
