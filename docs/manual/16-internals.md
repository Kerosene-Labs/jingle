# Chapter 16 — Inside Jingle

[Contents](README.md) · [Previous: CRM capstone](15-capstone.md) · [Next: Desk reference](appendix-a-reference.md)

Application developers work with resource declarations. Framework developers maintain the infrastructure that makes those declarations meaningful. The architecture intentionally separates language semantics from execution transports and infrastructure.

## 16.1 Source-to-runtime lifecycle

At a high level, a project is discovered and loaded, its source is lexed and parsed, declarations and types are resolved, the checked program and semantic information are produced, and the runtime serves an application using those contracts.

```text
project files + config + dependencies
              |
       syntax and project loading
              |
       checking / semantic model
              |
          checked program
          /      |       \
      analysis  eval      runtime
        |                 /    \
      LSP/MCP         HTTPS     storage
                          |
                    generated UI
```

The arrows summarize responsibilities rather than every Maven dependency. The interpreter evaluates checked language structures. It is not responsible for implementing an HTTP server or a JDBC database.

## 16.2 Module map

The root [pom.xml](../../pom.xml) is the actual Maven reactor definition. At this edition's baseline it contains thirteen modules:

| Module | Responsibility |
| --- | --- |
| [syntax](../../syntax/) | Language syntax and source representation |
| [interpreter](../../interpreter/) | Checking, type system, evaluation and semantic facts |
| [formatter](../../formatter/) | Canonical source formatting |
| [ui](../../ui/) | Server-rendered web console and assets |
| [dependencies](../../dependencies/) | Project dependency resolution and locking |
| [project](../../project/) | Project layout, configuration, scaffold and loading |
| [analysis](../../analysis/) | Static reports, impact tracing and semantic tooling |
| [jsonrpc](../../jsonrpc/) | Common JSON-RPC protocol infrastructure |
| [mcp](../../mcp/) | Read-only model context tools |
| [lsp](../../lsp/) | Language server, editor overlays and semantic operations |
| [orm](../../orm/) | JDBC schema handling, persistence and audit |
| [runtime](../../runtime/) | HTTPS listener, routing, auth, OpenAPI, jobs, live reload |
| [cli](../../cli/) | Command dispatch and packaged executable |

The interpreter depends on language syntax and JSON support, and has no HTTP or database transport dependency. The runtime uses Kindling, the CLI uses Arg, and the persistence implementation uses jOOQ and JDBC. The deployment uses the single shaded JAR produced by the CLI module. Consult the reactor and module POMs for exact dependency versions and edges; those are more authoritative than diagrams.

## 16.3 Follow an endpoint

Study the following source entry points at the repository baseline:

- [Main](../../cli/src/main/java/com/kerosenelabs/jingle/Main.java) connects command-line operations to project loading and runtime actions.
- [ProjectConfig](../../project/src/main/java/com/kerosenelabs/jingle/project/ProjectConfig.java) describes application configuration.
- [Program](../../interpreter/src/main/java/com/kerosenelabs/jingle/Program.java) represents evaluation of the checked program.
- [SemanticModel](../../interpreter/src/main/java/com/kerosenelabs/jingle/SemanticModel.java) records immutable semantic facts about symbols, references, calls, guards, access and effects.
- [LocalServer](../../runtime/src/main/java/com/kerosenelabs/jingle/LocalServer.java) connects the HTTP boundary to the application.
- [JobScheduler](../../runtime/src/main/java/com/kerosenelabs/jingle/JobScheduler.java) manages scheduling during service execution.
- [StaticAnalysis](../../analysis/src/main/java/com/kerosenelabs/jingle/analysis/StaticAnalysis.java) and [SemanticTools](../../analysis/src/main/java/com/kerosenelabs/jingle/analysis/SemanticTools.java) support inspection and semantic operations.

Follow an actual request from listener to route and input decoding, access evaluation, interpreter or generated storage operation, and response rendering. For a persistent write, find the audit transaction. For a Java call, locate the declared method binding and exception translation. For a formatted editor document, follow the formatter path rather than coupling it to runtime code.

Semantic effects distinguish request input, response, Java and storage effects. The graph is a powerful foundation for review tools but does not observe arbitrary consequences inside Java or outside the process.

## 16.4 Extend the framework without breaking reviewability

Before adding a language feature, define its source spelling, grammar, typing rules, error behavior, effects, compatibility and runtime limits. A feature changes what reviewers can infer from source. The best design is not always the design with the fewest keystrokes.

Add narrow tests at each affected layer. If the change touches a boundary, include integration evidence. Preserve deterministic diagnostics, canonical formatting, semantic navigation and clear documentation. Avoid implementing a second checker in tooling or an alternate interpretation of the same language rule in the UI.

Follow [contributing](../contributing.md), [Kindling integration](../kindling.md) and the [v1 proposal](../v1.md). Proposed behavior is not an implemented feature. Extend canonical examples and the reference with actual behavior rather than duplicating untested applications in documentation.

## 16.5 Maintainer lab

Trace the Catalog health endpoint through checking and evaluation and then through the server. Identify where its type and route become known and where the HTTP request becomes a Jingle input. Find the relevant tests. Then propose a tiny diagnostic improvement with the expected source position and example; describe the modules that would need testing before editing.

**Checkpoint:** explain why a pure evaluator is useful for testability and why runtime-only concerns should not be scattered through the interpreter. Show how a reader of a Jingle resource can connect the declarative contract to the Java implementation.

The manual is a guide to the implementation, not a replacement for its source, tests and formal grammar.
