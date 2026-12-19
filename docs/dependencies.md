# Maven dependencies

The Java 21 [CLI](../cli/pom.xml) uses two Kerosene Labs frameworks. Maven packages them into `cli/target/jingle.jar`. Running a Jingle file needs no package credentials.

| Dependency | Purpose | Pinned upstream source |
| --- | --- | --- |
| [`io.kerosenelabs:arg:0.2.0`](https://github.com/Kerosene-Labs/arg/packages/2230955?version=0.2.0) | CLI commands, positional arguments, flags, options and help syntax | [v0.2.0](https://github.com/Kerosene-Labs/arg/tree/v0.2.0) at [20d152d](https://github.com/Kerosene-Labs/arg/commit/20d152de0e0c941a458c65521419af01048a388b) |
| [`io.kerosenelabs:kindling:0.8.0`](https://github.com/Kerosene-Labs/kindling/packages?version=0.8.0) | HTTPS transport | [v0.8.0](https://github.com/Kerosene-Labs/kindling/tree/v0.8.0) at [0317fc7](https://github.com/Kerosene-Labs/kindling/commit/0317fc76ac85fa29668739b5d5962f1aa44d9b86) |

Use a full JDK 21 and run the following commands from the Jingle root. Choose **one** of these setup paths. Once both dependencies are cached, `./mvnw clean verify` is sufficient.

The [ORM module](../orm/) uses [jOOQ 3.21.10](https://www.jooq.org/download/versions) (Apache 2.0) on Java 21 for SQLite DDL, queries, and transactions. The CLI also bundles [Xerial SQLite JDBC 3.55.0.0](https://github.com/xerial/sqlite-jdbc/tree/3.55.0.0) (Apache 2.0) with native libraries for [SQLite storage](reference.md#sqlite-storage). The interpreter has no database dependency.

## Maven modules

The [root build](../pom.xml) assembles ten modules. Only the CLI requires Arg and Kindling. The launcher still runs one executable JAR.

| Module | Responsibility | Direct Jingle dependencies |
| --- | --- | --- |
| [interpreter](../interpreter/) | Lexer, checking, execution and the typed [inspection result](../interpreter/src/main/java/com/kerosenelabs/jingle/Inspection.java) | None |
| [ui](../ui/) | [WebUi](../ui/src/main/java/com/kerosenelabs/jingle/ui/WebUi.java) renders the [web console](ui.md) from a checked program and evaluates its forms. Bundles [htmx and compiled Tailwind CSS](ui.md#change-the-console) | interpreter |
| [dependencies](../dependencies/) | Maven Resolver 2.0.26, manifest edits, locked restores and offline [project classpaths](reference.md#project-dependencies) | None |
| [project](../project/) | [Sources](../project/src/main/java/com/kerosenelabs/jingle/project/Sources.java) discovers files, scaffolds resources and loads programs for execution or inspection | interpreter, dependencies |
| [analysis](../analysis/) | [Static checks and impact](analysis.md), symbol navigation, rename validation and CLI/MCP reports | project, interpreter |
| [jsonrpc](../jsonrpc/) | Shared [response envelopes](../jsonrpc/src/main/java/com/kerosenelabs/jingle/jsonrpc/JsonRpc.java) preserve request IDs, null results and errors | None |
| [lsp](../lsp/) | [LanguageServer](../lsp/src/main/java/com/kerosenelabs/jingle/lsp/LanguageServer.java) merges open buffers with project sources and serves editor requests | analysis, project, interpreter, jsonrpc |
| [mcp](../mcp/) | [McpServer](../mcp/src/main/java/com/kerosenelabs/jingle/mcp/McpServer.java) handles line-delimited tool requests for a project | analysis, project, interpreter, jsonrpc |
| [orm](../orm/) | SQLite schema initialization, schema validation, and relational operations | interpreter |
| [cli](../cli/) | Arg commands, local HTTPS, protocol startup and executable packaging | dependencies, interpreter, ui, project, analysis, lsp, mcp, orm |

To run both server suites with their dependencies, use the following command from the repository root with JDK 21. This build uses Maven Central and skips the CLI and its packaged integration tests.

```sh
./mvnw -pl mcp,lsp -am clean verify
```

Select just `mcp` or `lsp` after `-pl` to work on one server. Run the full build before testing the launcher so the executable JAR includes your changes.

## Test coverage

Each module [pom](../lsp/pom.xml) pins [jacoco-maven-plugin](https://jacoco.org) 0.8.16, the newest release on Maven Central; 0.8.17 exists only as a snapshot build. Two executions per module: `prepare-agent` sets the `argLine` property that the test runners pass to the JVM, and `report` writes `target/site/jacoco/jacoco.xml` at a deterministic default path. The nine library modules report at the `test` phase; [cli](../cli/pom.xml) reports at the `integration-test` phase so its failsafe integration tests count as well. The [coverage script](../coverage) sums the ten reports and enforces the floor described in [the contributing guide](contributing.md#measure-line-coverage).

## GitHub Packages

[GitHub’s Maven registry](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) requires authentication for package downloads. A Maven server named `github` with package read access works with the repository URL `https://maven.pkg.github.com/kerosene-labs/*`. The [optional settings file](../.mvn/github-settings.xml) reads credentials from the environment and declares the GitHub Packages origin.

In a POSIX shell with GitHub CLI authenticated and `read:packages` access, run

```sh
GITHUB_ACTOR="$(gh api user --jq .login)" GITHUB_TOKEN="$(gh auth token)" \
  ./mvnw -s .mvn/github-settings.xml clean verify
```

For a 401 or 403, check the account and package read scope. Add `-U` after correcting authentication to retry a cached resolution failure. Keep tokens out of POMs, committed files and logs.

## Public tags without GitHub credentials

Use this path for a fresh checkout without package access. It builds both projects from their release tags and installs their Maven artifacts locally. The [verification workflow](../.github/workflows/verify.yml) also checks the full commit IDs before building.

```sh
work=$(mktemp -d)
git clone --depth 1 --branch v0.2.0 https://github.com/Kerosene-Labs/arg.git "$work/arg"
git clone --depth 1 --branch v0.8.0 https://github.com/Kerosene-Labs/kindling.git "$work/kindling"
./mvnw -f "$work/arg/pom.xml" clean install
./mvnw -f "$work/kindling/pom.xml" clean install
./mvnw clean verify
```

Use a separate Maven cache for unreleased changes. See the [upstream workflow](contributing.md#upstream-frameworks) before changing either framework.

## Arg

[Arg 0.2.0](https://github.com/Kerosene-Labs/arg/releases/tag/v0.2.0) was published by the [release workflow](https://github.com/Kerosene-Labs/arg/actions/runs/50413185387). The published JAR and POM matched the tagged Java 21 build byte for byte. The SHA-256 of `arg-0.2.0.jar` is `5e439fcb5878a4e84d444408e284e4158da2bb18202b5442838eaa85eaeac0ba`.

[Arg PR #5](https://github.com/Kerosene-Labs/arg/pull/5) introduced the input binding API used by [Main](../cli/src/main/java/com/kerosenelabs/jingle/Main.java). Every Jingle command registers with `ArgumentParser`. Arg validates the arguments, supplies input values to the selected callback and exposes the command synopsis for `--help`. `parseOrThrow` leaves error output to the caller, which keeps protocol output clean for [Zed](zed.md). Jingle controls port validation, source checks, execution and exit codes.

The [CLI integration tests](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) check the packaged command from the caller’s perspective. They include paths with spaces, literal filenames after `--`, both flag positions, invalid input before file creation and stderr separation.

## Kindling

The [Kindling notes](kindling.md) cover the listener, query handling, release provenance, HTTPS tests and future work. The [interpreter](../interpreter/pom.xml) is independent of both frameworks and can be built with `./mvnw -pl interpreter -am clean verify` using only Maven Central.
