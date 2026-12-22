---
name: jingle
description: Build, change, debug, format, or review Jingle applications. Use for .jgl files, Jingle API contracts, persistent JDBC/SQLite resources, built-in user auth, /openapi.json, the Pebble /web console, Java imports, or the Jingle CLI, LSP, and MCP tools.
---

# Work with Jingle Applications

Jingle is a readable, statically checked, indentation-based JVM language for typed JSON APIs, persistent databases, and auto-generated `/web` consoles.

## 1. Project layout & `jingle.toml`

Every runnable application is a directory containing `resources/`:

```text
my-app/
├── jingle.toml                    # Optional app name, [database], [dependencies]
├── jingle.lock                    # Locked Maven JARs + SHA-256 hashes (if using deps)
├── AGENTS.md                      # Agent instructions for this project
├── CLAUDE.md                      # Imports AGENTS.md for Claude Code
├── .agents/skills/jingle/SKILL.md # This skill
├── types/
│   └── status.jgl                 # Project-wide response type (1 type per file)
└── resources/
    ├── health/
    │   └── health.jgl             # API-only resource -> /api/health
    └── items/
        ├── item.jgl               # Web resource -> /api/items & /web/items
        ├── lib/
        │   └── helpers.jgl        # Private helpers (importable only inside items/)
        └── types/
            └── summary.jgl        # Resource-owned type (importable anywhere)
```

- **Naming:** Resource folder is plural `snake_case`, file is singular `snake_case.jgl`, declaration is `PascalCase`.
- **Nested sections:** Placing resources inside a parent folder (e.g. `resources/sales/companies/company.jgl`, `resources/ops/notes/note.jgl`) automatically prefixes both API routes (`/api/sales/companies`) and `/web` routes (`/web/sales/companies`), and groups them under **Sales** / **Ops** headings on the `/web` home screen. SQL table names stay simple (`companies`, `notes`).
- **Imports:** Put imports first, omit `.jgl`, use `./` for descendants of the current file's directory, or project-root-relative paths otherwise.
- **`jingle.toml`** (optional):
  ```toml
  name = "My App"

  [database]
  url = "jdbc:postgresql://localhost:5432/myapp"
  username = "app"
  password = "secret"

  [dependencies]
  "org.apache.commons:commons-lang3" = "3.17.0"
  ```
  - Without `[database]`, persistent resources default to local SQLite at `PROJECT/jingle.sqlite`.
  - With `[database]`, Jingle connects via JDBC + **HikariCP** connection pooling (add the matching JDBC driver JAR under `[dependencies]`, and prefer `JINGLE_DATABASE_URL` / `JINGLE_DATABASE_USER` / `JINGLE_DATABASE_PASSWORD` env vars over committing plaintext passwords).

## 2. Language syntax & types

- **Indentation:** 4 spaces per block, closed by dedenting. Always run `jingle fmt` to keep canonical style.
- **Primitive & validated scalar types:**
  - `Text` (UTF-16 string)
  - `Number` (64-bit whole integer; supports `plus`, `minus`, `times`, `divided by`)
  - `Boolean` (`true` / `false`)
  - `UUID` (canonical lowercase hyphenated UUID on output)
  - `Email` (validated email format)
  - `URL` (validated `http://` / `https://` URL)
  - `Timestamp` (validated ISO-8601 UTC timestamp, e.g. `2026-12-20T12:00:00Z`)
  - `Decimal` (exact monetary/decimal string, up to 15 whole digits and 4 decimal places)
  - Inline `one of "a", "b"` on persistent fields, or reusable `choice Name` declarations under `types/` (1 choice per file, one quoted string per line)
- **Container & wrapper types:**
  - `List of T` (immutable list; iterate with bounded `for each` blocks)
  - `Optional of T` (`present <value>` / `absent`)
  - `Result of T or E` (`success <value>` / `failure <error>`)
- **Conditions & expressions:**
  - Comparisons: `is`, `is not`, `is less than`, `is less than or equal to`, `is greater than`, `is greater than or equal to`
  - Boolean logic: `and`, `or`, unary `not`, grouping parentheses `(...)`
  - Branching: `if` / `else if` / `else` in both endpoints and pure functions
  - Local bindings: `let total as Number be price times quantity`
- **Endpoints:**
  - Mount under `/api/<plural>` (for example, `endpoint GET "/{id}"` in `resources/items/item.jgl` mounts at `GET /api/items/{id}`).
  - Endpoints are authenticated by default; optionally add `allow public` or `allow role "NAME"` first.
  - Declare inputs (`accepts <name> as <Type> from path|query|body`) before statements.
  - Every branch must end in a response: `return { "key": value } with 200` (or `return {} with 204`). Quoted keys are required in response objects.
  - `returns TypeName` checks the exact shape of every `200` response branch.
- **Web console visibility:** Use `web resource` or `persistent web resource` to expose routes automatically at `/web` (rendered via Pebble templates + htmx with strict CSP and smart `email`/`url`/`numeric`/`decimal` inputs).

## 3. Persistent resources (SQLite & JDBC)

Declare a `persistent resource` or `persistent web resource` with `has` fields at the top and explicit access rules:

```jingle
persistent web resource Note
    has title as Text
    has authorEmail as Email
    has amount as Decimal optional
    has pinned as Boolean default false
    has status as one of "open", "archived" default "open"
    has priority as Priority default "medium"
    has companyId as UUID references Company
    access
        public has list, find
        has create, update, replace
        role "admin" has delete
```

