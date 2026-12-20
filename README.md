<img src="docs/assets/jingle-logo.png" width="104" height="104" alt="Jingle logo">

# Jingle

**Write less. Get some REST.**

An agent-first, statically typed language for REST APIs, SQLite-backed services, and internal tools.

[![Verify Jingle](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml/badge.svg)](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml)

[Quickstart](#quickstart) · [Examples](#examples) · [Documentation](docs/README.md) · [Language Reference](docs/reference.md) · [Tooling](#tooling)

---

Build an API, a data-backed internal tool, or a small team service in readable `.jgl` files. Declare routes, typed inputs, response shapes, and SQLite resources—no framework boilerplate, no build step for your app code. The Java 21 runtime checks the entire project before serving a single request and interprets your source directly.

Because the CLI, language server, and MCP server all share the same semantic checker, humans and coding agents see the exact same routes, types, diagnostics, and impact graph.

## A taste of Jingle

This [report resource](docs/examples/catalog/resources/reports/report.jgl) serves `GET /api/reports/{name}` and checks its `200` response against the imported `Summary` type:

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"

web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

- **Four-space indentation** defines blocks—no braces, no `end` keywords.
- **Explicit imports** keep every file self-contained and easy to trace.
- **Static checks before startup** catch missing or mistyped response fields, overlapping routes, missing path bindings, unresolved imports, and branches that fail to return.
- **Runtime boundary validation** checks and converts path, query, and JSON body inputs before running your endpoint logic.
- **Built-in web console** turns any `web resource` into browser forms under `/web`.

## Quickstart

You need **JDK 21** (including `keytool` for local HTTPS).

1. Clone the repo and install the two pinned dependencies from public tags ([build instructions](docs/dependencies.md#option-a-public-tags-no-github-credentials)):

   ```sh
   git clone https://github.com/Kerosene-Labs/jingle.git
   cd jingle
   ```

2. After building `cli/target/jingle.jar`, scaffold, check, and evaluate your first service:

   ```sh
   ./jingle new my-catalog
   ./jingle check my-catalog
   ./jingle eval my-catalog /api/reports/Ada
   ```

   ```json
   {"status":200,"body":{"label":"Report for Ada"}}
   ```

`eval` runs a single request directly without opening a port. Edit `my-catalog/resources/reports/lib/labels.jgl` and re-run `eval`—changes take effect immediately.

> **Tip:** Copy `cli/target/jingle.jar` anywhere and run `java -jar /path/to/jingle.jar` in place of `./jingle`.

### Serve over HTTPS with the web console

```sh
./jingle run my-catalog --port 0
```

Open the printed **Web UI** URL to use your endpoints as browser forms under `/web`, or call `/api/...` with `curl --cacert <printed-cert>`. Pass `--port 0` to pick any free loopback port. See the [local HTTPS walkthrough](docs/getting-started.md#serve-the-program-locally) or [shared HTTPS deployment](docs/deployment.md) for team use on a private network.

## What you can build

| Capability | Summary | Learn more |
| --- | --- | --- |
| **REST endpoints** | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`; typed path, query, and JSON body inputs; checked `200` response shapes | [Request handling](docs/reference.md#request-handling) |
| **Multi-file projects** | Resource-scoped helpers, explicit imports, shared types, typed functions with `if`/`else if`/`else`, `Result of T or E`, `Optional of T`, `Number` arithmetic, validated scalars (`Email`, `URL`, `Timestamp`, `Decimal`), lists, and bounded `for each` loops | [Resources & types](docs/resources.md) · [Arrays & loops](docs/reference.md#arrays-and-loops) |
| **SQLite persistence** | `persistent resource` tables with UUIDs, defaults, uniqueness, foreign keys, and opt-in CRUD routes | [Persistence reference](docs/reference.md#persistent-resources) |
| **Built-in web console** | Add `web` to any resource to serve server-rendered forms and tables at `/web` with no UI code | [Web console guide](docs/ui.md) |
| **Java interop** | Import static JDK or Maven Central methods, lock dependencies, and handle checked failures exhaustively with `match` | [Java interop guide](docs/java.md) |

## Examples

| Example | What it shows |
| --- | --- |
| [Catalog](docs/examples/catalog/) | Starter project with a health route, a typed report, an imported helper, and a `web` resource |
| [Greeting](docs/examples/greeting/) | Path and query inputs, validation logic, and a `400` business error |
| [People](docs/examples/people/) | Lists, typed functions, and bounded `for each` loops |
| [Store](docs/examples/store/) | `POST`, `PUT`, `PATCH`, and `DELETE` endpoints with typed JSON bodies |
| [Customer directory](docs/examples/directory/) | Persistent SQLite resources with unique fields and foreign keys ([walkthrough](docs/getting-started.md#store-resources-in-sqlite)) |
| [Fieldwork CRM](docs/examples/crm/README.md) | Multi-resource sales pipeline with seeded data and console views |
| [Java library](docs/examples/java-library/) | Calling a static Java method from a local JAR with exhaustive `match` handling ([guide](docs/java.md)) |
| [Reverse](docs/examples/reverse/) | Installing and calling a Maven Central dependency (`commons-lang3`) |

## Tooling

One semantic model powers the CLI, language server, and MCP server—without executing endpoints or touching your database.

| Task | Command / integration |
| --- | --- |
| **Validate in CI** | `./jingle check my-catalog --json` — Rust-style source snippets/carets or structured JSON diagnostics |
| **Format source** | `./jingle fmt my-catalog [--check]` — canonical 4-space formatter (also available via MCP `format_source`) |
| **Live reload** | `./jingle run my-catalog --watch` — hot-reloads valid `.jgl` edits without restarting |
| **Inspect contract** | `./jingle inspect my-catalog` — JSON inventory of resources, routes, and response types |
| **Trace impact** | `./jingle analyze my-catalog --at resources/reports/report.jgl:8:26` — callers, references, and effects ([guide](docs/analysis.md)) |
| **Editor support** | `jingle lsp` — diagnostics, completion, hover, definition, references, quick fixes, and rename ([Zed setup](docs/zed.md)) |
| **Coding agents** | `jingle mcp` — read-only inspection, rename previews, and in-memory `check_changes` ([MCP guide](docs/resources.md#connect-an-agent-over-mcp)) |

### Replay the change

<details>
<summary>Verify a validation change with three requests</summary>

Copy the [greeting example](docs/examples/greeting/):

```sh
cp -R docs/examples/greeting hello
```

Allow a first visit (`visits=0`) in `hello/resources/greetings/greeting.jgl`:

```diff
-        if visits is less than 1
-            return {"error": "Visits must be positive"} with 400
+        if visits is less than 0
+            return {"error": "Visits cannot be negative"} with 400
```

Check and replay the boundary cases:

```sh
./jingle check hello --json
./jingle eval hello '/api/greetings/Ada?visits=0'
./jingle eval hello '/api/greetings/Ada?visits=-1'
./jingle eval hello '/api/greetings/Ada?visits=two'
```

| Input | Status | Body |
| --- | --- | --- |
| `visits=0` | `200` | `{"message":"Hello, Ada","visits":0}` |
| `visits=-1` | `400` | `{"error":"Visits cannot be negative"}` |
| `visits=two` | `400` | `{"code":"invalid_input","field":"visits",...}` |

</details>

This checkout also includes the [Jingle agent skill](.claude/skills/jingle/SKILL.md) for Codex (`$jingle`) and Claude Code (`/jingle`).

## Documentation

Browse the full [documentation index](docs/README.md), start with [Getting Started](docs/getting-started.md), or jump straight to the [Language Reference](docs/reference.md).

- **Contributing:** See [docs/contributing.md](docs/contributing.md) and [docs/dependencies.md](docs/dependencies.md).
- **Status:** Track shipped behavior in [docs/implementation.md](docs/implementation.md) and the completed backlog in [docs/features.md](docs/features.md).
