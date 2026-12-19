# Jingle documentation

## Use v0.1.0

1. [Run your first endpoint](getting-started.md) in a terminal and over HTTPS.
2. [Build a multi-file service](getting-started.md#work-with-multiple-files) or read the [four-line health check](examples/health.jgl) and [greeting service](examples/greeting.jgl).
3. [Enable highlighting in Zed](zed.md) with `jingle lsp`.
4. Look up [grammar, request rules, diagnostics and exit codes](reference.md).

## Work on Jingle

- [Maven dependencies](dependencies.md) covers Arg, Kindling and the first build with or without package credentials.
- [Kindling integration](kindling.md) covers release provenance and the limits of the development server.
- [Documentation workflow](contributing.md) explains how examples, tests and reference pages move together.
- [Implementation board](implementation.md) tracks ownership, evidence and handoffs for Claude and Codex.
- [v1 design](v1.md) proposes an interpreted customer directory with persistence, authorization, management views and OkHttp clients. The larger example is a future acceptance test.