- Every record automatically gets a generated UUID `id` (omit `id` from write bodies).
- Modifiers (in order): `optional`, `unique`, `default <literal>` or `references <Resource>`.
- Pagination on `list`: `?limit=1..100` (default `25`), pass returned `next` as `?after=CURSOR`.
- `update` (`PATCH /{id}`) updates only the fields present in the body; omitted fields keep their existing values.
- `replace` (`PUT /{id}`) is a whole-record write; omitted optional fields with defaults reapply their default.
- Choice fields (`one of` or reusable `choice Name`) enforce SQL `CHECK` constraints, emit OpenAPI `enum`, and render `<select>` dropdowns in `/web`.
- Every successful `create`, `update`, `replace`, or `delete` records a transactional entry (with authenticated `actor`) in `_jingle_audit_log`, viewable via `jingle audit` and, for `admin` users, `GET /api/_audit`, `/web/_audit`, and the **History** section in record drawers.
- Errors: `400` invalid input, `401` unauthenticated, `403` forbidden, `404` missing ID, `409` `storage_conflict`, `503` `storage_unavailable`, `500` `storage_failure`.

## 4. Built-in auth & users

When running with a project database, Jingle provides PBKDF2-HMAC-SHA256 user accounts and SHA-256-hashed opaque session tokens in `_jingle_users` and `_jingle_sessions` (ignored by schema drift checks):

- **CLI user management:**
  ```sh
  jingle user-add PROJECT admin@example.com --password SECRET --role admin
  jingle user-list PROJECT
  jingle user-remove PROJECT admin@example.com
  ```
  (Set `JINGLE_USER_PASSWORD` instead of `--password` to avoid putting secrets in shell history.)
- **Auth API:**
  - `POST /api/auth/login` (`{"email":"...","password":"..."}` → `200 {"token":"...","user":{"id","email","role"}}` + `HttpOnly; SameSite=Strict; Secure` `jingle_session` cookie)
  - `POST /api/auth/logout` (`204`, deletes session & clears cookie)
  - `GET /api/auth/me` (`Authorization: Bearer <token>` or cookie → `200` or `401`)
- **Web auth:** `GET/POST /web/login` (CSP-safe Pebble sign-in page) and `POST /web/logout`.
- **Enforcement:** Routes require a valid session by default (`401`); `allow role "admin"` / `role "admin" has ...` requires matching role (`403`); `allow public` / `public has ...` opens a route publicly.

## 5. CLI workflow & verification

```sh
# Scaffold & grow
jingle new my-app
jingle add resource order_item

# Check, format, and inspect
jingle check PROJECT --json          # Structured diagnostics (Rust-style in text mode)
jingle fmt PROJECT                   # Canonical 4-space formatting
jingle fmt PROJECT --check           # Exit 1 if unformatted without rewriting
jingle inspect PROJECT               # Routes, access rules, types, and models JSON
jingle analyze PROJECT --at FILE:L:C # Impact graph (1-based line & column)

# Database, audit log & users
jingle db init PROJECT [--database FILE_OR_JDBC_URL]
jingle db status PROJECT [--database FILE_OR_JDBC_URL]
jingle db sync PROJECT [--plan] [--database FILE_OR_JDBC_URL]
jingle db backup PROJECT [--out FILE] [--database FILE_OR_JDBC_URL]
jingle db backups PROJECT [--database FILE_OR_JDBC_URL]
jingle db restore PROJECT --file BACKUP [--database FILE_OR_JDBC_URL]
jingle audit PROJECT [--resource NAME] [--record ID] [--limit N] [--database FILE_OR_JDBC_URL]

# Test one endpoint without starting the server
jingle eval PROJECT '/api/items?limit=10'
jingle eval PROJECT /api/items --method POST --body '{"title":"Hi"}'

# Run HTTPS + /web + /openapi.json with live reload
jingle run PROJECT --port 0 --watch
```

- `eval` exits `0` even on HTTP `4xx`/`5xx` — always assert both `status` and `body`.
- `GET /openapi.json` serves an auto-generated OpenAPI 3.1.0 spec (updates live with `--watch`).
- `jingle lsp` provides diagnostics and `textDocument/formatting` over stdio.
- For shared team deployments, non-loopback `--host` requires `--tls-keystore` (`JINGLE_TLS_PASSWORD`) and `JINGLE_SHARED_PASSWORD`.

## 6. MCP tools (if connected)

- **Inventory & contracts:** `list_resources`, `inspect_resource`, `explain_route`
- **Impact & refactoring:** `list_symbols`, `analyze_impact`, `call_hierarchy`, `preview_rename`
- **Safe editing & formatting:** `check_changes` (validates proposed `.jgl` overlays without writing), `format_source` (returns canonically formatted `.jgl`)
- With an unpinned `jingle mcp`, pass `project` (absolute path) on every call. With `jingle mcp --project DIR`, omit it.

## 7. Java interop & dependencies

- Bind exact `public static` methods with `import java "pkg.Class.method" as alias`, declaring `accepts`, `returns`, and any `fails with Variant on "ExceptionClass"`.
- Fallible imports require an exhaustive `match alias(...)` with `on success name` and every declared failure variant.
- Manage Maven Central JARs with `jingle install [GROUP:ARTIFACT:VERSION]` and `jingle remove GROUP:ARTIFACT`. Review any added JAR before running, because Java calls execute with full JVM permissions.

## 8. Scheduled background jobs

Declare recurring tasks inside any `resource` or `web resource` targeting a zero-argument function in the same resource:

```jingle
every 15 minutes
    run cleanup

every day at "09:30"
    run digest

schedule "*/5 * * * *"
    run sync
```

- Supports `every N second(s)|minute(s)|hour(s)`, `every second|minute|hour`, `every day at "HH:MM"` (UTC), and 5-field UTC cron.
- Runs automatically on virtual threads during `jingle run` with overlap protection and failure isolation.
