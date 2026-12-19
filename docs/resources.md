# Resources and types

A resource owns a group of routes. Its directory supplies the URL prefix, and its singular definition file contains the endpoints. A health check or a computed report can serve requests without database configuration.

## Start a resource project

With the [built launcher](getting-started.md) on your PATH, start in an empty directory.

```sh
jingle new store
cd store
jingle add resource Customer
jingle check .
jingle eval . /api/customers
jingle inspect .
```

The new Customer endpoint is a public GET at the resource root. It returns an empty object with status 200. Review the access declaration before adding response data. The scaffolder refuses an existing resource directory. The project starter already contains Health and Report. To start with Customer alone, run `jingle add resource Customer` in an empty directory.

## Follow a typed response

From the Jingle repository root, try [the catalog](examples/catalog/).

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

The [health definition](examples/catalog/resources/health/health.jgl) imports `Status` from `types/status` and declares `returns Status`. Its [Status type](examples/catalog/types/status.jgl) lives at project scope. Health is API only. The report resource starts with `web`, so it also appears in the [web console](ui.md#choose-what-people-see). The [report definition](examples/catalog/resources/reports/report.jgl) imports a [private helper](examples/catalog/resources/reports/lib/labels.jgl) and the [Summary](examples/catalog/resources/reports/types/summary.jgl) type. Another resource can import `Summary` too, but not the helper.

In a copy, replace `true` in the health response with `42`. Checking the directory reports JGL204 because the successful response must contain a Boolean. Restore `true` and check again. The [reference](reference.md#resource-projects) covers placement, naming and type checking.

## Import what a file uses

A file sees only the names it declares or imports. The [report definition](examples/catalog/resources/reports/report.jgl) starts with two lines for the names it takes from other files.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"
```

`./` means a file in or below the importing file's directory. A file elsewhere, such as the Status type that Health imports, uses a path from the project root: `import Status from "types/status"`. A helper can be imported only within its resource, while any resource definition in the project can import a type. Type files cannot import. The [reference](reference.md#imports) has every rule.

In a copy of the catalog, delete the first line of `resources/reports/report.jgl` and check the project.

```sh
jingle check .
```

```text
resources/reports/report.jgl:7:26 [JGL108] Unknown name 'label'. Add 'import label from "./lib/labels"'.
```

Put the line back and check again. The project passes. In an editor, the quick fix **Import 'label' from './lib/labels'** adds it for you. If you change an import to a wrong path such as `./lib/Labels`, the JGL205 error names the right one. An import that nothing uses is JGL206. Delete it.

## Connect an agent over MCP

Register `jingle mcp` once. When the launcher is on the client's PATH, this configuration works across projects and machines. If a desktop client cannot find `jingle`, use the absolute launcher path on that machine. The launcher needs Java 21.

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

Every tool requires a `project` argument in this mode. Use the absolute path of the application containing `resources/` on the machine running the server. The agent supplies this path for each call. There is no current project carried over from a previous call. For example, pass the following to `explain_route` after replacing the sample directory with your catalog path.

```json
{"project":"/work/store","path":"/api/reports/{name}"}
```

The server can inspect any local Jingle project readable by its process. To limit access to one application, launch `jingle mcp --project /work/store` instead. In that mode the tools omit `project` from their input schemas and reject overrides. The examples below use this restricted mode. For a shared registration add `project` to each argument object, alongside `files` for `check_changes`.

The client starts a local process using [MCP standard I/O](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports). The server negotiates protocol revision `2025-11-25` and offers ten read-only [tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools).

| Tool | Arguments | Result |
| --- | --- | --- |
| `list_resources` | `{}` | Same inventory as `jingle inspect .`, including persistent model fields |
| `inspect_resource` | `{"name":"Report"}` | Resource routes, console visibility, storage flag and types owned by the resource |
| `explain_route` | `{"path":"/api/reports/{name}"}` | Exact mounted path, access, inputs, declared response type and source location |
| `check_project` | `{}` | Successful check with any warnings, or [source diagnostics](reference.md#diagnostics) |
| `check_changes` | A `files` object with paths and full source text | [Check proposed files together](#try-a-field-change-without-writing-files) against saved siblings |
| `list_symbols` | `{}` or `{"query":"label"}` | Declarations with IDs, optionally filtered by case-sensitive name substring |
| `analyze_project` | `{}` | Same symbols, references, calls, typed response values, effects and warnings as `jingle analyze .` |
| `analyze_impact` | `{"symbol":"resources/reports/lib/labels.jgl:1:10"}` | Signature, captures, effects, references, outgoing calls, affected declarations and typed response values |
| `call_hierarchy` | `{"symbol":"resources/reports/lib/labels.jgl:1:10"}` | Direct incoming and outgoing calls with [argument and branch dependencies](analysis.md#which-calls-need-another-result-first) |
| `preview_rename` | `{"symbol":"resources/reports/lib/labels.jgl:1:10","newName":"heading"}` | Validated replacement spans with new text, or a reason the rename was rejected |

In the catalog, `list_symbols` with query `label` returns both a function and a field. Use the function’s ID with `call_hierarchy` to find `GET /reports/{name}`. Preview renaming it to `heading`. Expect edits in the helper, the import line and the call in the report definition. The JSON key and the field in Summary stay unchanged. [Trace the same change in the CLI](analysis.md).

Use the exact ID of a declaration from the current inventory. The server compares IDs to declarations in the selected project and never opens a path supplied as an ID. IDs use one-based UTF-16 source positions. Refresh them after changes. A rename preview contains proposed replacements only. Apply them in a separate editor workflow and check the result.

Point the server at the catalog and ask the agent which file defines the route for a report and what a successful response contains. Check its answer against the inventory. Each call reads saved files again. Invalid source yields diagnostics. An agent can still check a proposed repair with `check_changes`. The tools cannot edit files or run endpoints. Only attach projects whose declarations and diagnostics you intend to share with the client.

## Try a field change without writing files

Run against the catalog. Send these arguments to `check_changes` to add a required field to `Summary`.

```json
{
  "files": {
    "resources/reports/types/summary.jgl": "type Summary\n    has label as Text\n    has greeting as Text\n"
  }
}
```

Expect `isError: true` with JGL204. The field diagnostic identifies the route and the new declaration. Its `field.endpoint` is `GET /reports/{name}` and `field.declaration` points to `greeting` on line 3 of the proposed type. Its missing value is in `resources/reports/report.jgl`. Now send all three files together. The report imports `welcome` from the new helper file.

```json
{
  "files": {
    "resources/reports/types/summary.jgl": "type Summary\n    has label as Text\n    has greeting as Text\n",
    "resources/reports/report.jgl": "import label from \"./lib/labels\"\nimport Summary from \"./types/summary\"\nimport welcome from \"./lib/greeting\"\n\nresource Report\n    endpoint GET \"/{name}\" returns Summary\n        allow public\n        accepts name as Text from path\n        return {\"label\": label(name), \"greeting\": welcome} with 200\n",
    "resources/reports/lib/greeting.jgl": "let welcome as Text be \"hello\"\n"
  }
}
```

Expect `{"ok":true}` in `structuredContent`. A subsequent `list_symbols` with query `welcome` still finds nothing. Every call starts from the saved project.

Supply one or more complete additions or replacements. Use project-relative `.jgl` paths under `resources/` or `types/` with forward slashes. Absolute paths, parent traversal, symlink traversal and deletions are unsupported. The server runs the same checks as `check_project`. It discards the proposed texts after the call.
