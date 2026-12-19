# Jingle

**Write less. Get some REST.**

[![Verify](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml/badge.svg)](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml)
[Quickstart](#try-it-locally) · [Agent workflow](#give-an-agent-a-change-to-make) · [Language reference](docs/reference.md) · [Zed](docs/zed.md) · [Roadmap](docs/implementation.md)

Jingle is an interpreted language for REST services, **built for coding agents and auditable by humans**.

An agent can write an endpoint, check it, and exercise its behavior from the terminal. A reviewer can read the same source the interpreter runs, see who can call the endpoint, and replay the requests that justify the change.

Here's the greeting endpoint from the [single-file starter](docs/examples/greeting.jgl).

```text
endpoint GET "/hello/{name}"
    allow public
    accepts name as Text from path
    accepts visits as Integer from query

    let greeting be "Hello, " + name
    if visits is less than 1
        return {"error": "Visits must be positive"} with 400
    else
        return {"message": greeting, "visits": visits} with 200
    end
end
```

**Can a first-time visitor get a greeting with `visits=0`?** No. Zero is a valid integer, but the endpoint rejects it. A checker can tell you the program is well typed. A person still has to decide whether that rule belongs there.

## What a reviewer can see

| Review question | In the source | What Jingle checks |
| --- | --- | --- |
| Who can call it? | `allow public` | Every endpoint must declare public access. Omitting the line fails the check. |
| Which handler runs? | `GET "/hello/{name}"` | Overlapping routes fail even across files. Declaration order cannot silently change the winner. |
| What can the caller supply? | Each `accepts` names a type and a source. | Before the body runs, Jingle rejects missing or mistyped inputs and repeated or undeclared query keys. |
| What can leave the service? | Each `return` spells out the JSON fields and status. | Both branches must return a response. Duplicate response keys fail checking. |
| What else can this code do? | Follow a helper call to its typed declaration. | Values are immutable, helpers cannot read request locals, and the language has no writes or external I/O. |

Jingle interprets the checked source directly. There is no generated application to reconcile with the diff. The [runtime](interpreter/) still owns behavior such as input conversion and route matching. The [request rules](docs/reference.md#request-handling) document those decisions separately from the policy in your endpoint.

## Try it locally

Use a full **JDK 21** including `keytool`. From the repository root, follow the [one-time setup for Arg and Kindling](docs/dependencies.md). The [public release tags](docs/dependencies.md#public-tags-without-github-credentials) work without GitHub credentials.

```sh
./mvnw clean verify
./jingle check docs/examples/greeting.jgl
./jingle eval docs/examples/greeting.jgl '/hello/Ada?visits=2'
./jingle eval docs/examples/greeting.jgl '/hello/Ada?visits=0'
```

```text
OK docs/examples/greeting.jgl
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
{"status":400,"body":{"error":"Visits must be positive"}}
```

Maven builds the interpreter and CLI once. Edit a `.jgl` file and the next invocation reads your changes. `eval` runs one GET in memory without opening a port. Quote the request target so your shell leaves the query string intact.

## Give an agent a change to make

Create a working copy of the starter in an unused file.

```sh
./jingle new hello.jgl
```

Here's a task you can give Claude, Codex, or another coding agent with terminal access.

> In `hello.jgl`, let first-time visitors send zero visits. Keep negative counts invalid and explain the rule in the error message. Preserve the existing response fields and public routes. Run the checker and show me the status and body for −1, 0, 1, a missing count, and a non-integer. Include the commands so I can replay them.

The policy change fits in one diff.

```diff
-    if visits is less than 1
-        return {"error": "Visits must be positive"} with 400
+    if visits is less than 0
+        return {"error": "Visits cannot be negative"} with 400
```

### Replay the change

Apply those two edits to `hello.jgl`, then run the same checks as the agent.

```sh
./jingle check --json hello.jgl
./jingle eval hello.jgl '/hello/Ada?visits=-1'
./jingle eval hello.jgl '/hello/Ada?visits=0'
./jingle eval hello.jgl '/hello/Ada?visits=1'
./jingle eval hello.jgl '/hello/Ada'
./jingle eval hello.jgl '/hello/Ada?visits=two'
```

| Input | Status | Expected body | Who decides? |
| --- | --- | --- | --- |
| `-1` | 400 | `{"error":"Visits cannot be negative"}` | Endpoint |
| `0` | 200 | `{"message":"Hello, Ada","visits":0}` | Endpoint |
| `1` | 200 | `{"message":"Hello, Ada","visits":1}` | Endpoint |
| Missing | 400 | `{"code":"missing_input","field":"visits"}` | Input binding |
| `two` | 400 | `{"code":"invalid_input","field":"visits"}` | Input binding |

The last two requests never reach the condition. They verify that the edit preserved the input contract even though it changed the business rule.

**For automation, inspect both the process exit code and the response.** A successful `eval` exits 0 even when the endpoint returns 400. Assert the JSON `status` and `body` to test application behavior. Exit 1 signals a source error. Exit 2 covers usage, file, encoding, or startup failures.

### Repair a rejected program

Try the [deliberately misspelled fixture](fixtures/invalid/unknown-name.jgl). This command should exit 1.

```sh
./jingle check --json fixtures/invalid/unknown-name.jgl
```

```json
{
  "file": "fixtures/invalid/unknown-name.jgl",
  "error": {
    "code": "JGL108",
    "line": 4,
    "column": 22,
    "length": 4,
    "message": "Unknown name 'nmae'.",
    "suggestion": "name"
  }
}
```

An agent can use the file and span to locate the reference, compare it with the declared input `name`, and fix the typo in a working copy. Independent endpoint failures appear together. Recheck after repairing any blocking declaration errors. The [diagnostic reference](docs/reference.md#diagnostics) lists the codes, position units, and suggested fixes.

## Give an agent a map of the service

Jingle exposes the checked route inventory, symbol references, call hierarchy and change impact through a read-only MCP server. An agent can [check proposed files](docs/resources.md#try-a-field-change-without-writing-files) in memory or preview a rename. A reviewer can [trace the affected callers](docs/analysis.md) from the terminal.

```sh
./jingle inspect docs/examples/catalog
./jingle analyze docs/examples/catalog --at resources/reports/types/summary.jgl:2:9
./jingle eval docs/examples/catalog /reports/Ada
```

The [Report resource](docs/examples/catalog/resources/reports/report.jgl) owns `/reports/{name}`. Its [Summary type](docs/examples/catalog/resources/reports/types/summary.jgl) defines the successful response. A private helper computes the label. The service runs without a database.

[Create a resource project](docs/resources.md) · [Connect Claude or Codex over MCP](docs/resources.md#connect-an-agent-over-mcp)

## Follow a request across files

Create a working copy of the catalog in an unused directory.

```sh
./jingle new --project store
./jingle check store
./jingle eval store /reports/Ada
./jingle eval store /health
```

```text
store/
├── resources/
│   ├── health/
│   │   └── health.jgl
│   └── reports/
│       ├── report.jgl
│       ├── lib/labels.jgl
│       └── types/summary.jgl
└── types/status.jgl
```

Change the label in `store/resources/reports/lib/labels.jgl` and repeat the report request. Run `jingle add resource Customer` inside `store/` to add a third resource. Pass the project root to [check the whole service](docs/reference.md#resource-projects).

## Serve the same program over HTTPS

```sh
./jingle run store --port 0
```

[Kindling](docs/kindling.md) listens on `127.0.0.1` using an available port. Startup prints the URL and a temporary certificate path. Follow the [verified curl walkthrough](docs/getting-started.md#serve-the-program-locally) to make a request. Over HTTPS, the status travels in the HTTP response and the body contains just the JSON object. Restart after edits. Press Ctrl+C to stop.

Use sample data and keep this development server on loopback. All routes are public. The [HTTPS tests](cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) compare real requests with `eval`. Malformed HTTP can be rejected by the transport before it reaches the interpreter.

## When to use Jingle

Use Jingle to define a read-only API, try a business rule against concrete requests, or give an agent a response contract you can verify locally. A project can be a single health check or a directory of routes sharing typed functions.

| Contract | Supported behavior |
| --- | --- |
| Access | Public GET routes with explicit path and query declarations |
| Data | Required `Text`, `Integer`, and `Boolean` inputs |
| Logic | Immutable values, single-expression functions and conditional branches |
| Responses | Flat JSON objects with an explicit 200, 400, or 404 status |

Use the [language reference](docs/reference.md) and [grammar](spec/v0.ebnf) as the contract for an agent. If your service requires authentication, persistent storage, writes or outbound API calls, follow those proposals in the [feature backlog](docs/features.md).

## Pick a feature to work on

Start with a behavior you can demonstrate in a small example. The [GitHub issues](https://github.com/Kerosene-Labs/jingle/issues) include prerequisites and acceptance criteria. The [feature index](docs/features.md) groups them by area and suggests independent starting points. Bring a passing example, a rejected case and the commands another person can run to verify both.

## Work on Jingle

| Goal | Start here |
| --- | --- |
| Write or review a service | [Getting started](docs/getting-started.md) · [Runnable examples](docs/examples/) · [CLI reference](docs/reference.md#command-line) |
| Edit Jingle in Zed | [Setup guide](docs/zed.md) · [Zed extension](editors/zed/) · [Semantic tools](docs/analysis.md) via `jingle lsp` |
| Trace a request | [Interpreter](interpreter/) · [Program tests](interpreter/src/test/java/com/kerosenelabs/jingle/ProgramTest.java) · [Kindling adapter](cli/src/main/java/com/kerosenelabs/jingle/LocalServer.java) |
| Change the tools | [Maven build](pom.xml) · [Arg commands](cli/src/main/java/com/kerosenelabs/jingle/Main.java) · [Packaged CLI tests](cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) |
| Coordinate Claude and Codex | [Implementation board](docs/implementation.md) · [Contribution workflow](docs/contributing.md) · [Documentation index](docs/README.md) |

The [seven Maven modules](docs/dependencies.md#maven-modules) share a Java 21 runtime. The MCP and LSP servers can each be built and tested independently. The Maven wrapper builds the executable JAR at `cli/target/jingle.jar`. Run `./mvnw clean verify` from the root before handing off a change. Include the source diff, a request that demonstrates the intended behavior, and one that should still fail.
