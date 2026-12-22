# Build & Maven Dependencies

Jingle is a 12-module Java 21 Maven build packaged into a single executable JAR (`cli/target/jingle.jar`). Running `.jgl` files requires no package credentials.

## Pinned framework dependencies

| Dependency | Purpose | Source pin |
| --- | --- | --- |
| [`io.kerosenelabs:arg:0.2.0`](https://github.com/Kerosene-Labs/arg/packages/2230955?version=0.2.0) | CLI commands, flags, options, and `--help` | [v0.2.0](https://github.com/Kerosene-Labs/arg/tree/v0.2.0) (`20d152d`) |
| [`io.kerosenelabs:kindling:0.8.0`](https://github.com/Kerosene-Labs/kindling/packages?version=0.8.0) | Embedded HTTPS server | [v0.8.0](https://github.com/Kerosene-Labs/kindling/tree/v0.8.0) (`0317fc7`) |

The `orm` module uses **jOOQ 3.21.10** (Apache 2.0) for SQLite DDL/queries, and `cli` bundles **Xerial SQLite JDBC 3.55.0.0** (Apache 2.0). The `interpreter` module has zero database or HTTP dependencies.

## First-time setup (choose one)

### Option A: Public tags (no GitHub credentials)

```sh
work=$(mktemp -d)
git clone --depth 1 --branch v0.2.0 https://github.com/Kerosene-Labs/arg.git "$work/arg"
git clone --depth 1 --branch v0.8.0 https://github.com/Kerosene-Labs/kindling.git "$work/kindling"
./mvnw -f "$work/arg/pom.xml" clean install
./mvnw -f "$work/kindling/pom.xml" clean install
./mvnw clean verify
```

### Option B: GitHub Packages (requires `read:packages`)

```sh
GITHUB_ACTOR="$(gh api user --jq .login)" GITHUB_TOKEN="$(gh auth token)" \
  ./mvnw -s .mvn/github-settings.xml clean verify
```

Once Arg and Kindling are cached locally, run `./mvnw clean verify`. Keep tokens out of POMs, committed files, and logs.

## Maven modules

| Module | Responsibility | Internal dependencies |
| --- | --- | --- |
| [`interpreter`](../interpreter/) | Lexer, parser, checker, evaluator, `ScalarType`, and semantic model | None |
| [`formatter`](../formatter/) | Canonical `.jgl` source formatter | `interpreter` |
| [`ui`](../ui/) | Server-rendered `/web` console (Pebble + bundled htmx + Tailwind CSS) | `interpreter` |
| [`dependencies`](../dependencies/) | Maven Resolver 2.0.26, `jingle.toml`/`jingle.lock`, offline cache | None |
| [`project`](../project/) | File discovery, scaffolding, `ProjectConfig`, project loading | `interpreter`, `dependencies` |
| [`analysis`](../analysis/) | Static analysis, impact graph, rename validation, reports | `project`, `interpreter` |
| [`jsonrpc`](../jsonrpc/) | Shared JSON-RPC response/error envelopes | None |
| [`lsp`](../lsp/) | Language server over stdio (overlays unsaved buffers, formatting) | `analysis`, `project`, `interpreter`, `formatter`, `jsonrpc` |
| [`mcp`](../mcp/) | Read-only MCP server over stdio (including `format_source`) | `analysis`, `project`, `interpreter`, `formatter`, `jsonrpc` |
| [`orm`](../orm/) | JDBC schema init, validation, CRUD via jOOQ (`JdbcStorage`, `SQLite`) | `interpreter`, `project` |
| [`runtime`](../runtime/) | HTTP/TLS listener, shared & user auth, live reload, OpenAPI 3.1, logging | `interpreter`, `project`, `ui`, `orm` |
| [`cli`](../cli/) | Arg command entrypoint (`Main.java`) and shaded fat JAR | All except `jsonrpc` directly |

Build individual modules quickly with Maven Central only:

```sh
./mvnw -pl interpreter -am clean verify
./mvnw -pl mcp,lsp -am clean verify
```

Always run `./mvnw clean verify` before testing `./jingle` so the packaged JAR reflects your edits.

## Coverage & verification notes

- Every module pins **jacoco-maven-plugin 0.8.16** and writes `target/site/jacoco/jacoco.xml`. Run `./coverage` after `clean verify` ([details](contributing.md#measure-line-coverage)).
- **Arg 0.2.0 SHA-256:** `5e439fcb5878a4e84d444408e284e4158da2bb18202b5442838eaa85eaeac0ba`
- **Kindling 0.8.0 SHA-256:** see [Kindling integration](kindling.md#release-provenance).
- For upstream changes, follow the [upstream framework workflow](contributing.md#upstream-frameworks).
