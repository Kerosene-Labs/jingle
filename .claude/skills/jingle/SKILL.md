---
name: jingle
description: Build, change, debug, or review Jingle applications. Use for .jgl files, Jingle API contracts, SQLite resources, the web console, Java imports, or the Jingle CLI and MCP tools.
---

# Work with Jingle applications

## Choose the project and runtime

- Find the application directory containing `resources/`, with an optional `jingle.toml` or `jingle.lock`. Pass that directory to `check`, `eval`, `run`, `inspect`, and `analyze`. A lone `.jgl` file is suitable for `check`. To run an endpoint, put it in a resource project.
- Use the installed `jingle` command or `java -jar /path/to/jingle.jar`. In the Jingle language checkout, use the absolute path to its `jingle` launcher when working from another directory. Use JDK 21 with `keytool` for local HTTPS. Check `jingle --version` and `jingle --help` when working with a runtime from a different revision. See [build setup](../../../docs/getting-started.md#build-once) if a runtime is missing.
- For a new application, run `jingle new PROJECT` with an unused destination. It scaffolds a catalog with report and health routes. For an existing application, run `jingle add resource NAME` from the application root to apply the naming convention. Match the request to the generated project path and inspect its routes before replacing starter code.
- Use the checked-in [language reference](../../../docs/reference.md) and [runnable examples](../../../docs/examples/) for features supported by this checkout. For changes to the interpreter or tooling itself, follow the repository's [engineering instructions](../../../AGENTS.md).

## Understand the contract before editing

1. Check the project with `jingle check PROJECT --json`. The diagnostic's file, code, and span identify the first source error. Rerun after each root-cause fix.
2. Run `jingle inspect PROJECT` to see mounted routes, input and response shapes, console visibility, and persistent models. For a helper, type field, or import that may affect other routes, use `jingle analyze PROJECT --at FILE:LINE:COLUMN`. Supply a project-relative source path and a one-based position on the symbol.
3. Decide which method, mounted path, inputs, status, and response fields the user expects. When modifying a contract, trace the other consumers and update the affected declarations and responses together.

### Use MCP if connected

- Use `list_resources` or `inspect_resource` for inventory, and `explain_route` with the exact mounted template such as `/api/reports/{name}`.
- Use `list_symbols` to obtain current symbol IDs. Pass the exact ID to `analyze_impact`, `call_hierarchy`, or `preview_rename`. Refresh IDs after source edits.
- Use `check_changes` to preview related additions or replacements in one call. Supply `files` as a map of project-relative `.jgl` paths to full proposed source. Previews are discarded after the call. Check again after applying an edit.
- With an unpinned `jingle mcp` server, include the absolute application path as `project` on every call. With `jingle mcp --project DIR`, omit `project`. MCP reads saved source and checks overlays. Use the editor to write files and `eval` to run endpoints. See [tool schemas and registration](../../../docs/resources.md#connect-an-agent-over-mcp).

## Write source that matches the project

- Resource definitions live at paths such as `resources/order_items/order_item.jgl`. Put private helpers under that resource's `lib/` and named response types under its `types/` or the project's `types/`. Use one type declaration per type file. Imports go first, omit `.jgl`, and use `./` for descendants of the current file's directory or a project-root-relative path otherwise. Import helpers within their owning resource. Resource definitions can import response types from elsewhere in the project.
- Indent blocks four spaces and close them by dedenting. Use explicit local types such as `let names as List of Text be []`. Iterate with bounded `for each` blocks. For syntax, start with the [catalog](../../../docs/examples/catalog/) or [list and loop example](../../../docs/examples/people/).
- An endpoint in `resources/greetings/greeting.jgl` declared as `endpoint GET "/{name}"` mounts at `/api/greetings/{name}`. Put `allow public` first, then declare path, query, or JSON body bindings before statements. A path placeholder needs its own binding. Overlapping path templates conflict for the same method, even if their input types differ.
- Body fields in handwritten endpoints match the declared `from body` fields exactly. A JSON string containing digits is still a string. `returns TypeName` checks the exact shape of every `200` response branch. Each branch must end in a response. An explicit `204` uses `return {} with 204`.
- Mark a resource `web resource` or `persistent web resource` to expose its operations through browser forms at `/web`. The `web` modifier controls console visibility. Access comes from the endpoint or resource declaration and any instance-wide credential.

## Verify behavior at the right boundary

Run a whole-project check after editing. Use `eval` for a successful request and a rejected input or conflict appropriate to the change. For example, against the [greeting project](../../../docs/examples/greeting/) from the Jingle checkout:

```sh
./jingle check docs/examples/greeting --json
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=2'
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=two'
```

Expect `200` with `{"message":"Hello, Ada","visits":2}` and `400` with `{"code":"invalid_input","field":"visits"}`. Assert the response's `status` and `body`. `eval` can exit successfully after returning a 4xx or 5xx response. For a JSON write use `--method METHOD --body JSON` and quote the request target and body.

Use `jingle run PROJECT --port 0` for behavior specific to HTTPS or the console. Use the printed URL and certificate with `curl --cacert`. An HTTP JSON write uses `Content-Type: application/json`. For failures, match `X-Request-Id` to the server log. Restart `run` after source edits. See [request handling](../../../docs/reference.md#request-handling), [local HTTPS](../../../docs/getting-started.md#serve-the-program-locally), or [shared deployment](../../../docs/deployment.md) as needed.

## Follow the relevant feature guide

- **SQLite resources.** Use `persistent resource` for a checked table and declare each exposed operation with `allow public to create`, `find`, `list`, `replace`, or `delete` on its own line. Use a fresh scratch path for verification, initialize with `jingle db-init PROJECT --database FILE`, and pass that same override to `eval` or `run`. `eval` executes writes for real. Omit generated IDs from write bodies, use `next` as `after` for pagination, and treat replace as a whole-record write. For schema drift, preserve the existing database and plan the schema change separately. See the [persistence contract](../../../docs/reference.md#persistent-resources), [customer directory](../../../docs/getting-started.md#store-resources-in-sqlite), and [CRM](../../../docs/examples/crm/README.md).
- **Java interop.** Bind an exact public static method signature using `import java` and use an exhaustive `match` for declared failures. A Java call runs with the host process's permissions. Review newly added libraries prior to running the application. For an existing locked project, run `jingle install` from that project to restore its dependencies. See [Java libraries](../../../docs/java.md) and [dependency lockfiles](../../../docs/reference.md#project-dependencies).
- **Console and shared use.** See [web forms and results](../../../docs/ui.md) for field labels and behavior. Use [shared HTTPS](../../../docs/deployment.md) for a private team instance with a trusted certificate and one credential for the whole application. Use local mode and sample data for development.
