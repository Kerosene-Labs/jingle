<img src="docs/assets/jingle-logo.png" width="104" height="104" alt="Jingle logo">

# Jingle

**An agent-first, statically typed language for REST APIs and internal tools.**

[![Verify Jingle](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml/badge.svg)](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml)

[Quickstart](#quickstart) · [Examples](#examples) · [Language reference](docs/reference.md) · [Tooling](#tooling) · [Documentation](docs/README.md)

Use Jingle to build an API, a data-backed tool, or a small service your team can use in a browser. Declare routes, typed inputs, and response shapes in `.jgl` files. Add SQLite-backed resources where you need storage. The Java 21 runtime checks the project before serving requests and interprets the source directly.

Jingle gives coding agents and human reviewers the same view of the application. Inspect the routes and types a change touches, check proposed edits in memory, and replay requests to verify the response before shipping.

## A taste of Jingle

This [report resource](docs/examples/catalog/resources/reports/report.jgl) serves `GET /api/reports/{name}`. It imports its formatting function and a `Summary` response type with a single `label` field.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"

web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

Blocks use four-space indentation. Files explicitly import the names they use from other files. Add a required field to [`Summary`](docs/examples/catalog/resources/reports/types/summary.jgl) and the checker points to a `200` response that must supply it. The checker also catches overlapping routes, missing path bindings, unresolved imports, and endpoint branches that fail to return a response. At runtime, Jingle validates and converts request inputs before executing the endpoint body.

## Quickstart

You need **JDK 21** with `keytool` for local HTTPS. First, clone the repository.

```sh
git clone https://github.com/Kerosene-Labs/jingle.git
cd jingle
```

Follow the [build instructions](docs/dependencies.md#public-tags-without-github-credentials) to install the two pinned dependencies from public tags and build `cli/target/jingle.jar`. Then run these commands from the checkout. You can also copy `jingle.jar` outside the checkout and use `java -jar /path/to/jingle.jar` in place of `./jingle`.

```sh
./jingle new my-catalog
./jingle check my-catalog
./jingle eval my-catalog /api/reports/Ada
```

```json
{"status":200,"body":{"label":"Report for Ada"}}
```

`new` gives you the report above, a health endpoint, and sample types. `eval` runs one request without opening a port. Try editing `my-catalog/resources/reports/lib/labels.jgl` and repeating the request. Jingle picks up the edit on the next invocation.

### Serve it over HTTPS

```sh
./jingle run my-catalog --port 0
```

Open the **Web UI** URL printed at startup and run the report from its form. Jingle serves API routes under `/api` and the [browser console](docs/ui.md) under `/web`. Port `0` picks an available port on `127.0.0.1`. To call the API with curl, use the printed HTTPS URL and pass the printed certificate path to `curl --cacert`. Press Ctrl+C to stop and restart after editing the source. [Local HTTPS walkthrough](docs/getting-started.md#serve-the-program-locally)

For a team on a private network or VPN, shared mode takes a TLS identity and a single deployment credential for the API and console. All authenticated callers share the same access. [Shared HTTPS deployment](docs/deployment.md)

## What you can build

| Capability | What Jingle provides |
| --- | --- |
| REST endpoints | `GET`, `POST`, `PUT`, `PATCH`, and `DELETE`, typed path and query parameters, checked JSON write bodies, and declared shapes for `200` responses. [Request handling](docs/reference.md#request-handling) |
| Multi-file programs | Resources with explicit imports, shared types, typed functions, lists, and bounded loops. [Resources and types](docs/resources.md) · [Arrays and loops](docs/reference.md#arrays-and-loops) |
| Persistent resources | SQLite tables with generated UUIDs, defaults, uniqueness, and foreign keys. Expose create, find, list, replace, and delete individually. Initialize the schema with `jingle db-init`. [Persistence reference](docs/reference.md#persistent-resources) |
| Browser forms | Mark a resource with `web` to show its API operations as forms in the built-in console. [Web console guide](docs/ui.md) |
| Java libraries | Import supported static Java methods from the JDK or a library and handle declared failures with `match`. Restore Maven dependencies from the project lockfile. [Java interop guide](docs/java.md) |

## Examples

| Project | Try it for |
| --- | --- |
| [Catalog](docs/examples/catalog/) | The starter project, with a health route and a report that imports its response type and helper. |
| [Greeting](docs/examples/greeting/) | Typed path and query parameters, plus a business rule that returns `400`. |
| [Customer directory](docs/examples/directory/) | Create and list customers in SQLite, then link orders by customer ID. [Walkthrough](docs/getting-started.md#store-resources-in-sqlite) |
| [Fieldwork CRM](docs/examples/crm/README.md) | Seed a sales pipeline and manage companies, contacts, deals, and activities in the console. |
| [Java library](docs/examples/java-library/) | Call a static method from a local JAR and handle its declared failure. [Walkthrough](docs/java.md) |

## Tooling

The CLI, language server, and MCP server share Jingle's semantic analysis. You can review a project without running its endpoints or opening its database.

The [Jingle agent skill](.claude/skills/jingle/SKILL.md) teaches Codex and Claude Code how to scaffold, inspect, change, and verify Jingle applications. Both agents discover it from this checkout. Invoke it with `$jingle` in Codex or `/jingle` in Claude Code.

| Task | Command or integration |
| --- | --- |
| Check a change in CI | `./jingle check my-catalog --json` emits structured diagnostics with codes and source locations. |
| See what a service exposes | `./jingle inspect my-catalog` lists resources, routes, and response types as JSON. |
| Find the impact of an edit | `./jingle analyze my-catalog --at resources/reports/report.jgl:8:27` traces the report helper from its call site. [Semantic analysis](docs/analysis.md) |
| Edit with language support | `jingle lsp` provides diagnostics, completion, hover, definition, references, quick fixes, and rename. [Set up Zed](docs/zed.md) |
| Connect a coding agent | `jingle mcp` exposes read-only inspection, rename previews, and checks on proposed file contents. [MCP setup](docs/resources.md#connect-an-agent-over-mcp) |

### Replay the change

<details>
<summary>Review a validation change with three requests</summary>

From the checkout, copy the [greeting project](docs/examples/greeting/) with `cp -R docs/examples/greeting hello`. To allow a first visit with `visits=0`, edit `hello/resources/greetings/greeting.jgl`.

```diff
-        if visits is less than 1
-            return {"error": "Visits must be positive"} with 400
+        if visits is less than 0
+            return {"error": "Visits cannot be negative"} with 400
```

```sh
./jingle check hello --json
./jingle eval hello '/api/greetings/Ada?visits=0'
./jingle eval hello '/api/greetings/Ada?visits=-1'
./jingle eval hello '/api/greetings/Ada?visits=two'
```

| Input | Status | Body |
| --- | --- | --- |
| `0` | 200 | `{"message":"Hello, Ada","visits":0}` |
| `-1` | 400 | `{"error":"Visits cannot be negative"}` |
| `two` | 400 | `{"code":"invalid_input","field":"visits"}` |

The endpoint decides which integers to accept. Jingle rejects `two` during input binding. In automated checks, assert the response `status` and `body`. An evaluated `400` still gives the command a successful exit. [CLI exit codes](docs/reference.md#command-line)

</details>

## Documentation and contributing

- [Getting started](docs/getting-started.md) covers your first project, source errors, write requests, and local HTTPS.
- The [language reference](docs/reference.md), [grammar](spec/v0.ebnf), and [CLI reference](docs/reference.md#command-line) define the syntax and runtime behavior.
- The [contribution guide](docs/contributing.md) covers the Java 21 build and how to verify a change. Use the [issue tracker](https://github.com/Kerosene-Labs/jingle/issues) for bug reports and feature requests.
