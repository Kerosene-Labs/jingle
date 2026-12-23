# Jingle Documentation

Welcome to Jingle—an interpreted, statically typed language for REST APIs, SQLite-backed services, and internal tools.

## Start here

**[The Jingle Developer Manual](manual/README.md)** — A complete textbook with 16 progressive chapters, a guided CRM capstone, hands-on exercises, and a developer desk reference. Read it from the beginning to learn Jingle by hand, or jump to a chapter when reviewing an existing application.

New to Jingle? Work through these guides in order:

1. **[Getting started](getting-started.md)** — Build the CLI, scaffold a project, run requests with `eval`, add SQLite persistence, and start the local HTTPS server.
2. **[Resources and types](resources.md)** — Project layout, naming rules, explicit imports, shared types, and connecting an AI coding agent over MCP.
3. **[Web console](ui.md)** — Expose any resource as server-rendered browser forms at `/web` with no UI code.
4. **[Java interop](java.md)** — Call static JDK methods, install Maven Central packages, load local JARs, and handle failures with `match`.

## Language & CLI reference

The authoritative specifications for writing, checking, and running Jingle programs:

- **[Language & CLI reference](reference.md)** — Exact rules for projects, imports, indentation, types, lists and loops, Java interop, persistent resources, HTTP request handling, CLI commands, exit codes, structured logs, and diagnostic codes (`JGL001`–`JGL301`).
- **[Grammar (`spec/v0.ebnf`)](../spec/v0.ebnf)** — Formal EBNF grammar for Jingle source files.

## Tooling, editors & deployment

- **[Static analysis & impact tracing](analysis.md)** — Use `jingle analyze` to trace fields, helpers, call order, effects, and multi-branch diagnostic repairs.
- **[Editor setup (Zed & IntelliJ)](zed.md)** — Install the Zed extension, configure semantic tokens, and use `jingle lsp` for diagnostics, quick fixes, and rename.
- **[Shared HTTPS deployment](deployment.md)** — Run a single Jingle instance for a team over TLS with Basic authentication and persistent SQLite storage.

## Examples

Every example in [`docs/examples/`](examples/) is verified by the test suite:

| Example | Focus |
| --- | --- |
| [Catalog](examples/catalog/) | Starter project: health route, typed report, helper import, `web resource` |
| [Greeting](examples/greeting/) | Path/query parameters and `400` validation responses |
| [People](examples/people/) | Typed lists, helper functions, and bounded `for each` loops |
| [Store](examples/store/) | `POST`, `PUT`, `PATCH`, and `DELETE` with JSON request bodies |
| [Directory](examples/directory/) | Persistent SQLite resources with unique fields and foreign keys |
| [Fieldwork CRM](examples/crm/README.md) | Full multi-resource CRM with seeded data and web console workflows |
| [Numbers](examples/numbers/) | Calling JDK static methods with exhaustive `match` handling |
| [Reverse](examples/reverse/) | Installing a Maven Central dependency (`jingle.toml` + `jingle.lock`) |
| [Java library](examples/java-library/) | Local JAR on `JINGLE_JAVA_CLASSPATH` |
| [SQLite KV](examples/sqlite/) | Low-level `com.kerosenelabs.jingle.SQLite` key-value storage |
| [Analysis](examples/analysis/) & [Tags](examples/tags/) | Call graphs, shared constants, and branch guard analysis |

## Contributing & architecture

Working on the Jingle runtime, CLI, LSP, MCP server, or docs?

- **[Contributing & doc workflow](contributing.md)** — How features, examples, tests, docs, coverage, capacity checks, and upstream changes fit together.
- **[Build & Maven dependencies](dependencies.md)** — Building the 12 Maven modules, Arg and Kindling pins, GitHub Packages vs. public tags, and JaCoCo coverage.
- **[Kindling integration](kindling.md)** — HTTP/TLS server contract, release provenance, SHA-256 verification, and open transport work.
- **[Features & roadmap](https://github.com/Kerosene-Labs/jingle/issues)** — Track planned and active work in GitHub issues.
- **[Design proposal (`v1.md`)](v1.md)** — Original customer directory design proposal and future vision beyond current v0 behavior.
