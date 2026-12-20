# Static Analysis & Impact Tracing

Jingle's [checker](reference.md#diagnostics), [language server](zed.md), and [MCP server](resources.md#connect-an-agent-over-mcp) all share one semantic model:

- **CLI (`jingle analyze`)** reads saved source files on disk.
- **LSP (`jingle lsp`)** overlays unsaved editor buffers on top of saved sibling files.
- **MCP (`jingle mcp`)** inspects the selected project and can check proposed file edits in memory via `check_changes`.

None of these tools execute endpoints, call Java methods, or open a database.

## Which routes use this field?

Run `analyze` on the [catalog example](examples/catalog/):

```sh
./jingle analyze docs/examples/catalog
./jingle analyze docs/examples/catalog --at resources/reports/types/summary.jgl:2:9
```

- Without `--at`, Jingle prints all declarations, references, calls, responses, effects, and warnings as JSON.
- With `--at` pointing to `label` in [`Summary`](examples/catalog/resources/reports/types/summary.jgl), Jingle traces its direct reference (the JSON key in `report.jgl`) and affected declarations (`Summary` and `GET /reports/{name}`).

Now query the function call `label(name)` instead of the key `"label"`:

```sh
./jingle analyze docs/examples/catalog --at resources/reports/report.jgl:8:26
```

That resolves to the private [`label` function](examples/catalog/resources/reports/lib/labels.jgl). References include both the `import` line (`IMPORT` relation) and the call site (`CALL` relation). `IMPORT` does **not** add to `calls`, `affected`, or `effects`.

In both queries, `responses` maps each typed `200` response field to the expression supplying it (plus any enclosing branch `guards`). Error payloads have independent shapes and are not included.

In your editor:

- **Go to Definition** and **Find References** follow declarations and imports across files.
- **Rename** updates checked uses—including import lines, path placeholders, and typed `200` response keys—while keeping import paths, error payload keys, and unrelated strings untouched. Rename requires a project that checks cleanly with no errors or unused imports.

## Which functions depend on shared state?

In the [analysis example](examples/analysis/resources/greetings/greeting.jgl), `greet` calls `welcome`, which reads the shared constant `prefix`:

```sh
./jingle analyze docs/examples/analysis --at resources/greetings/greeting.jgl:6:9
./jingle analyze docs/examples/analysis --at resources/greetings/greeting.jgl:15:32
./jingle eval docs/examples/analysis /api/greetings/Ada
```

- Selecting `prefix` traces the direct read in `welcome` and the transitive impact on `greet`, `message`, and the endpoint.
- Selecting `greet` classifies it as `REQUIRES_CONSTANTS` with `prefix` in `captures`.
- Evaluating returns `{"status":200,"body":{"message":"Hello, Ada!"}}`.

## Which calls need another result first?

In the [tags example](examples/tags/resources/tags/tag.jgl), the endpoint validates `left`, decorates both inputs, and combines them:

```sh
./jingle analyze docs/examples/tags --at resources/tags/tag.jgl:15:18
./jingle eval docs/examples/tags '/api/tags?left=one&right=two'
./jingle eval docs/examples/tags '/api/tags?left=&right=two'
```

| Call | Prerequisite |
| --- | --- |
| `valid(left)` (line 19) | Inputs accepted |
| `decorate(left)` (line 20) & `decorate(right)` (line 21) | Line 19 condition is `true` (independent of each other) |
| `combine(a, b)` (line 22) | First arg needs line 20; second arg needs line 21 |

Each `calls` entry records `arguments`, enclosing `guards` (branch conditions or `match` `variant` arms), direct `reads`, and `requiredCalls`. Calls are listed in source order; evaluation still follows normal runtime order.

## How to read a report

