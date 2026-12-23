# Chapter 1 — The Jingle mental model

[Contents](README.md) · [Next: Your first project](02-first-project.md)

## Learning objectives

By the end of this chapter, you should be able to explain why Jingle is interpreted, distinguish an application resource from a Java class, and identify the responsibilities supplied by the framework rather than the application author.

## 1.1 A framework expressed as a language

A conventional web application asks the developer to assemble a stack: a router, controller, validation, serialization, storage, authentication, and perhaps a frontend. Many applications implement the same infrastructure repeatedly. In Jingle, these concerns are built into the application model. A resource is the unit of application structure; a declaration communicates the intent behind the API or stored data.

Jingle is code because a program can calculate, branch, call helpers and produce a result. It is also configuration-like because declaring a persistent resource or adding an access rule tells the framework what behavior to provide. The developer does not need to write a Java class for every table, endpoint, or browser form.

Consider this excerpt from the [catalog report](../examples/catalog/resources/reports/report.jgl):

```jingle
web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

The two imports above that excerpt supply the helper and the response type. Read it top to bottom: display this resource in the console; expose a GET endpoint; the endpoint is public; require a path value of type Text; construct a JSON response matching Summary. A domain reviewer can recognize much of the contract without understanding Java.

## 1.2 The application lifecycle

```mermaid
flowchart TD
    A[".jgl source and project layout"] --> B["Scan and parse"]
    B --> C["Link names, check types, routes and shape"]
    C --> D["Checked Program"]
    D --> E["Interpreter and HTTP runtime"]
    D --> F["Semantic model / analysis"]
    E --> G["REST, persistence and generated console"]
    F --> H["CLI, LSP and MCP"]
```

At load time, Jingle resolves declarations and validates their relationships. At request time, the interpreter evaluates the checked program, not generated Java source. A request receives isolated evaluation state. The Java runtime handles the transport, storage adapters and user-facing interface. Read-only development tools examine the same checked source without executing request handlers.

| Concern | Jingle author | Framework |
| --- | --- | --- |
| API | Declare path, method, inputs and response | Match route, bind inputs, serialize result |
| Storage | Declare fields, relationships and allowed operations | Manage schema, generated CRUD and transactions for writes |
| Permissions | Declare access rules | Resolve caller and enforce rule |
| Browser | Opt into the web console | Derive forms, tables and record drawers |
| Business logic | Write checked expressions and helpers | Evaluate and enforce language limits |
| Integration | Explicitly declare Java methods | Link and invoke permitted signatures |

A Jingle file is not a template for arbitrary Java generation. There is no application bytecode build or Java export stage. The framework must be running to understand its language.

## 1.3 Why static checking matters even in an interpreter

Static typing and interpretation are independent choices. A checked interpreted language can reject a mistyped response, unresolved import, ambiguous route or missing return before accepting requests. The system still validates actual incoming data at runtime because it cannot know what a client will send.

An important consequence: passing a check is necessary but insufficient. The checker can know that a quantity is a Number; only a domain rule can know whether zero is legitimate. The checker can find a declared role; it cannot determine whether that role reflects the organization's real approval policy.

## 1.4 Deliberate constraints

Jingle has explicit imports, typed bindings, limited local list mutation, no unrestricted recursion, and bounded evaluation. It does not aim to offer every JVM language feature. For complex integrations, a developer can use Java methods through a narrow, statically checked bridge. That bridge remains a trust boundary: imported Java runs with the JVM process's privileges.

These constraints favor readable, predictable instructions over cleverness. If you are tempted to reproduce a general-purpose class hierarchy in Jingle, consider whether the behavior belongs in a resource, a private helper, or a reviewed Java library.

## 1.5 Reviewability as a design discipline

Think of three levels of understanding:

1. **The declaration:** Which route is exposed? Which inputs are accepted? Who may call it?
2. **The behavior:** Which conditions change the result? Which helpers or effects are reachable?
3. **The observed outcome:** Does evaluating real boundary cases demonstrate the intended rule?

Jingle's semantic analysis can trace references and effects, but it is not a proof of business correctness. Neither is English-like syntax. A domain reviewer should be able to read the essential rule; a software engineer must still verify security, persistence, integrations and runtime behavior.

## Lab: read before running

Open the [greeting resource](../examples/greeting/resources/greetings/greeting.jgl). Before using an agent or running the example, write down its route, caller, required inputs, success result and business rejection. Then locate the line that causes the rejection.

You have just reviewed a complete piece of executable business behavior. In the next chapter, you will run it yourself.

**Checkpoint:** Explain why a resource using `web` is not necessarily public, and why a successful type check does not guarantee the business rule is right.
