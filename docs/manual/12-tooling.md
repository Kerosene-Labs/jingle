# Chapter 12 — Developer and reviewer tooling

[Contents](README.md) · [Previous: Jobs and Java](11-jobs-and-java.md) · [Next: Testing and review](13-testing-and-review.md)

Good developer tooling should help a human understand what the source actually says. Jingle provides several complementary methods of inspecting checked source rather than asking an agent to guess what a program does.

## 12.1 A command-line routine

Work from a project directory or pass the directory explicitly as documented for each command:

| Command | What it establishes |
| --- | --- |
| `jingle check PROJECT` | Source and project diagnostics |
| `jingle fmt PATH --check` | Whether files use canonical formatting |
| `jingle fmt PATH` | Format source (writes files) |
| `jingle eval PROJECT ROUTE ...` | Exercise one route with supplied input |
| `jingle analyze PROJECT` | Inspect semantic analysis and impact information |
| `jingle run PROJECT` | Serve the application and web console |
| `jingle run PROJECT --watch` | Reload source changes during development |
| `jingle --help` | Inspect installed CLI options |

The checker runs before evaluation. A passing check does not show that a domain rule is correct. Formatting establishes canonical presentation, not semantics. Watch mode is useful for local iteration; do not treat a successful reload as a tested release or use it to bypass deliberate schema migrations.

## 12.2 Trace a decision through the source

Run:

```sh
./jingle analyze docs/examples/catalog
./jingle analyze docs/examples/catalog --at resources/reports/report.jgl:8:26
```

The analysis command produces a JSON report with static symbol, reference and dependency facts. The second invocation starts at a particular source location. Use the [analysis guide](../analysis.md) to interpret the call hierarchy, impact and guard information.

Work from a question rather than from a graph alone. For example: “If the label helper changes, which routes produce a different report?” Locate the helper, follow the call sites, then inspect the actual code and relevant branch guards. Static dependencies indicate where an effect can propagate, not proof of a particular runtime value. Java code and external data can add behavior beyond the checked Jingle graph.

A before-and-after analysis report is a useful artifact for human review, but a semantic report does not replace tests or an independently reasoned explanation of the change.

## 12.3 Editors

The language server runs as `jingle lsp` over standard input and output. Its project view can incorporate unsaved buffers. It supports semantic tooling such as diagnostics, navigation, formatting and rename in compatible clients. An editor can therefore find the affected source rather than requiring the developer to search for matching strings blindly.

Use the [Zed and IntelliJ setup guide](../zed.md). Configure the server using the documented executable path and project root. Confirm a known-invalid source produces a diagnostic, then correct it; check the saved project from the terminal as a second line of evidence.

A rename is a semantic change to names and references. Inspect the proposed edits and formatting diff before accepting any tool-generated rewrite. A string containing an externally significant identifier, such as a route or storage field, may have consequences beyond an identifier rename.

## 12.4 MCP for assistants

Jingle's MCP server exposes read-only project inspection over standard input and output. Pin it to a project using `jingle mcp --project /absolute/project/path`; otherwise tools receive the project path as documented. The current tool set is:

| Purpose | Tools |
| --- | --- |
| Browse | list_resources, inspect_resource, list_symbols |
| Explain | explain_route, analyze_project, analyze_impact, call_hierarchy |
| Validate | check_project, check_changes |
| Prepare an edit | format_source, preview_rename |

The server does not write source, execute endpoints, invoke Java bindings or access the application's database. Formatting and rename previews return information rather than applying edits. The assistant or developer must still make and review changes through a separate authorized editing workflow.

A useful instruction to an assistant is: “Inspect the resource, list its callers and affected routes, and propose a minimal patch. Separate observed facts from hypotheses. Do not edit files until I have reviewed the proposal.” This uses the tools to support decision-making rather than transferring all judgment to the agent.

## 12.5 Hands-on review

On a scratch copy of Catalog:

1. Open the report endpoint and predict its helper and type dependencies.
2. Run the analysis command and compare with the prediction.
3. Rename a local binding in the editor using the language server; inspect its preview.
4. Introduce a misspelled reference. Compare editor diagnostics and `check --json`.
5. Ask an assistant to explain the route using MCP, then independently verify each claim against source.

**Checkpoint:** explain what static analysis can prove, what it can flag for review, and what requires running a real service. Explain why a read-only tool is different from an agent with write and execution access.

Consult [resources and MCP](../resources.md), [static analysis](../analysis.md), and [editor setup](../zed.md) for exact feature and tool details.
