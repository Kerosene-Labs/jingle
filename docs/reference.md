# Jingle Language Reference

Authoritative specification for Jingle syntax, static checks, runtime semantics, persistence, HTTP handling, CLI commands, and diagnostics. See the [formal grammar (`spec/v0.ebnf`)](../spec/v0.ebnf) and [Getting Started](getting-started.md).

---

## Contents

- [Projects and shared declarations](#projects-and-shared-declarations)
- [Resource projects](#resource-projects)
- [Source rules](#source-rules)
  - [Indentation](#indentation)
  - [Imports](#imports)
- [Values and control flow](#values-and-control-flow)
- [Arrays and loops](#arrays-and-loops)
- [Project settings](#project-settings)
- [Project dependencies](#project-dependencies)
- [Java imports and match](#java-imports-and-match)
- [Persistent resources](#persistent-resources)
- [SQLite storage](#sqlite-storage)
- [Request handling](#request-handling)
  - [Write requests](#write-requests)
- [Command line](#command-line)
- [Shared HTTPS](#shared-https)
- [Server log](#server-log)
- [Diagnostics](#diagnostics)

---

## Projects and shared declarations

A Jingle program is a [resource project](#resource-projects) of UTF-8 `.jgl` files containing at least one endpoint.

- `run`, `eval`, `inspect`, `analyze`, and MCP require a project directory with a `resources/` subdirectory and at least one resource. Missing layout fails with `JGL202`.
- `check` also accepts a single `.jgl` file:
  - Inside a project: checked together with the whole project.
  - Outside a project: checked standalone as a resource definition or top-level endpoints (which cannot be served until moved into a resource).
- References inside a resource may point forward (including across files), provided each cross-file name is [imported](#imports).
- All declarations are checked before serving—including unused helpers. Duplicate names, cycles, recursion, and overlapping routes fail checking.
- Top-level `let` bindings are immutable and evaluated once on the first valid matched request. Initializer expansion is bounded by text, collection, and call limits.
- Functions declare `function name returns Type`, zero or more `accepts name as Type` lines, optional local `let` / `for each` statements, and a final `return expression`. They see only their parameters and names declared or imported in their file.
- **Java embedding:** `Program.parseFiles(Map<String, String>)` accepts project-relative paths and source text; `SourceError.file()` identifies the failing file (or `null` for `Program.parse(String)`).

## Resource projects

Each directory directly under `resources/` holds one singular definition file declaring a matching `resource Name` (or `web resource Name` to show in the [web console](ui.md#choose-what-people-see)) and at least one endpoint.

- Local path `/` maps to `/api/<plural>` (for example, `/{id}` in `resources/customers/customer.jgl` mounts at `/api/customers/{id}`).
- Endpoints and persistent `access` entries are authenticated by default; use `allow public` / `allow role "NAME"` on endpoints, or an `access` block (`has ...`, `public has ...`, `role "NAME" has ...`) on persistent resources. There is no implicit database access or generated CRUD on plain resources.
- **Naming:** PascalCase resource name, snake_case filename stem, pluralized last word for directory (for example, `OrderItem` → `resources/order_items/order_item.jgl`). Use `jingle add resource NAME` to follow [`ResourceNames.java`](../interpreter/src/main/java/com/kerosenelabs/jingle/ResourceNames.java) automatically.
- **Reserved resource names:** `Service`, `Validation`, `Policy`, `Event`, `Events`, `Error`, `Errors`, `Test`, and `Tests` (and scaffolder also rejects `Text`, `Number`, `Boolean`, `List`, and `GET`).
- **Allowed entries in a resource root:** definition file, `service.jgl`, `validation.jgl`, `policy.jgl`, `events.jgl`, `errors.jgl`, `tests.jgl`, `types/`, and `lib/`. Supporting files other than `service.jgl` currently accept only comments and blank lines.
- **Helper scope:** Put Java imports, private functions, and shared values in the definition file, `service.jgl`, or recursively under `lib/`. Resources cannot import each other's helpers.
- **Types:** One `type Name` per file directly under `types/` or `resources/<plural>/types/`. Fields use scalar, list, or inline object types. Type names are unique across the whole project.
- **Response checking:** Optional `returns Name` after an endpoint path checks every `200` response for exact field names and types (key order irrelevant). Error responses have independent shapes.
- **Filesystem safety:** Use regular files/directories without symlinks. Mixing `resources/` with `src/`, root-level `.jgl` files, `application/`, `endpoints/`, or stray `.jgl` files outside source trees is rejected.

## Source rules

- One statement per line; UTF-8; LF, CRLF, or CR line endings; trailing newline optional.
- Spaces and tabs separate tokens (tabs forbidden in leading whitespace). `#` starts a line comment outside strings.
- Identifiers match `[A-Za-z][A-Za-z0-9_]*` (case-sensitive). Keywords, `GET`, scalar type names, and boolean literals are reserved.
- Endpoints open with `endpoint METHOD "/path"` (`GET`, `POST`, `PUT`, `PATCH`, or `DELETE`), optionally followed by `allow public` or `allow role "NAME"` (authenticated by default when omitted).
- Route paths are `/` or slash-separated literal segments (`[A-Za-z0-9_-]+`) and unique placeholders (`/{name}`). Overlapping routes (such as `/users/current` and `/users/{id}`) are rejected regardless of input types.
- Declare all inputs before locals:
  - `accepts name as Text from path` (scalar; must match a placeholder 1:1)
  - `accepts visits as Number from query` (scalar; exact query key)
  - `accepts title as Text from body` (any type; forbidden on `GET` with `JGL105`, see [fixture](../fixtures/invalid/get-body.jgl))
- All declared inputs are required. See [reserved-name fixture](../fixtures/invalid/reserved-name.jgl) for an example reserved-word error.

### Indentation

Four-space indentation defines blocks. There are no closing keywords.

1. Top-level declarations start in column 1.
2. Bodies of `resource`, `type`, `function`, `import java`, `endpoint`, `for each`, `if`, `else`, `match`, and `on` are indented **exactly 4 spaces** deeper than their header.
3. `else` aligns with its `if`. Each `on` is indented one level inside `match`.
4. Blocks close at the first less-indented line (matching an enclosing block) or at end of file.
5. Blank and comment-only lines never open or close blocks.
6. Leading tabs are errors (`JGL003`).
7. No line continuations.
8. `end` is an ordinary identifier—except starting a line with `end` produces `JGL001` (`Remove 'end'. Indentation already closes this block.`).

| Mistake (`JGL003`) | Message |
| --- | --- |
| Header with no body at EOF | `Add a body indented 4 spaces under this line.` |
| Header followed by line at same/less depth | `Expected 4 spaces before this statement, found 0. The line above needs an indented body.` |
| Wrong indentation depth | `Expected 8 spaces before this statement, found 6.` |
| Leading tab | `Use spaces for indentation, not tabs.` |

### Imports

Every file sees only what it declares and what it explicitly imports. Imports come first (before any declaration or `import java`), one name per line, with no aliases, commas, wildcards, or re-exports.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"
```

Paths use forward slashes and omit `.jgl`. Each target has exactly one canonical path:

| Target location | Form | Example (from `resources/reports/report.jgl`) |
| --- | --- | --- |
| Same directory or below | Starts with `./` | `"./lib/labels"` |
| Anywhere else in project | Project-root relative | `"types/status"` |

No `..`, leading `/`, backslashes, empty segments, or `.jgl` extensions.

| Declaration | Who can import it |
| --- | --- |
| Type | Any resource definition in the project (not helpers, which have no endpoints) |
| Function, shared value, or `import java` alias | Files in the same resource only |
| Resource or endpoint | Nowhere |

- Type files cannot contain imports.
- Circular values/functions fail with `JGL111`.
- Wrong path, missing declaration, or importing a helper from another resource fails with `JGL205` (with canonical path or spelling suggestion).
- Duplicate imports or importing a type and helper with the same name fail with `JGL110`.
- Missing import for an existing declaration fails with `JGL108` (helper) or `JGL203` (type) and includes `error.import` in `--json` output:

```json
{"file":"resources/reports/report.jgl","error":{"code":"JGL108","line":7,"column":26,"length":5,"message":"Unknown name 'label'. Add 'import label from \"./lib/labels\"'.","import":"import label from \"./lib/labels\""}}
```

- Unused imports fail with `JGL206` (delete the line to repair).
- A file checked standalone outside a project cannot import anything (`JGL205`).

## Values and control flow

| Type | Source literal | Path / query form |
| --- | --- | --- |
| `Text` | Double-quoted string (JSON escapes, valid Unicode pairs) | Decoded text (empty query value allowed) |
| `Number` | Signed 64-bit decimal (optional `-`, ASCII digits) | Same syntax/range (no `+`, decimals, or spaces) |
| `Boolean` | `true` or `false` | Exact lowercase `true` / `false` |
| `Email` | Validated string (single `@`, non-empty local/domain, dot in domain, max 254 chars) | Validated email text (no whitespace/control chars) |
| `URL` | Validated `http`/`https` URI with non-empty host (max 2048 chars) | Validated URL text (no whitespace/control chars) |
| `Timestamp` | ISO-8601 UTC instant (`java.time.Instant.parse`) | Normalized UTC ISO-8601 string |
| `Decimal` | Exact plain decimal string (`numeric(19,4)`, max 15 integer / 4 fraction digits) | Plain decimal string (no scientific notation, rounding, or overflow) |

Bind values with `let name as Type be expression`. Missing annotations produce `JGL001`; type mismatches produce `JGL109`. Shadowing or redeclaring a visible name fails checking.

| Expression | Operand types | Result |
| --- | --- | --- |
| `a + b` | `Text`, `Text` | Concatenated `Text` |
| `a plus b`, `a minus b`, `a times b`, `a divided by b` | `Number`, `Number` | Checked signed 64-bit `Number` arithmetic (`division_by_zero` / `number_overflow` on invalid ops) |
| `a is b`, `a is not b` | Same type | `Boolean` equality / inequality |
| `a is less than b`, `a is greater than b` | `Number`, `Number` | `Boolean` strict ordering |
| `a is less than or equal to b`, `a is greater than or equal to b` | `Number`, `Number` | `Boolean` inclusive ordering |
| `not a` | `Boolean` | `Boolean` negation |
| `a and b`, `a or b` | `Boolean`, `Boolean` | Short-circuit logical conjunction / disjunction |
| `(expr)` | Any | Grouped expression |

- Precedence from highest to lowest: `(...)`, `+`, `times`/`divided by`, `plus`/`minus`, comparisons, `not`, `and`, `or`. Comparisons cannot be chained. No implicit conversions.
- Every endpoint or branch contains zero or more `let` / `for each` statements followed by exactly one terminal `return`, `match`, or `if … [else if …] else`. Pure `function` bodies support the same `if … [else if …] else` branching, returning the declared type on every branch.
- `equal` is matched contextually inside `is less than or equal to` / `is greater than or equal to`, so it remains valid as an identifier.
- Functions may return **`Result of T or E`** using `success(value)` and `failure(error)` (matched exhaustively with `on success value` / `on failure error`). `Result` is matched contextually before `of`, so `type Result` remains valid.
- Functions may return **`Optional of T`** using `present(value)` and `absent` (matched exhaustively with `on present value` / `on absent`). `Optional` is matched contextually before `of`.
- Maximum combined nesting depth for `if`, `else if`, `match`, and `for each`: **32**.
- `return { ... } with STATUS` requires unique decoded keys at each level. Empty objects `{}` are allowed.

## Arrays and loops

- **Declaration:** `let names as List of Text be ["Ada", "Lin"]`. Array literals in other positions require an explicit annotation: `[] as List of Text`.
- **Loops:** Declare a local destination list before the loop, then:
  ```jingle
  for each name in names
      let greeting as Text be "Hello, " + name
      add greeting to greetings
  ```
- **Rules:** Destination must be a local list at the same loop nesting level (nested loops may append to lists declared inside the enclosing loop). Shared values and function parameters are read-only. Source list is evaluated once. Empty source skips the body (body is still type-checked).
- **Nesting & objects:** `List of List of Number` and inline object lists `List of {"id": Number}` are supported. Object equality ignores key order; list equality compares in order. Indexing and arbitrary reassignment are unsupported.
- **Limits:**
  - Max nesting depth: **16** levels of arrays/objects
  - Max elements/nested fields constructed per request, shared initializer, expanded response, or comparison operand: **10,000**
  - Max concurrent active collection expressions: **64**
  - Shared initializer limit errors produce `JGL112`.

See the [people example](examples/people/resources/people/person.jgl). Reserved keywords: `List`, `of`, `for`, `each`, `in`, `add`, `to`.

- **Nested sections:** Placing resources inside a parent folder under `resources/` (for example, `resources/sales/companies/company.jgl`) automatically prefixes both API routes (`/api/sales/companies`) and `/web` routes (`/web/sales/companies`), and groups them under section headings (**Sales**) on `/web`. SQL table names remain flat (`companies`).

## Project settings

Optional `jingle.toml` beside `resources/` configures the display name used by the [web console](ui.md), an optional JDBC database server, and Maven dependencies:

```toml
name = "Corner store"

[database]
url = "jdbc:postgresql://localhost:5432/store"
username = "app"
password = "secret"
```

- Place `name` before any `[database]` or `[dependencies]` table in double quotes (no backslashes). Default: formatted directory name (for example, `order_desk` → **Order desk**).
- `[database]` is optional. Without it, persistent resources use a local SQLite file (`PROJECT/jingle.sqlite`). When present, `url` is required and must start with `jdbc:`; `username` and `password` are optional. Prefer passing credentials via `JINGLE_DATABASE_URL`, `JINGLE_DATABASE_USER`, and `JINGLE_DATABASE_PASSWORD` environment variables rather than committing secrets in `jingle.toml`. Add the matching JDBC driver JAR via `[dependencies]` (for example, PostgreSQL or MySQL).

## Project dependencies

Manage Maven Central dependencies directly from the project root ([guide](java.md#install-a-maven-central-library)):

- Optional `[dependencies]` table in `jingle.toml`: one `"group:artifact" = "version"` entry per line (exact release versions only; no ranges, snapshots, classifiers, duplicate keys, or custom repositories).
- `jingle.lock` records the direct dependency digest plus Maven coordinates and SHA-256 hashes in classpath order.
- Matching lockfiles restore cached JARs without re-resolving. Checksum mismatches fail installation. Deleting `jingle.lock` forces fresh resolution.
- JARs with a manifest `Class-Path` or embedded JAR index are rejected.
- Cache layout: `~/.jingle/repository/` (downloads), `~/.jingle/lib/` (verified copies by hash), `~/.jingle/projects/` (installed locks by real project path).
- Only `jingle install` and `jingle remove` perform resolution. Failed resolution leaves project files intact.
- Managed classpath load order: Java platform → `JINGLE_JAVA_CLASSPATH` → locked JARs.

## Java imports and match

Declare a static method binding with `import java`:

```jingle
import java "java.lang.Long.parseLong" as parseInteger
    accepts value as Text
    returns Number
    fails with InvalidInteger on "java.lang.NumberFormatException"
```

- Resolves one exact `public static` method on a `public` class without initializing it.
- Inherited methods, generics, raw lists, wildcards, Java arrays, arbitrary objects, and implicit conversions are unsupported.
- Shared initializers cannot call Java directly or transitively.
- Analysis tags imported methods and callers with `JAVA`.
- **Infallible imports** are called directly. **Fallible imports** require a terminal `match alias(args)` with exactly one `on success name` arm and one `on Variant` arm per declared failure (each arm must return a response).
- Exceptions match by exact thrown class; unmapped exceptions produce `500` `java_failure`. No automatic retries.
- **Trust:** Running an endpoint executes its Java calls with full JVM permissions ([review guidance](java.md#choose-what-to-trust)).

| Jingle type | Java parameter / return | Inside `java.util.List<…>` |
| --- | --- | --- |
| `Text` | `String` | `String` |
| `Number` | `long` | `Long` |
| `Boolean` | `boolean` | `Boolean` |
| `List of T` | `java.util.List<T>` | `java.util.List<T>` |

Nulls, malformed Unicode, or invalid returned elements produce sanitized `500` `java_failure`. Reserved keywords: `import`, `java`, `fails`, `match`, `on`, `success`.

## Persistent resources

Declare `persistent resource` or `persistent web resource` to own a database table named after the resource directory (SQLite by default, or any JDBC server configured in `jingle.toml`).

### Stored fields

Place `has` declarations at the top of the resource. Every record has a generated UUID `id` (optionally explicit via `has id as UUID automatically generated`); omit `id` from write bodies.

- **Supported types:** `Text`, `Number`, `Boolean`, `UUID` (canonical hyphenated lowercase on output; uppercase hex accepted on lookup/reference input), `Email`, `URL`, `Timestamp`, `Decimal`, inline `one of "a", "b"`, or a reusable `choice Name` declared in `types/`. Choice fields are stored as text with a SQL `CHECK` constraint, emitted as OpenAPI `enum`, and rendered as a `<select>` dropdown in `/web`.
- **Operations:** `create` (`POST`), `find` (`GET /{id}`), `list` (`GET`), `update` (`PATCH /{id}` partial update), `replace` (`PUT /{id}` full replacement), and `delete` (`DELETE /{id}`). Successful writes are recorded in the internal `_jingle_audit_log` table inside the same transaction and can be inspected via `jingle audit PROJECT [--resource NAME] [--record ID] [--limit N]`, `GET /api/_audit`, `/web/_audit`, and the **History** section in record drawers.
- **Limits:** Required `Text` must contain a non-whitespace character. Max `4,096` UTF-16 units per `Text` field. Max `32` fields plus `id`.
- **Modifiers (in order):** `optional`, `unique`, `default <literal>` or `references <Resource>`. Explicit JSON `null` is rejected. Absent optional fields without a default are omitted from responses.
- **Referential integrity:** The database rejects references to missing records and deletes that would orphan references. Case-insensitive column-name collisions are rejected at check time.

### Expose operations

Opt in to HTTP operations inside an `access` block (no routes are exposed by default). Entries are authenticated by default:

```jingle
access
    public has list, find
    has create, update, replace
    role "admin" has delete
```

Use `all` to apply a rule to every CRUD operation (for example, `has all` or `public has all`).

| Operation | Route (relative to `/api/<plural>`) | Success |
| --- | --- | --- |
| `create` | `POST /` | `201` with created record |
| `find` | `GET /{id}` | `200` with record |
| `list` | `GET /` | `200` with `items` and optional `next` cursor |
| `update` | `PATCH /{id}` | `200` with partially updated record |
| `replace` | `PUT /{id}` | `200` with replaced record |
| `delete` | `DELETE /{id}` | `204` (no body) |

- `list` orders by UUID. Query `?limit=N` accepts `1`–`100` (default `25`); pass previous `next` as `?after=CURSOR`.
- `replace` expects all required fields and reapplies defaults for omitted ones.
- Errors: `400` invalid input, `404` missing ID, `409` `storage_conflict` (unique/FK violation), `503` `storage_unavailable`, `500` `storage_failure`.

### Manage the database

- `jingle db init PROJECT [--database TARGET]` (or `jingle db-init`) creates the schema in one transaction (idempotent if identical; refuses a differing schema).
- `jingle db status PROJECT [--database TARGET] [--json]` inspects active tables, row counts, retired tables/columns, and pending safe schema updates.
- `jingle db sync PROJECT [--plan] [--database TARGET] [--json]` previews (`--plan`) or applies never-drop additive schema updates (creating a safety backup first on SQLite).
- `jingle db backup PROJECT [--out FILE] [--database TARGET] [--json]`, `jingle db backups PROJECT`, and `jingle db restore PROJECT --file BACKUP` manage portable JSON and SQLite backups.
- `jingle audit PROJECT [--resource NAME] [--record ID] [--limit N] [--database TARGET] [--json]` inspects transactional `_jingle_audit_log` entries.
- `--database` accepts either a SQLite file path or a `jdbc:` URL. Without it, commands use `JINGLE_DATABASE_URL` or `[database]` in `jingle.toml` if configured, or `PROJECT/jingle.sqlite` by default. Relative file paths resolve from the working directory.
- `eval` and `run` verify the existing schema before executing.
- `check`, `inspect`, `analyze`, `lsp`, and `mcp` never touch the database.

## SQLite storage

For low-level key-value storage, the CLI bundles `com.kerosenelabs.jingle.SQLite` ([notes example](examples/sqlite/resources/notes/note.jgl)):

| Method | Result |
| --- | --- |
| `put(key, value)` | Inserts or replaces entry; returns supplied `Text` |
| `get(key)` | Returns stored `Text` (map `java.util.NoSuchElementException` for missing keys) |
| `delete(key)` | Returns `Boolean` (`true` if a row was deleted) |

Set `JINGLE_SQLITE` to a writable file path (parent directory must exist). Each operation opens a connection, ensures `jingle_entries` exists, commits independently, and closes the connection. Missing config or SQL errors throw `java.lang.IllegalStateException` (default `500` `java_failure`).

## Request handling

- All API endpoints mount under `/api` (`Program.API_PREFIX = "/api"`). Unprefixed targets return `404` `not_found`.
- Under `jingle run`, `/web` serves the [web console](ui.md) and `/` redirects to `/web`.
- Targets are split at the first `?` and percent-decoded once as UTF-8. Literal `+` stays `+` in paths and becomes space in queries (use `%2B` for query `+`).
- Runtime errors return JSON with `code`, optional `field`, and (over HTTPS) `requestId`.

| Status | Code | Cause |
| --- | --- | --- |
| `400` | `malformed_request` | HTTPS only: unparseable request line, header, query escape, `Content-Length`, or UTF-8 body |
| `400` | `invalid_target` | Missing leading `/`, `#`, raw space/control char, or > `8,192` UTF-16 units |
| `400` | `invalid_path` | Empty segment, `.`, `..`, or decoded `/` or `\` |
| `400` | `invalid_encoding` | Bad percent escape or invalid UTF-8 |
| `400` | `invalid_query` | Missing key or `=` in a query pair (trailing `?` alone means empty query) |
| `400` | `duplicate_query`, `unknown_query` | Repeated or undeclared query parameter |
| `400` | `missing_input`, `invalid_input` | Absent required input or failed type conversion |
| `400` | `invalid_body` | Body is not a single valid JSON object or has duplicate keys |
| `400` | `unknown_body_field` | Undeclared key in JSON body or nested object |
| `400` | `unexpected_body` | `GET` request includes a body |
| `404` | `not_found` | No endpoint matches path |
| `405` | `method_not_allowed` | Path exists for other methods (`Allow` header sent over HTTPS) |
| `408` | `request_timeout` | HTTPS only: request timed out after 10 seconds |
| `411` | `length_required` | HTTPS only: `POST`/`PUT`/`PATCH` missing `Content-Length` |
| `413` | `payload_too_large` | Body exceeds `1,048,576` bytes |
| `415` | `unsupported_media_type` | Body sent without `application/json` |
| `431` | `request_header_fields_too_large` | HTTPS only: request head exceeds 16 KiB |
| `501` | `not_implemented` | HTTPS only: unsupported method or `Transfer-Encoding` |
| `505` | `http_version_not_supported` | HTTPS only: protocol other than HTTP/1.0 or HTTP/1.1 |
| `500` | `call_limit` | > 64 nested calls or > 10,000 calls per request |
| `500` | `collection_limit` | Exceeded collection construction, expansion, or depth limit |
| `500` | `text_limit` | Exceeded `1,048,576` UTF-16 units in text concatenation, Java results, response, or comparison |
| `500` | `java_failure` | Unmapped Java exception or invalid library return value |
| `500` | `internal_error` | Unexpected HTTP handler failure |

### Write requests

- Supported methods: `GET`, `POST`, `PUT`, `PATCH`, `DELETE`. Route uniqueness is keyed by `(method, path)`.
- Each `from body` input reads one field of a JSON object. The object must contain the exact declared fields (no coercion, no duplicate keys). Validation runs before executing any endpoint statements.
- Send `Content-Type: application/json` (and `Content-Length` over HTTPS for `POST`, `PUT`, and `PATCH`).
- `return … with STATUS` allows `200`, `201` (`POST`/`PUT` only), `204` (`return {} with 204`, no body), `400`, `404`, and `409`.

## Command line

Invoke with `./jingle`, `jingle` on `PATH`, or `java -jar cli/target/jingle.jar`.

| Command | Purpose |
| --- | --- |
| `jingle new PROJECT` | Scaffold starter [catalog](examples/catalog/) (refuses existing directory) |
| `jingle add resource NAME` | Scaffold a resource in the current directory |
| `jingle install [GROUP:ARTIFACT:VERSION]` | Restore locked dependencies or add/update a direct dependency |
| `jingle remove GROUP:ARTIFACT` | Remove a direct dependency and re-resolve |
| `jingle inspect PROJECT` | Print resources, response types, and mounted `/api` routes as JSON |
| `jingle mcp [--project DIR]` | Start read-only MCP stdio server (pinned with `--project`, or per-call `project`) |
| `jingle analyze PROJECT [--at FILE:LINE:COLUMN]` | Print semantic/impact JSON report (unknown position exits `2`) |
| `jingle check PATH [--json]` | Validate a project or single `.jgl` file |
| `jingle fmt PATH [--check]` | Format `.jgl` files canonically (4-space indent, LF, spacing); `--check` exits `1` without rewriting |
| `jingle db init|status|sync|backup|backups|restore PROJECT [...]` | Initialize, inspect, safely sync, back up, or restore the project database |
| `jingle db-init PROJECT [--database TARGET]` | Create initial database schema (alias for `jingle db init`) |
| `jingle audit PROJECT [--resource NAME] [--record ID] [--limit N] [--database TARGET] [--json]` | Inspect transactional `_jingle_audit_log` entries |
| `jingle user-add PROJECT EMAIL --password PASS [--role ROLE] [--database TARGET]` | Add a user account (or set `JINGLE_USER_PASSWORD`; default role `user`) |
| `jingle user-list PROJECT [--database TARGET]` | List user accounts (emails, roles, IDs) |
| `jingle user-remove PROJECT EMAIL [--database TARGET]` | Remove a user account and revoke its sessions |
| `jingle eval PROJECT TARGET [--method M] [--body JSON] [--database TARGET]` | Evaluate one `/api` request and print `{status, body}` JSON |
| `jingle run PROJECT [--port N] [--log-format F] [--database TARGET] [--host ADDR] [--tls-keystore FILE] [--watch]` | Serve HTTPS + `/web` console (default `127.0.0.1:8443`; `--port 0` picks free port; `--watch` live-reloads `.jgl` edits) |
| `jingle lsp` | Start LSP stdio server |
| `jingle --version`, `jingle --help` | Print version or usage |

- Options bind anywhere after the command (for example, `check --json PATH` or `check PATH --json`).
- Use `--` before filenames starting with `--`.
- **Exit codes:** `0` success (including `eval` returning HTTP 4xx/5xx), `1` source error (or `lsp` EOF before shutdown), `2` usage/file/encoding/startup error.

## Scheduled jobs

Declare recurring background jobs directly inside any `resource` or `web resource` block. Each job targets a zero-argument function in the same resource (including helpers calling `import java`):

```jingle
every 15 minutes
    run cleanup

every hour
    run heartbeat

every day at "09:30"
    run digest

schedule "*/5 * * * *"
    run sync
```

- **Supported schedules:** `every N second(s)|minute(s)|hour(s)`, singular `every second|minute|hour`, `every day at "HH:MM"` (24-hour UTC), and 5-field UTC cron expressions (`min hour dom month dow` with `*`, `*/step`, ranges, comma lists, and Sunday as `0` or `7`).
- **Runtime behavior:** Jobs run on daemon virtual threads during `jingle run` (restarted cleanly on `--watch` reloads). Each job has per-job overlap protection (skips concurrent triggers while still running) and failure isolation (logs `job_failed` without stopping the scheduler or server).

## Shared HTTPS

When running with a project database, Jingle also provides built-in user & session auth:

- **API:** `POST /api/auth/login` (`{email, password}` → `{token, user}` + `jingle_session` cookie), `POST /api/auth/logout`, `GET /api/auth/me` (accepts `Authorization: Bearer <token>` or session cookie).
- **Web:** `GET/POST /web/login` (Pebble sign-in page) and `POST /web/logout`.
- **Access rules:** Routes are authenticated by default (`401` when unauthenticated, `403` on role mismatch). On endpoints, optionally add `allow public` or `allow role "admin"`. On persistent resources, declare an `access` block using `has <ops>`, `public has <ops>`, or `role "NAME" has <ops>` (where `<ops>` is `all` or a comma-separated list of `create`, `find`, `list`, `update`, `replace`, `delete`).

- `--host ADDRESS` binds a specific interface (default: IPv4 loopback). Non-loopback addresses **require** both `--tls-keystore FILE` (PKCS#12 unlocked by `JINGLE_TLS_PASSWORD`) and `JINGLE_SHARED_PASSWORD`.
- Setting `JINGLE_SHARED_PASSWORD` enables HTTP Basic auth (username `jingle`) on the entire instance (including loopback). Responses set `Cache-Control: no-store`.
- Browser writes check origin/Fetch Metadata (`403` on cross-site). API writes require `Content-Type: application/json`.
- Both listener modes negotiate TLS 1.2 and 1.3. See [deployment guide](deployment.md).

## Server log

`jingle run` logs one line per event to stderr (pass `--log-format json` for JSON lines). Every response includes `X-Request-Id` (repeated as `requestId` in runtime error bodies).

```text
2026-12-18T15:04:05.123Z WARN  request id=0f3c… method=GET route=/greetings/{name} status=400 duration_ms=0.214 code=invalid_input field=visits
```

| Event | Level | Fields |
| --- | --- | --- |
| `server_started` | `INFO` | `address` |
| `request` | `INFO` / `WARN` (4xx) / `ERROR` (5xx) | `id`, `method`, `status`, `duration_ms`, optional `route`, `code`, `field`, `error`, `at` |
| `connection_failed` | `WARN` / `INFO` | `id`, `phase` (`handshake`/`read`/`write`), `error`, `at` |
| `malformed_request` | `WARN` | `id`, `status`, `error`, `at` |
| `worker_failed` | `ERROR` | `id`, `status`, `code`, `error`, `at` |
| `server_stopped` | `INFO` | `requests`, `uptime_ms` |

Raw targets, input values, headers, bodies, exception messages, and stack traces are **never** logged.

## Diagnostics

Positions are one-based (columns/lengths count UTF-16 code units). `check --json` emits `file`, `ok: true` (plus optional `warnings`), or `error` (plus optional `additional`).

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

- `error.import` supplies the exact `import` line to add for `JGL108` / `JGL203` when available.
- `error.field` on `JGL204` reports `endpoint`, `type`, `name`, `reason` (`MISSING`, `UNEXPECTED`, `WRONG_TYPE`), `expected`, `actual`, and `declaration`.
- `error.call` describes expected signatures for known function call errors.

| Code | Repair |
| --- | --- |
| `JGL001` | Fix expected syntax or statement boundary; remove any leftover `end`. |
| `JGL002` | Close string literal and check JSON escapes / Unicode surrogate pairs. |
| `JGL003` | Indent with exactly four spaces per level (no tabs). |
| `JGL101` | Start route with `/` and use supported path segments. |
| `JGL102` | Give each path placeholder a unique name. |
| `JGL103` | Make route distinct from earlier routes with the same method. |
| `JGL104` | Invalid `allow` / `role` rule; remove `allow authenticated` (authentication is now the default) and use `allow public` or `allow role "..."`. |
| `JGL105` | Match each path input 1:1 with a placeholder; disallow body on `GET`. |
| `JGL106` | Use each JSON key once per object level. |
| `JGL107` | Keep integer literals within signed 64-bit range. |
| `JGL108` | Check name, scope, and project directory; add suggested `import` if shown. |
| `JGL109` | Match declared type of binding, operand, condition, element, or list destination. |
| `JGL110` | Choose a fresh, non-colliding binding or import name. |
| `JGL111` | Break a circular dependency between shared values or functions. |
| `JGL112` | Reduce nesting depth (16 collections / 64 calls) or shared initializer size. |
| `JGL113` | Match argument count to the function's `accepts` declarations. |
| `JGL114` | Check classpath, exact Java signature, exception mappings, and move Java out of shared initializers. |
| `JGL115` | Handle fallible Java call directly with exhaustive `match`. |
| `JGL201` | Choose a non-reserved PascalCase resource name. |
| `JGL202` | Check resource directory layout, definition filename, and supporting files. |
| `JGL203` | Declare one unique type per file; add suggested `import` if shown. |
| `JGL204` | Match every field and type in the declared `200` response ([example](analysis.md#what-did-a-new-field-break)). |
| `JGL205` | Import a declared name using the canonical path shown in the error. |
| `JGL206` | Remove the unused import. |
| `JGL210` | Use supported stored field types/access rules and valid `references` targets. |
| `JGL211` | Declare valid `choice` values (at least two distinct non-empty strings) or valid `one of` literals. |
| `JGL220` | Declare a valid `every` interval, `every day at "HH:MM"` UTC time, or 5-field cron `schedule` targeting a zero-argument function. |
| `JGL301` | Warning: unused local/parameter or unreachable private helper/shared value. |
