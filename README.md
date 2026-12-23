<img src="docs/assets/jingle-logo.png" width="104" height="104" alt="Jingle logo">

# Jingle

**Write less. Get some REST.**

Think **laser-focused Laravel on the JVM** — minus the 40-file boilerplate ceremony, the webpack grief, and the "why does this need a build step?" sigh.

[![Verify Jingle](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml/badge.svg)](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml)

[Quickstart](#quickstart) · [Examples](#examples) · [Documentation](docs/README.md) · [Language Reference](docs/reference.md) · [Tooling](#tooling)

---

Jingle is a statically typed, readable, batteries-included language for shipping real REST APIs, database-backed internal tools, and team apps in `.jgl` files your coworkers (and your coding agents) can actually read without squinting.

Drop in your routes, models, auth rules, and cron jobs. Hit `jingle run --watch`. You instantly get a checked JSON API, a **clean, flat neutral** admin console with tables and slide-over drawers, an **OpenAPI 3.1** spec, **SQLite out of the box** (or **PostgreSQL/MySQL with HikariCP** when you outgrow a single file), and built-in user accounts. No frontend repo. No migration circus. No framework tax.

Because the CLI, formatter, LSP, and MCP server all share the exact same semantic checker, humans and AI agents are always looking at the same truth.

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

- **Four-space indentation** defines blocks—no braces, no semicolons, no `end` soup.
- **Explicit imports** keep every file honest and traceable.
- **Static checks before startup** catch missing or mistyped response fields, overlapping routes, missing path bindings, bad cron schedules, and branches that forget to return.
- **Runtime boundary validation** checks and converts path, query, and JSON body inputs before your handler ever runs.
- **Built-in web console** turns any `persistent web resource` into a clean table + drilldown/create drawer UI at `/web` — complete with foreign-key dropdowns and zero hand-written HTML.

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
| **REST endpoints** | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`; typed path, query, and JSON body inputs; checked `200` response shapes; auto-generated `/openapi.json` | [Request handling](docs/reference.md#request-handling) |
| **Multi-file projects** | Resource-scoped helpers, explicit imports, shared types, typed functions with `if`/`else if`/`else`, `Result of T or E`, `Optional of T`, `Number` arithmetic, validated scalars (`Email`, `URL`, `Timestamp`, `Decimal`), lists, and bounded `for each` loops | [Resources & types](docs/resources.md) · [Arrays & loops](docs/reference.md#arrays-and-loops) |
| **SQLite & JDBC persistence** | `persistent resource` tables with automatic UUID PKs, defaults, uniqueness, foreign keys, and opt-in CRUD routes — SQLite by default, any JDBC server via `jingle.toml` + HikariCP | [Persistence reference](docs/reference.md#persistent-resources) |
| **Built-in auth & roles** | PBKDF2 users, SHA-256 session tokens, cookies + Bearer auth, `/web/login`, `jingle user-add/list/remove`, authenticated by default, `access` blocks (`has`, `public has`, `role "admin" has`), and `allow public` / `allow role "admin"` on endpoints | [Shared HTTPS & Auth](docs/reference.md#shared-https) |
| **Background cron jobs** | `every 15 minutes`, `every hour`, `every day at "09:00"`, or `schedule "*/5 * * * *"` with overlap protection and failure isolation | [Scheduled jobs](docs/reference.md#scheduled-jobs) |
| **Built-in web console** | Add `web` to any resource for flat, neutral Pebble tables, drilldown/delete drawers, create drawers, and FK `<select>` dropdowns at `/web` | [Web console guide](docs/ui.md) |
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

**[The Jingle Developer Manual](docs/manual/README.md)** is the full developer textbook, from first principles and language fundamentals to persistent resources, security, deployment, and a guided CRM capstone.

Browse the full [documentation index](docs/README.md), start with [Getting Started](docs/getting-started.md), or jump straight to the [Language Reference](docs/reference.md).

- **Contributing:** See [docs/contributing.md](docs/contributing.md) and [docs/dependencies.md](docs/dependencies.md).
- **Features & roadmap:** Track planned and active work in [GitHub issues](https://github.com/Kerosene-Labs/jingle/issues).
- **License:** [Apache License 2.0](LICENSE).
