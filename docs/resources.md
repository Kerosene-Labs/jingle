# Resources, Types, and MCP

Every Jingle service is organized around **resources**. Each resource owns a URL prefix, its own helper scope, and a singular definition file containing its endpoints (or persistent fields). Shared or resource-owned **types** describe checked `200` response shapes.

## Project layout

```text
my-service/
├── jingle.toml                    # Optional app display name, [database], and Maven dependencies
├── types/
│   └── status.jgl                 # Project-wide type (importable by any resource)
└── resources/
    ├── health/
    │   └── health.jgl             # API-only resource → /api/health
    └── reports/
        ├── report.jgl             # Web resource → /api/reports/{name} & /web
        ├── lib/
        │   └── labels.jgl         # Private helper (importable only in reports/)
        └── types/
            └── summary.jgl        # Resource type (importable by any resource)
```

| Path | Rule |
| --- | --- |
| `resources/<plural>/<singular>.jgl` | One resource per directory (PascalCase declaration, snake_case file, plural folder). |
| `types/<name>.jgl` | One `type Name` per file; visible to every resource definition via import. |
| `resources/<plural>/types/<name>.jgl` | Same rules as project-level types; grouped next to the owning resource. |
| `resources/<plural>/lib/**/*.jgl` | Private functions, shared values, and `import java` aliases for that resource only. |
| `resources/<plural>/service.jgl` | Recognized helper file in the resource root. |
| `validation.jgl`, `policy.jgl`, `events.jgl`, `errors.jgl`, `tests.jgl` | Reserved supporting filenames (currently comments/blank lines only). |

