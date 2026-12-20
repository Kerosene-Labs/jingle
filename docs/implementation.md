# Implementation Status

Jingle stays interpreted: the Java 21 runtime loads and checks `.jgl` source directly. See the [language reference](reference.md) for current behavior, [getting started](getting-started.md) for runnable guides, and [`v1.md`](v1.md) for the original long-term proposal.

## Current status

All **39 backlog issues** are closed as of **2026-12-19**. The implementation board is clear; start any new work with a fresh GitHub issue.

- **Verification:** `./mvnw clean verify` on JDK 21 from the repository root.
- **History:** [Closed GitHub issues](https://github.com/Kerosene-Labs/jingle/issues?q=is%3Aissue+is%3Aclosed) and the [feature backlog index](features.md).

## Module ownership & coordination

Follow the [documentation workflow](contributing.md):

| Area | Owning paths | Lead |
| --- | --- | --- |
| Grammar & shared contracts | `spec/` | Shared (agree via fixture first) |
| Language, CLI, analysis, editor, client | `interpreter/`, `analysis/`, `project/`, `jsonrpc/`, `mcp/`, `lsp/`, `cli/` | Codex |
| Transport, persistence, web console | `orm/`, `ui/`, Kindling integration | Claude |
| Examples & invalid fixtures | `docs/examples/`, `fixtures/invalid/` | Owner of the feature |

- Use separate branches or worktrees and assign one editor per shared file.
- Start contract changes with a fixture, expected output, and agreement from both consumers.
- Pre-1.0, Jingle has no backward-compatibility requirement: replace superseded behavior directly across all consumers, examples, and tests.