| Field | Meaning |
| --- | --- |
| `symbols` | Declarations in source order: definition, signature, `effects`, execution classification, and `captures`. |
| `references` | Direct uses with `source`, `from`, `target`, and relation: `READ`, `APPEND`, `CALL`, `RETURNS`, `FIELD`, `PLACEHOLDER`, or `IMPORT`. |
| `warnings` | Non-blocking findings (such as `JGL301`). |
| `affected` (with `--at`) | Transitively impacted declarations across branches, initializers, inputs, and typed responses. |
| Symbol IDs | One-based UTF-16 `file:line:column` positions (relative to project root). Refresh after edits. |

### Effects and execution classifications

| Tag | Meaning |
| --- | --- |
| `READ_PATH`, `READ_QUERY` | Reads request path or query inputs |
| `RESPOND` | Produces an HTTP response |
| `READ_STORAGE`, `WRITE_STORAGE` | Generated SQLite persistence operation |
| `JAVA` | Calls an imported Java method (directly or transitively); marks caller `LOCAL_ONLY` |
| `ARGUMENTS_ONLY` | Pure function depending only on its parameters |
| `REQUIRES_CONSTANTS` | Pure function also reading named immutable shared values |
| `LOCAL_ONLY` | Performs request, storage, response, or Java operations |

## Fix a diagnostic

Inspect machine-readable errors with `--json`:

```sh
./jingle check --json fixtures/invalid/unknown-name.jgl
./jingle check --json fixtures/invalid/ambiguous-name.jgl
./jingle check --json fixtures/invalid/branch-name.jgl
```

All three exit `1` with `JGL108`. Only the first includes a unique `suggestion` (`name`); the others have a tie or a binding out of scope. Quick fixes in editors are offered only when applying the edit eliminates the diagnostic without introducing a new error.

## What did a new field break?

The [invalid response-fields fixture](../fixtures/invalid/response-fields/resources/reports/report.jgl) has two `200` branches against a [`Summary`](../fixtures/invalid/response-fields/types/summary.jgl) requiring `label as Text` and `active as Boolean`:

```sh
./jingle check --json fixtures/invalid/response-fields
```

Jingle exits `1` and reports all four `JGL204` findings at once:
1. Wrong type for `label` (`Integer` instead of `Text`) in the first branch
2. Unexpected `extra` key in the first branch
3. Missing `active` in the first branch
4. Missing `active` in the second branch

Each finding includes `error.field.endpoint` and `error.field.declaration` (linking straight to the type field definition). When every name resolves and only response fields mismatch, editor navigation still works—though execution and renames stay disabled until checking passes.

## Trace a loop variable

```sh
./jingle analyze docs/examples/people --at resources/people/person.jgl:5:18
```

Locates the `Text` iterator `name`, its read at line 6 column 49, and the `APPEND` reference linking line 7 back to the destination list declared on line 4. Each call site inside a loop is reported once regardless of list length.

## How the tools share the tree

1. [`Parser`](../interpreter/src/main/java/com/kerosenelabs/jingle/Parser.java) and [`Symbols`](../interpreter/src/main/java/com/kerosenelabs/jingle/Symbols.java) build the checked [`Ast`](../interpreter/src/main/java/com/kerosenelabs/jingle/Ast.java); [`ResponseChecker`](../interpreter/src/main/java/com/kerosenelabs/jingle/ResponseChecker.java) validates every `200` branch; [`Program`](../interpreter/src/main/java/com/kerosenelabs/jingle/Program.java) interprets the tree.
2. [`SemanticModel`](../interpreter/src/main/java/com/kerosenelabs/jingle/SemanticModel.java) projects spans, visibility, ownership, and links—without literals or executable bodies.
3. [`StaticAnalysis`](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/StaticAnalysis.java), [`SemanticTools`](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/SemanticTools.java), and [`Rename`](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/Rename.java) power impact analysis, cursor lookup, and capture-safe renames.
4. `lsp` maps those results to editor protocols; `cli` and `mcp` consume [`AnalysisReport`](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/AnalysisReport.java) directly in-process.
