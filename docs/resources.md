# Resources and types

A resource owns a group of routes. Its directory supplies the URL prefix, and its singular definition file contains the endpoints. A health check or a computed report can serve requests without database configuration.

## Start a resource project

With the [built launcher](getting-started.md) on your PATH, start in an empty directory.

```sh
mkdir store
cd store
jingle add resource Customer
jingle add resource Report
jingle check .
jingle eval . /customers
jingle inspect .
```

The starter is a public GET at the resource root. It returns an empty object with status 200. Review the access declaration before adding response data. The scaffolder refuses an existing resource directory. Use `jingle new --project` for the separate [shared source layout](getting-started.md#work-with-multiple-files).

## Follow a typed response

From the Jingle repository root, try [the catalog](examples/catalog/).

```sh
./jingle check docs/examples/catalog
./jingle eval docs/examples/catalog /health
./jingle eval docs/examples/catalog /reports/Ada
./jingle inspect docs/examples/catalog
```

```text
OK docs/examples/catalog
{"status":200,"body":{"ready":true}}
{"status":200,"body":{"label":"Report for Ada"}}
```

The [health definition](examples/catalog/resources/health/health.jgl) declares `returns Status`. Its [Status type](examples/catalog/types/status.jgl) lives at project scope. The [report definition](examples/catalog/resources/reports/report.jgl) uses a [private helper](examples/catalog/resources/reports/lib/labels.jgl) and exposes [Summary](examples/catalog/resources/reports/types/summary.jgl) to the project.

In a copy, replace `true` in the health response with `42`. Checking the directory reports JGL204 because the successful response must contain a Boolean. Restore `true` and check again. The [reference](reference.md#resource-projects) covers placement, naming and type checking.

## Connect an agent over MCP

Run `jingle mcp` from the project or pass a directory explicitly. For a client that accepts an `mcpServers` configuration, replace both absolute paths below. Use the launcher built from this checkout.

```json
{
  "mcpServers": {
    "jingle": {
      "command": "/absolute/path/to/jingle",
      "args": ["mcp", "--project", "/absolute/path/to/store"]
    }
  }
}
```

The client starts a local process using [MCP standard I/O](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports). The server negotiates protocol revision `2025-11-25` and offers four read-only [tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools).

| Tool | Arguments | Result |
| --- | --- | --- |
| `list_resources` | `{}` | Same inventory as `jingle inspect .`, including standalone routes in shared source projects |
| `inspect_resource` | `{"name":"Report"}` | Resource routes, storage flag and types owned by the resource |
| `explain_route` | `{"path":"/reports/{name}"}` | Exact template, access, inputs, declared response type and source location |
| `check_project` | `{}` | Successful check or first diagnostic |

Point the server at the catalog and ask the agent which file defines the route for a report and what a successful response contains. Check its answer against the inventory. Each call reads saved files again. Invalid source yields a tool error until repaired. The tools cannot edit files, run endpoints or change the project directory. Only attach projects whose declarations and diagnostics you intend to share with the client.