See the [project structure reference](reference.md#resource-projects) for reserved names, symlink rules, and full layout checks.

## Scaffold a resource

With `jingle` on your `PATH`:

```sh
jingle new store
cd store
jingle add resource Customer
jingle check .
jingle eval . /api/customers
jingle inspect .
```

`jingle add resource Customer` creates `resources/customers/customer.jgl` with a starter public `GET /` endpoint returning `{}` with status `200`. It refuses to overwrite an existing directory or use a reserved name.

> **Note:** `jingle new` already includes `Health` and `Report`. To start with `Customer` alone, run `jingle add resource Customer` in an empty directory.

## Follow a typed response

Try the [catalog example](examples/catalog/) from the repository root:

```sh
./jingle check docs/examples/catalog
./jingle eval docs/examples/catalog /api/health
./jingle eval docs/examples/catalog /api/reports/Ada
./jingle inspect docs/examples/catalog
```

```text
OK docs/examples/catalog
{"status":200,"body":{"ready":true}}
{"status":200,"body":{"label":"Report for Ada"}}
```

- [`health.jgl`](examples/catalog/resources/health/health.jgl) imports `Status` from `types/status` and declares `returns Status`. Because it omits `web`, it is API-only.
- [`report.jgl`](examples/catalog/resources/reports/report.jgl) declares `web resource Report`, so it appears in the [web console](ui.md) as well as `/api/reports/{name}`. It imports a [private helper](examples/catalog/resources/reports/lib/labels.jgl) and [`Summary`](examples/catalog/resources/reports/types/summary.jgl).
- Another resource can import `Summary`, **never** `lib/labels.jgl`.

Try changing `true` to `42` in a copy of `health.jgl` and running `jingle check`: Jingle fails with `JGL204` because `Status` requires a `Boolean`.

## Imports

A file sees **only** the names it declares and the names it imports—no wildcards, no aliases, no re-exports, and one import per line:

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"
```

| Target location | Path form | Example |
| --- | --- | --- |
| Same directory or below | Starts with `./` | `"./lib/labels"` |
| Anywhere else in the project | Project-root relative | `"types/status"` |

Omit `.jgl` and use forward slashes. See the [imports reference](reference.md#imports) for every rule and error code.

- **Missing import (`JGL108` / `JGL203`):** The diagnostic tells you the exact `import` line to add (and LSP offers a quick fix).
- **Wrong path or name (`JGL205`):** The message gives the canonical path or a spelling suggestion.
- **Unused import (`JGL206`):** Remove the unused line; rename previews are disabled until the project checks cleanly.

## Connect an agent over MCP

Jingle ships a built-in, **read-only** [MCP server](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) (`jingle mcp`) over standard I/O. It lets coding agents inspect contracts, trace impact, preview renames, and validate proposed file edits without writing to disk or running endpoints.

### Register the server

Add `jingle mcp` to your MCP client configuration (use the absolute path to `jingle` if the client doesn't inherit your `PATH`):

```json
{
  "mcpServers": {
    "jingle": {
      "command": "jingle",
      "args": ["mcp"]
    }
  }
}
```

In this shared mode, **every tool call requires an absolute `project` path** pointing to the directory containing `resources/`:

```json
{"project": "/work/store", "path": "/api/reports/{name}"}
```

To pin the server to a single application and disallow overrides, start it with `--project /work/store` instead:

```sh
jingle mcp --project /work/store
```

In pinned mode, `project` is omitted from tool schemas. The examples below assume pinned mode.

### Available tools

Protocol revision: `2025-11-25` (10 read-only tools):

| Tool | Example arguments | What it returns |
| --- | --- | --- |
| `list_resources` | `{}` | Same inventory as `jingle inspect`, including persistent fields |
| `inspect_resource` | `{"name":"Report"}` | Routes, console visibility, storage flag, and owned types |
| `explain_route` | `{"path":"/api/reports/{name}"}` | Mounted path, access rule, inputs, response type, and source location |
| `check_project` | `{}` | Pass/warnings or structured [diagnostics](reference.md#diagnostics) |
| `check_changes` | `{"files":{...}}` | Check proposed file edits together with saved sibling files |
| `format_source` | `{"files":{...}}` | Return canonically formatted `.jgl` contents without writing files |
| `list_symbols` | `{"query":"label"}` | Declarations with IDs (optional case-sensitive substring filter) |
| `analyze_project` | `{}` | Full symbols, references, calls, responses, effects, and warnings |
| `analyze_impact` | `{"symbol":"resources/reports/lib/labels.jgl:1:10"}` | Signature, captures, effects, callers, and affected declarations |
| `call_hierarchy` | `{"symbol":"resources/reports/lib/labels.jgl:1:10"}` | Incoming/outgoing calls with [argument and branch guards](analysis.md#which-calls-need-another-result-first) |
| `preview_rename` | `{"symbol":"resources/reports/lib/labels.jgl:1:10","newName":"heading"}` | Validated edit spans (or why the rename was rejected) |

> **Tip:** Symbol IDs use one-based UTF-16 `file:line:column` positions. Refresh them after edits.

### Try a field change without writing files

Send proposed edits to `check_changes` to verify a breaking change before touching disk:

```json
{
  "files": {
    "resources/reports/types/summary.jgl": "type Summary\n    has label as Text\n    has greeting as Text\n"
  }
}
```

Expect `isError: true` with `JGL204`: `field.endpoint` names `GET /reports/{name}`, `field.declaration` points to `greeting` on line 3 of the proposed type, and the error points to the missing key in `resources/reports/report.jgl`.

Now pass all three files together:

```json
{
  "files": {
    "resources/reports/types/summary.jgl": "type Summary\n    has label as Text\n    has greeting as Text\n",
    "resources/reports/report.jgl": "import label from \"./lib/labels\"\nimport Summary from \"./types/summary\"\nimport welcome from \"./lib/greeting\"\n\nresource Report\n    endpoint GET \"/{name}\" returns Summary\n        allow public\n        accepts name as Text from path\n        return {\"label\": label(name), \"greeting\": welcome} with 200\n",
    "resources/reports/lib/greeting.jgl": "let welcome as Text be \"hello\"\n"
  }
}
```

Expect `{"ok":true}` in `structuredContent`. Nothing is saved to disk—every MCP call starts fresh from saved files.
