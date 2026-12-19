# Trace a change before editing

Jingle's [checker](reference.md#diagnostics), [language server](zed.md) and [MCP tools](resources.md#connect-an-agent-over-mcp) use the same declarations and references. The CLI reads saved sources. The language server overlays unsaved documents. MCP reads the [project selected for the call](resources.md#connect-an-agent-over-mcp) and can [check proposed files](resources.md#try-a-field-change-without-writing-files) for one call.

## Which routes use this field?

Run these commands at the repository root with Java 21 after [building Jingle](getting-started.md#build-once).

```sh
./jingle analyze docs/examples/catalog
./jingle analyze docs/examples/catalog --at resources/reports/types/summary.jgl:2:9
```

The first command lists declarations and references. The second selects the `label` field of [Summary](examples/catalog/resources/reports/types/summary.jgl). Its direct reference is the JSON key in the successful response of [Report](examples/catalog/resources/reports/report.jgl). The affected declarations include the type and `GET /reports/{name}`.

The expression `{"label": label(name)}` contains two different uses of the same word. Try the function call instead.

```sh
./jingle analyze docs/examples/catalog --at resources/reports/report.jgl:8:26
```

The definition now points to the private [label function](examples/catalog/resources/reports/lib/labels.jgl). It accepts a Text parameter and returns Text. Changing the helper can affect the report without changing the response contract. The references list the `import label` line on line 1 with the relation `IMPORT`, then the call on line 8. An `IMPORT` reference shows where a file brings a name in. It is not a call or a dependency, so it adds nothing to `calls`, `affected` or `effects`.

In either query, `responses` connects the typed field to the expression that supplies its value. The report names `GET /reports/{name}`, points to `label(name)` on line 8 and identifies the input `name` and the helper it calls. If a condition selects between responses, `guards` explains the path to each. A helper used for only one field in a branch selects that field. Changing the condition can affect every field in both branches. This information covers declared 200 responses. Error payloads have independent shapes.

In an editor, use **Go to Definition** on each occurrence. **Find References** follows the selected declaration across files. Rename previews update checked uses, including import lines, path placeholders and typed success keys. Import paths stay the same. Rename is unavailable until the project checks without errors, so an unused import blocks it until you remove the line. A replacement must be a [valid identifier](reference.md#source-rules) and preserve the binding of every other use. Error payload keys and unrelated strings stay unchanged. Renaming a query input or response field can change the public API. Review callers outside this project separately.

## Which functions depend on shared state?

In [the analysis example](examples/analysis/resources/greetings/greeting.jgl), `greet` calls `welcome`, which reads `prefix`. The endpoint stores the result of `greet` in `message`. Trace the indirect dependency and then execute one request.

```sh
./jingle analyze docs/examples/analysis --at resources/greetings/greeting.jgl:6:9
./jingle analyze docs/examples/analysis --at resources/greetings/greeting.jgl:15:32
./jingle eval docs/examples/analysis /api/greetings/Ada
```

The first query finds the direct read in `welcome` and the transitive impact on `greet`, `message` and the endpoint. The second selects `greet`. Its execution classification is `REQUIRES_CONSTANTS`, with `prefix` in `captures`. Only the last command runs a request. It returns `{"status":200,"body":{"message":"Hello, Ada!"}}`.

## Which calls need another result first?

[The tags endpoint](examples/tags/resources/tags/tag.jgl) checks one input, decorates two values and then joins them. Select its route.

```sh
./jingle analyze docs/examples/tags --at resources/tags/tag.jgl:15:18
./jingle eval docs/examples/tags '/api/tags?left=one&right=two'
./jingle eval docs/examples/tags '/api/tags?left=&right=two'
```

| Call | What must happen first |
| --- | --- |
| `valid(left)` on line 19 | The endpoint accepts its inputs. |
| `decorate(left)` on line 20 and `decorate(right)` on line 21 | The condition on line 19 must be true. Neither call needs the other's result. |
| `combine(a, b)` on line 22 | Its first argument needs the call on line 20. Its second needs the call on line 21. |

The first request returns `{"status":200,"body":{"tags":"[one] [two]"}}`. The second takes the other branch, skips both decorations and returns 400.

Each `calls` entry names the caller, target and source location. The `arguments` map each expression to a parameter. The `guards` record the enclosing conditions and the Boolean result needed to reach this call. For `match`, `variant` identifies the arm and `expected` is true for success. A `PAYLOAD` symbol is local to the success arm. Both list direct `reads` and the source locations of `requiredCalls`, including calls nested in the expression or reached through local or shared initializers. Follow a target to inspect its own calls. Calls are listed in source order. Jingle still executes them locally in evaluation order.

## How to read a report

- `symbols` lists declarations in source order, each with a definition, signature, effects, execution classification and captured constants. `references` lists direct uses with `source`, `from`, `target` and a relation of `READ`, `APPEND`, `CALL`, `RETURNS`, `FIELD`, `PLACEHOLDER` or `IMPORT`. `warnings` lists non-blocking findings.
- An ID has the form `file:line:column`. Pass the exact ID or a reference location to `--at`. Paths are relative to the project. Line and column are one-based. Columns and lengths use UTF-16 code units. IDs can move after an edit.
- With `--at`, the result contains the selected `symbol`, direct `references`, outgoing `calls` and transitively `affected` declarations. Dependencies include both branches of a condition, local initializers, inputs and declared response fields. The report describes potential impact. It cannot know which callers outside Jingle use the service.
- `effects` lists request reads (`READ_PATH`, `READ_QUERY`) and `RESPOND` for producing a response. Generated SQLite endpoints report `READ_STORAGE` or `WRITE_STORAGE`. The `JAVA` effect marks imported methods and their callers as `LOCAL_ONLY`. The tools resolve imports without executing them. They cannot describe side effects inside a trusted library. `ARGUMENTS_ONLY` describes a pure function whose dependency tree needs no shared values. `REQUIRES_CONSTANTS` also requires the named immutable values. Other declarations are `LOCAL_ONLY`. All execution remains local. These facts say nothing about transfer cost, deployment compatibility or retry safety.

## Fix a diagnostic

```sh
./jingle check --json fixtures/invalid/unknown-name.jgl
./jingle check --json fixtures/invalid/ambiguous-name.jgl
./jingle check --json fixtures/invalid/branch-name.jgl
```

Each command exits 1 with JGL108. Only the first suggests `name`. The other examples have a tie and a binding in the wrong branch. In the editor, a quick fix appears only if the replacement removes the diagnostic without introducing another error. Recheck after changes. Layout and declaration errors can prevent endpoint analysis.

## What did a new field break?

[The rejected report](../fixtures/invalid/response-fields/resources/reports/report.jgl) declares two possible 200 responses. Its [Summary](../fixtures/invalid/response-fields/types/summary.jgl) requires `label as Text` and `active as Boolean`.

```sh
./jingle check --json fixtures/invalid/response-fields
```

The command exits 1 with four JGL204 findings. The first branch supplies an Integer for `label`, includes an unexpected `extra` key and omits `active`. The other branch also omits `active`. The checker looks at every typed success branch without sending a request. It never guesses a value for a new field.

In an editor that supports related diagnostic locations, follow a finding back to its declaration. In the CLI or MCP, `error.field.endpoint` names the affected route and `error.field.declaration` links to the source. For an extra key, the link goes to the type itself. In a copy, change `42` to `"active"`, replace `"extra": true` with `"active": active` and add `"active": active` to the other branch. Recheck the copy to confirm all four findings clear.

If every name resolves and only response fields fail checking, the editor builds a fresh index from that edit. You can still follow a helper call, inspect the new field type or search for the new field. An extra key has no definition. Jingle refuses to execute the program or preview renames until the check passes.

## Trace a loop variable

Run `./jingle analyze docs/examples/people --at resources/people/person.jgl:5:18` to find the Text iterator named `name` and its use at line 6, column 49. The source list is evaluated outside the iterator scope. Rename targets the declaration and reads inside its block. The `APPEND` reference on line 7 links to the list declared on line 4. The analysis reports each call site once regardless of how many elements the loop visits.

## How the tools share the tree

1. The [parser](../interpreter/src/main/java/com/kerosenelabs/jingle/Parser.java) and [resolver](../interpreter/src/main/java/com/kerosenelabs/jingle/Symbols.java) retain typed declarations, binding identities, branches and calls in the [checked tree](../interpreter/src/main/java/com/kerosenelabs/jingle/Ast.java). [Program](../interpreter/src/main/java/com/kerosenelabs/jingle/Program.java) interprets that tree. The [response checker](../interpreter/src/main/java/com/kerosenelabs/jingle/ResponseChecker.java) compares each success branch with the declared response type before any request can run.
2. [SemanticModel](../interpreter/src/main/java/com/kerosenelabs/jingle/SemanticModel.java) projects source spans, visibility, ownership and links. It excludes literal values and executable bodies.
3. [StaticAnalysis](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/StaticAnalysis.java) follows the links in both directions. [SemanticTools](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/SemanticTools.java) resolves cursor positions and visible bindings. [Rename](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/Rename.java) rechecks edited copies and compares binding identities to detect accidental capture.
4. The LSP maps those results to editor requests. The CLI and MCP share [AnalysisReport](../analysis/src/main/java/com/kerosenelabs/jingle/analysis/AnalysisReport.java). They use the library in-process without starting an editor server.
