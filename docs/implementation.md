# Jingle implementation board

Jingle stays interpreted. Java 21 hosts the runtime, CLI and language server. Every proposal must work when the runtime loads Jingle source directly. See the [design](v1.md), [supported language](reference.md) and [Kindling baseline](kindling.md). The named lead owns each change and the other lead reviews. Dependencies are merge prerequisites. Split larger rows into independently testable changes under the same ID.

## Implemented capabilities

The [Jingle repository](https://github.com/Kerosene-Labs/jingle) uses `main` for integration. The [feature backlog](features.md) maps the work below to GitHub issues. Claude owns transport and server work.

| ID | Lead | Delivered and how to verify |
| --- | --- | --- |
| P1 | Codex | [Maven modules](dependencies.md#maven-modules) separate project access, JSON-RPC, MCP and LSP. Run `./mvnw -pl mcp,lsp -am clean verify` for both servers and `./mvnw clean verify` for the packaged commands. |
| P0 | Codex | [Maven reactor](../pom.xml), wrapper, example and rejected fixtures, CLI packaging, [CI workflow](../.github/workflows/verify.yml). Run `./mvnw clean verify`. |
| A0 | Codex | [Arg 0.2.0](dependencies.md#arg) parses commands and provides help syntax. [CLI tests](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) check flag position, literal paths, invalid arguments, output streams and exit codes. |
| K0 | Claude | [Kindling 0.5.1](kindling.md#release-provenance) with caller-owned listener and query fixes in PRs #20 and #21. Registry and tag builds match. The legacy keystore overload is outside the Jingle startup path. |
| L1 | Codex | [Grammar](../spec/v0.ebnf), shared lexer, source spans, parser and `check --json`. [ProgramTest](../interpreter/src/test/java/com/kerosenelabs/jingle/ProgramTest.java) covers CRLF, Unicode, malformed literals and missing blocks. |
| L2 | Codex | Checked [Program](../interpreter/src/main/java/com/kerosenelabs/jingle/Program.java) with typed inputs, route conflicts, lexical scope, immutable values and branches. `eval` interprets the program using request-local state. |
| H1 | Claude | One [Kindling dispatcher](../cli/src/main/java/com/kerosenelabs/jingle/LocalServer.java) per CLI process. [HttpsIT](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) compares verified HTTPS and `eval` for successes and errors. Startup and shutdown are tested. Worker drain and protocol hardening are pending. |
| L3a | Codex | Directory arguments require [resource projects](reference.md#resource-projects). Missing layouts and misplaced sources fail with JGL202. Standalone files remain supported. [ProjectTest](../interpreter/src/test/java/com/kerosenelabs/jingle/ProjectTest.java) checks forward references, recursion, scope and source locations. [HttpsIT](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) runs both project and file starters. |
| L3b | Codex | `new --project` copies the [catalog](examples/catalog/) with reserved-name checks, private helpers and root or resource types. [ResourceIT](../cli/src/test/java/com/kerosenelabs/jingle/ResourceIT.java) and HttpsIT cover scaffolding, failures and database-free routes. |
| T1a | Codex | [Read-only MCP and CLI inventory](resources.md#connect-an-agent-over-mcp). [McpIT](../cli/src/test/java/com/kerosenelabs/jingle/McpIT.java) checks protocol output, project edits, recovery and parity with inspection. |
| E0 | Codex | [`jingle lsp` and Zed](zed.md) support semantic tokens with lexical fallback. Maven verifies UTF-16 ranges, open, unsaved edits, close and shutdown. |
| L3c | Codex | [Typed AST and analysis](analysis.md) retain binding identities and call dependencies. [#4](https://github.com/Kerosene-Labs/jingle/issues/4) adds scope-aware repairs. Check the unknown-name, ambiguous-name, branch-name and reserved-name fixtures. Renames, scaffolding and checking share [reserved words](reference.md#source-rules). [Response checking](analysis.md#what-did-a-new-field-break) links each JGL204 to its declaration across branches. |
| E1 | Codex | [LanguageServerIT](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java) covers project diagnostics, definition, completion, hover, signature help, workspace symbols, call hierarchy, quick fixes and cross-file rename. Response mismatches keep navigation available. Unresolved bindings invalidate the index. |
| T1b | Codex | [CLI and MCP analysis](resources.md#connect-an-agent-over-mcp) expose symbols, effects, impact, direct references and [call prerequisites](analysis.md#which-calls-need-another-result-first). Each MCP call selects an absolute project directory unless `--project` pins the session. MCP can preview a rename or [check a proposed change in memory](resources.md#try-a-field-change-without-writing-files). [McpIT](../cli/src/test/java/com/kerosenelabs/jingle/McpIT.java) compares CLI reports. No remote execution or storage effects yet. |

**Verification.** Run `./mvnw clean verify` with JDK 21. The CLI suite evaluates an edited file with only `java.base` available and checks the source directory for unexpected output. The [verification workflow](https://github.com/Kerosene-Labs/jingle/actions/workflows/verify.yml) builds from public sources and checks the Zed adapter separately.

**Review path.** Run `./jingle eval docs/examples/greeting.jgl '/hello/Ada?visits=2'` for a 200 response. Run `./jingle check fixtures/invalid/unknown-name.jgl` for JGL108 at 4:22 with exit 1. Try `/hello/Ada?visits=` over HTTPS and expect 400 with `invalid_input`. Keep the server on loopback. Full instructions are in the [guide](getting-started.md).

## Development priorities

Extend the [resource layout](v1.md#resource-layout) for persistent models without requiring database configuration for computed resources. H2 covers [application-wide rules](https://github.com/Kerosene-Labs/jingle/issues/39). Extend [inspection](v1.md#agent-inspection-through-mcp) when policy sources become available.

Codex continues L3 with a formatter for the current grammar. Verify formatting preserves cross-file references and original source locations in diagnostics. Claude starts K1 with bounded byte reads and TLS fixtures. Agree on the typed model and operation examples before integrating L4, D1 or C1. The first integration milestone is an interpreted model exposed through a single authorized read against a real database. Verify a denied request makes zero calls to storage.

| ID | Lead | Needs | Work and proof required to close |
| --- | --- | --- | --- |
| K1 | Claude | K0 | Deliver [transport prerequisites](kindling.md#server-work) with upstream regression tests. Include malformed framing, bounded reads, deadlines, methods, response status coverage, lifecycle and failure of the original keystore entry point. Pin a reviewed version and repeat the baseline. |
| H2 | Claude | H1, K1 | Adapt the hardened listener, support strict routing, JSON errors, secrets, roles, readiness and shutdown. Test malformed input, access before effects, sanitized failures, one invocation, TLS failure and drain. |
| L3 | Codex | L3a | Extend grammar, syntax tree and formatter for models, multi-statement functions, clients, relationships, policies and imports. Test parse-format-parse equivalence, malformed blocks, reserved words and multi-file diagnostics. |
| L4 | Codex | L3 | Check symbols, types, optionals, failures and effects. Expand first-party macros into typed operations with source origins. Agree on model, policy and client fixtures. Reject invalid defaults, overlaps, missing failure cases and unguarded writes. |
| J1 | Codex | L4 | Interpret model construction, validation, field access and methods. Bind explicit calls to existing Java libraries with exact mappings. Test nulls, invalid values, overloads and mapped or unexpected exceptions. |
| D1 | Claude | L4 | Prove metadata-driven Hibernate mapping. Implement PostgreSQL migration plans, explicit apply and startup checks. Test empty database, rerun, drift, destructive diff, migration failure and restricted foreign keys. |
| D2 | Claude | D1, J1 | Bind repository operations to transactional services. Test paging, uniqueness races, rollback, stale replace/delete, absent IDs, bounded pool and session closure. Verify persistence across restart. |
| C1 | Codex | J1 | Interpret client declarations with shared OkHttp and typed results. Test all verbs, encoded values, form and JSON, secrets, status mapping, TLS errors, truncated or oversized data, redirects and timeout. Prove one outbound attempt. |
| R1 | Claude | H2, D2 | Bind Rest operations, policy, codecs and errors at load time. Exercise each customer API operation over TLS against PostgreSQL. Assert forbidden and invalid requests leave storage unchanged. |
| R2 | Codex | C1, H2, D2 | Evaluate match arms, client calls and repository operations in custom endpoints. Verify the ratings route against a controlled HTTPS service. A missing timeout branch must fail checking before startup. |
| U1 | Claude | R1 | Render management HTML from field metadata. Test gateway authentication, escaped text, hidden fields, keyboard navigation, empty list, paging and detail links in a browser. |
| T1 | Codex | J1, H2 | Extend CLI for projects, formatting, test execution and expansion inspection. Package the Java runtime, dependencies and example source. Run outside the checkout with no Maven, test paths with spaces and preserve user files on failures. |
| V1 | Claude | U1, R2, T1 | Run the full [acceptance program](v1.md#acceptance-program) and failure matrix from scratch. Publish a reproducible report, operating guide and migration recovery rehearsal. Verify startup failure and shutdown under load. |
| V2 | Codex | V1 | Package a candidate and complete the research and release checks below. The reviewer reproduces the quickstart and records blockers before a maintainer-approved tag. |

## Coordination

Follow the [documentation workflow](contributing.md). Keep grammar and shared contracts in `spec/`, runnable examples in `docs/examples/`, rejected cases in `fixtures/invalid/` and evaluation in `interpreter/`. Keep shared semantic services in `analysis/`, filesystem discovery in `project/`, JSON-RPC responses in `jsonrpc/` and protocol behavior in `mcp/` and `lsp/`. Keep command registration, HTTPS and packaged integration tests in `cli/`. Codex owns the root build, CLI, language, editor support and client adapter. Claude owns Kindling, persistence, server and management adapters. Assign one editor per shared file. Start a contract change with a fixture, expected output and agreement from both consumers. Update the design and tests together.

Use separate branches or worktrees. Claim the corresponding [GitHub issue](features.md) before editing. Coordinate ownership of shared files in the issue. A handoff names the ID, revision, changed contract, exact commands and results, untested cases and next unblocked ID. Review the diff against the accepted fixture and rerun at least one failure through the normal entry point. Keep release approval with the maintainer.

## Verification and release

- **Every change** exercises grammar, types, diagnostics, interpretation, formatting and effects as applicable. Add a regression fixture for each corrected bug. Review fixture changes explicitly.
- **Integration CI** should use ephemeral PostgreSQL, a local CA, isolated Kindling processes and a controlled HTTPS upstream. Exercise the packaged CLI on Linux and macOS. Test migrations, concurrent updates, request limits, outages and secret redaction. Fail on leaked processes or connections.
- **Research exercise** freezes three prompts. Have Claude and Codex independently add a field, restrict an action and handle a new upstream error using the guide. Record first-pass success, corrections, diagnostic usefulness and source diff size. Have a human predict exposed fields, roles and failures, then compare to tests. Any silent authorization or data exposure discrepancy blocks release. Report the small sample and limitations.
- **Release evidence** includes clean checkout commands, dependency and license inventory, checksums, signed distribution where available, syntax and diagnostic reference, gateway and TLS setup, migrations, backup/restore procedure, known limits and changelog. Compare behavior across independent builds. Measure startup, load time, memory and request latency under a documented workload.
- **Stop conditions** include unresolved distribution rights, flaky TLS or data consistency tests, secret leakage, unchecked failures, data loss or unsafe defaults. Retain the previous runtime and compatible source. Rehearse database restore before incompatible migrations.
- **Before the first stable release**, Jingle has no backward compatibility requirement. Change the grammar, project layout, CLI and Jingle-specific tool contracts directly. Update all consumers, examples and tests together. Keep internal interpreter types private.
