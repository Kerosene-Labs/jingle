# Jingle documentation

## Write and review a service

1. [Run your first endpoint](getting-started.md) in a terminal and over HTTPS.
2. [Give people a console](ui.md) for your app at `/web`.
3. [Name your app](getting-started.md#name-your-app) or read the [greeting project](examples/greeting/) and [store project](examples/store/).
4. [Organize resources and expose types](resources.md) or [connect an MCP client](resources.md#connect-an-agent-over-mcp).
5. [Enable language tools in Zed](zed.md) with `jingle lsp`.
6. Look up [grammar, request rules, diagnostics and exit codes](reference.md).

[Build an array with a loop](getting-started.md#build-an-array-with-a-loop) and check the [type and iteration rules](reference.md#arrays-and-loops) or [grammar](../spec/v0.ebnf).

[Store resources in SQLite](getting-started.md#store-resources-in-sqlite) or [save text with Java imports](getting-started.md#save-notes-in-sqlite) and review the [storage contract](reference.md#sqlite-storage).

[Run a shared app over authenticated HTTPS](deployment.md).

[Try Fieldwork CRM](examples/crm/README.md) to seed companies, contacts, deals, and activities and review the sales pipeline.

[Call Java from Jingle](java.md) with a JDK method, a local JAR or an [installed Maven Central library](java.md#install-a-maven-central-library). See [imports and match](reference.md#java-imports-and-match) for typing and failure handling.

## Review an agent’s change

1. [Replay a policy change](../README.md#replay-the-change) and compare the status and body on both sides of the boundary.
2. [Check the whole project](reference.md#projects-and-shared-declarations) to catch errors in resource declarations and overlapping routes.
3. [Trace a change](analysis.md) from a field or helper to its callers.
4. [Interpret structured diagnostics](reference.md#diagnostics) and [command exit codes](reference.md#command-line).

## Work on Jingle

- [Feature backlog](features.md) groups GitHub issues by capability and shows where work can start.
- [Maven dependencies](dependencies.md) covers Arg, Kindling and the first build with or without package credentials.
- [Kindling integration](kindling.md) covers release provenance and the limits of the development server.
- [Documentation workflow](contributing.md) explains how examples, tests and reference pages move together.
- [Implementation board](implementation.md) tracks ownership, evidence and handoffs for Claude and Codex.
- [Customer directory proposal](v1.md) describes a service with persistence, authorization, management views and OkHttp clients. The larger example is a future acceptance test.
