# Appendix A — Developer desk reference

[Contents](README.md) · [Previous: Inside Jingle](16-internals.md) · [Next: Exercises](appendix-b-exercises.md)

This is a compact lookup sheet, not another specification. Follow the [reference](../reference.md) or [grammar](../../spec/v0.ebnf) for edge cases, and the relevant chapter for an explanation.

## A.1 Source vocabulary

These are declaration and expression patterns; replace the illustrative names and expressions with your actual declarations. They are not one complete program.

| Purpose | Form |
| --- | --- |
| Resource | `resource Name`, `web resource Name` |
| Persistent resource | `persistent resource Name`, `persistent web resource Name` |
| Named object type | `type Name`, followed by indented `has field as Type` |
| Import | `import Name from "./path/name"` |
| Helper | `function name returns Type`, indented parameters and body |
| Parameter | `accepts name as Type` |
| Route | `endpoint GET "/path/{id}"` |
| Input | `accepts id as Text from path`; likewise query or body |
| Typed response | `endpoint GET "/" returns Type` |
| Local binding | `let name as Type be expression` |
| Return from helper | `return expression` |
| Return from endpoint | `return expression with 200` |
| Branch | `if condition`, `else if condition`, `else` |
| Result | `Result of Type or Type`, `success (...)`, `failure (...)` |
| Optional | `Optional of Type`, `present (...)`, `absent` |
| Match | `match expression`, indented `on ...` arms |
| List | `List of Type`, `[expression, expression]` |
| Persistent field | `has field as Type required`; modifiers optional, default, unique, references |
| Endpoint authorization | `allow public`, `allow role "admin"` |
| CRUD authorization | `access`, indented `has list, find`, `public has list`, or `role "admin" has delete` |
| Background work | `every hour`, indented `run functionName` |

Use four-space indents and explicit types. Reuse named types when they make a domain concept clearer. See Chapters 3–7 and 9 for the constraints on declarations and Chapter 11 for Java interop.

## A.2 CLI commands

Run from the repository root using `./jingle` unless executing an installed CLI.

| Command | Purpose |
| --- | --- |
| `check PATH --json` | Check a file or project, machine-readable diagnostics |
| `fmt PATH --check` | Verify formatting without editing files |
| `fmt PATH` | Apply canonical formatting |
| `inspect PROJECT` | Describe a project |
| `analyze PROJECT --at FILE:LINE:COLUMN` | Semantic and impact inspection |
| `eval PROJECT TARGET --method METHOD --body JSON` | Evaluate a request (CLI principal) |
| `run PROJECT --port N --watch` | Start HTTPS, reload development edits |
| `db init PROJECT --database TARGET` | Initialize schema |
| `db status PROJECT --database TARGET` | Inspect existing schema |
| `db sync PROJECT --plan --database TARGET` | Preview synchronization |
| `db sync PROJECT --database TARGET` | Apply supported changes |
| `db backup PROJECT --out FILE --database TARGET` | Write backup |
| `db backups PROJECT` | List known backups |
| `db restore PROJECT --file BACKUP --database TARGET` | Restore data; mutates storage |
| `audit PROJECT --resource NAME --limit N --json` | Inspect audit records |
| `user-add PROJECT EMAIL --role ROLE` | Create account; set password separately using environment |
| `user-list PROJECT` | Inspect accounts |
| `user-remove PROJECT EMAIL` | Delete account and revoke sessions |
| `install [GROUP:ARTIFACT:VERSION]` | Restore or resolve lock in current project |
| `remove GROUP:ARTIFACT` | Remove direct dependency in current project |
| `mcp --project DIR` | Start pinned read-only MCP server |
| `lsp` | Start editor server |
| `--help`, `--version` | Usage and version |

Most project operations that use storage accept `--database TARGET`. Consult the full CLI reference for exact arguments. Exit 0 means command success (including a successfully evaluated HTTP error response); exit 1 signals a source error or format-check failure; exit 2 means usage, file, encoding or startup error.

## A.3 Response status and source error triage

| Status | Typical meaning |
| --- | --- |
| 200 | Normal successful response |
| 201 | Creation; permitted explicit response for POST/PUT |
| 204 | Successful empty response |
| 400 | Invalid input or domain rejection |
| 401 | Missing/invalid authentication |
| 403 | Role or origin-policy rejection |
| 404 | Route or entity not found; explicit absence |
| 409 | Conflict, such as unique constraint |
| 413 | Oversize request body |
| 431 | Oversize HTTP headers |
| 500 | Runtime failure; inspect request ID and logs |

Runtime HTTP responses and source diagnostics are different systems. Selected diagnostics:

| Diagnostic | First place to look |
| --- | --- |
| JGL001 | Syntax or required declaration form |
| JGL104 | Access rule |
| JGL105 | Route parameters or body source |
| JGL108 | Name or missing helper import |
| JGL109 | Type mismatch |
| JGL112 | Nesting or initialization limits |
| JGL115 | Fallible Java match |
| JGL202 | Project structure |
| JGL203 | Type declaration or type import |
| JGL204 | Declared response shape |
| JGL205 | Import path or scope |
| JGL206 | Unused import |
| JGL220 | Job schedule or target |

Read the complete messages and source positions before changing code. The [diagnostics reference](../reference.md) contains the complete rules and repair hints.

## A.4 Selected limits

These bounds apply in their specific contexts, not universally to all data stored by a service.

| Context | Limit |
| --- | ---: |
| Signed Number | -2^63 to 2^63 - 1 |
| Combined control-flow nesting | 32 |
| Array/object nesting | 16 |
| Constructed collection elements/nested fields per bounded evaluation context | 10,000 |
| Concurrent active collection expressions | 64 |
| Nested calls / total calls per request | 64 / 10,000 |
| Text expansion per bounded evaluation context (UTF-16 units) | 1,048,576 |
| Persistent declared fields | 32 plus generated id |
| Persistent Text field (UTF-16 units) | 4,096 |
| Generated list page size | Default 25, maximum 100 |
| Request target (UTF-16 units) | 8,192 |
| Request body (bytes) | 1,048,576 |
| HTTPS request head | 16 KiB |

## A.5 Glossary

- **Resource:** a named unit of the application, with explicit route declarations and/or generated persistence behavior.
- **Persistent resource:** a resource whose field declarations describe stored records and generated CRUD operations.
- **Endpoint:** a method/path contract with accepted inputs, authorization and response behavior.
- **Type:** a description checked against a value or response shape.
- **Binding:** a local, shared or imported name with a declared meaning.
- **Result:** a typed success or failure value.
- **Optional:** a typed present or absent value.
- **Principal:** the identity and authorization context under which an operation is evaluated.
- **Lockfile:** resolved dependency versions and hashes used to restore artifacts.
- **Semantic model:** structured facts about checked program meaning, including symbols, references, calls and effects.
- **Audit entry:** recorded generated storage mutation and associated context.
- **Schema drift:** mismatch between deployed declarations and database state.
- **MCP:** standard protocol providing assistant-facing project inspection tools.
- **LSP:** standard protocol providing editor-facing language services.
