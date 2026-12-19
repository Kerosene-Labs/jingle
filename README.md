# Jingle

**Write less. Get some REST.**

[![Verify](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml/badge.svg)](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml)
[Quickstart](#try-it-locally) · [Language reference](docs/reference.md) · [Examples](docs/examples/) · [Tooling](#tooling) · [Documentation](docs/README.md)

Jingle is a statically typed, interpreted language for REST APIs. Routes, request inputs, JSON bodies and responses are part of the language. Jingle checks the whole service before it accepts a request.

Here's the [Report resource](docs/examples/catalog/resources/reports/report.jgl) from the catalog example. It declares `GET /reports/{name}` and mounts it at `GET /api/reports/{name}` at runtime.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"

web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

The [private function](docs/examples/catalog/resources/reports/lib/labels.jgl) decides how to format the label. The [response type](docs/examples/catalog/resources/reports/types/summary.jgl) defines what callers receive. Each file [imports](docs/reference.md#imports) the names it uses from other files.

```jingle
type Summary
    has label as Text
```

Add `has count as Integer` to `Summary` and run the checker. It catches the missing field at the return statement.

```text
resources/reports/report.jgl:8:37 [JGL204] Missing Summary.count (Integer) in the 200 response from GET /reports/{name}. See resources/reports/types/summary.jgl:3:9.
```

Jingle [checks every success branch](docs/analysis.md#what-did-a-new-field-break) against the updated type, even branches your tests never reach.

## What Jingle guarantees

| Guarantee | How it works |
| --- | --- |
| Unambiguous routing | Jingle rejects overlapping routes across the entire program. Declaring both `/users/current` and `/users/{id}` is an error in either order. |
| Typed inputs | Every path placeholder has a matching declaration. Before the endpoint body runs, Jingle converts required inputs to `Text`, `Integer` or `Boolean` and rejects missing or invalid values and repeated or undeclared query keys. |
| Complete control flow | Every `if` has an `else` and every `match` handles all declared failures. Jingle checks both branches and requires every path to end in a response with an explicit status. |
| Exact success responses | With `returns Summary`, every 200 response must match the declared field names and types exactly. Error responses can have their own fields. |
| Isolated requests | Each request gets a fresh scope. Shared values are immutable. Functions can use their parameters and shared declarations, and can only receive request data through arguments. |

Jingle fits health checks, computed reports and APIs whose results depend entirely on their inputs. A service is a project directory. Group endpoints and private helpers into [resources](docs/resources.md) and share response types across them.

Every endpoint explicitly declares `allow public`. Programs support `GET`, `POST`, `PUT`, `PATCH` and `DELETE`, typed JSON request bodies and JSON objects with [arrays, loops and nested objects](docs/reference.md#arrays-and-loops). Endpoints can return status `200`, `201`, `204`, `400`, `404` or `409`, while the runtime returns `405` with `Allow`, `413`, `415` and other standard error statuses. All API routes mount under `/api`, and `jingle run` serves a built-in [web console](docs/ui.md) for your app's users at `/web`. The CLI includes [relational SQLite storage](docs/getting-started.md#store-resources-in-sqlite). The [shared HTTPS mode](docs/deployment.md) gates an instance with a deployment credential. The runtime has no per-route roles or built-in outbound client. [Trusted Java methods](docs/java.md) run with the host process’s permissions and may have side effects. See the [request rules](docs/reference.md#request-handling) for runtime errors and evaluation limits.

## Try it locally

Use a full **JDK 21** with `keytool`. Follow the [one-time setup for Arg and Kindling](docs/dependencies.md) or [build them from public tags without GitHub credentials](docs/dependencies.md#public-tags-without-github-credentials). From the repository root, build the runtime and try the report endpoint.

```sh
./mvnw clean verify
./jingle check docs/examples/catalog
./jingle eval docs/examples/catalog /api/reports/Ada
```

```json
{"status":200,"body":{"label":"Report for Ada"}}
```

`eval` runs one request without opening a port. Edit the [label function](docs/examples/catalog/resources/reports/lib/labels.jgl) and repeat the request. The interpreter reads your changes on the next invocation without a rebuild.

To serve the same program over HTTPS, run `./jingle run docs/examples/catalog --port 0`. The [development server](docs/getting-started.md#serve-the-program-locally) prints its loopback URL, temporary certificate path and [web console](docs/ui.md) URL (`/web`). Keep it on loopback with sample data. After edits, press Ctrl+C and start it again.

## Tooling

The CLI, editor and coding agents share the same [semantic analysis](docs/analysis.md). You can trace a field to its uses or a function to its callers without executing an endpoint.

| Task | Tool |
| --- | --- |
| Start a service | `jingle new store` creates a project with two resources and typed responses. |
| Check source in CI | `jingle check --json` reports [diagnostic codes, source spans and suggested repairs](docs/reference.md#diagnostics). |
| Explore an API | `jingle inspect` lists routes and response types as JSON. `jingle analyze --at` traces references and the impact of a change. |
| Edit across files | `jingle lsp` provides completion, hover, go to definition, quick fixes and rename. [Set up Zed](docs/zed.md). |
| Work with an agent | The [read-only MCP server](docs/resources.md#connect-an-agent-over-mcp) lets an agent inspect a project, preview a rename or check proposed edits in memory. |

### Replay the change

<details>
<summary>Check a change to an input rule with three requests</summary>

Suppose you ask an agent to let first-time visitors send `visits=0`. Copy the [greeting project](docs/examples/greeting/) with `cp -R docs/examples/greeting hello` and apply this edit to `hello/resources/greetings/greeting.jgl`.

```diff
-        if visits is less than 1
-            return {"error": "Visits must be positive"} with 400
+        if visits is less than 0
+            return {"error": "Visits cannot be negative"} with 400
```

```sh
./jingle check --json hello
./jingle eval hello '/api/greetings/Ada?visits=0'
./jingle eval hello '/api/greetings/Ada?visits=-1'
./jingle eval hello '/api/greetings/Ada?visits=two'
```

| Input | Status | Body |
| --- | --- | --- |
| `0` | 200 | `{"message":"Hello, Ada","visits":0}` |
| `-1` | 400 | `{"error":"Visits cannot be negative"}` |
| `two` | 400 | `{"code":"invalid_input","field":"visits"}` |

The endpoint decides which integers to accept. Jingle rejects `two` before the condition runs. In automated tests, assert both `status` and `body`. A successful `eval` [exits 0](docs/reference.md#command-line) even for a 400 response.

</details>

## Learn more

- [Getting started](docs/getting-started.md) covers your first request, multi-file programs and HTTPS.
- The [web console](docs/ui.md) gives the people using your app a section for each `web resource` and an action for each of its endpoints.
- The [language reference](docs/reference.md) and [grammar](spec/v0.ebnf) define syntax, types, evaluation and diagnostics.
- The [contribution guide](docs/contributing.md), [feature backlog](docs/features.md) and [implementation board](docs/implementation.md) cover development and proposed language features.
