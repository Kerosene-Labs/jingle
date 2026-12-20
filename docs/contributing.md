# Contributing & Documentation Workflow

Keep guides, reference, executable examples, grammar, and tests in sync in every change. Describe implemented behavior in the present tense; keep proposals in [`v1.md`](v1.md) or GitHub issues until their examples pass.

## Adding a language feature

1. **Start with examples:** Add a runnable project in `docs/examples/` (with `jingle.toml` and at least one `web resource`) and a rejected case in `fixtures/invalid/`. Don't duplicate runnable programs across prose pages.
2. **Update docs and grammar:** Add task guidance to the relevant guide, precise rules to [`reference.md`](reference.md), grammar changes to [`spec/v0.ebnf`](../spec/v0.ebnf), and link both from [`docs/README.md`](README.md).
3. **Update all consumers & tests:** Update `interpreter`, `cli`, `lsp`, and `mcp` together whenever a language rule changes. Add assertions in [`ProgramTest`](../interpreter/src/test/java/com/kerosenelabs/jingle/ProgramTest.java) and relevant integration tests ([`CliIT`](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java), [`HttpsIT`](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java), [`LanguageServerIT`](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java), [`McpIT`](../cli/src/test/java/com/kerosenelabs/jingle/McpIT.java)).
4. **Update status:** Record shipped changes in [`implementation.md`](implementation.md). Before 1.0, replace superseded behavior directly—remove obsolete syntax, aliases, and fallbacks.

## Verification

Run the full build on **JDK 21** from the repository root:

```sh
./mvnw clean verify
```

Smoke-test the packaged CLI against a passing and failing input:

```sh
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=2'
./jingle check fixtures/invalid/unknown-name.jgl
```

Expect `200` for the first and `JGL108` with exit code `1` for the second.

- **Semantic changes:** Compare `./jingle analyze docs/examples/catalog --at resources/reports/report.jgl:8:26` with MCP and LSP output.
- **Zed changes:** Rebuild [`editors/zed`](zed.md#implementation--verification) separately and test highlighting on an incomplete string.
- **Arg / Kindling upgrades:** Compare registry and source-tag builds; check CLI output/exit codes for Arg and HTTPS vs. `eval` parity for Kindling.

## Measure request capacity

[`CapacityIT`](../cli/src/test/java/com/kerosenelabs/jingle/CapacityIT.java) ramps HTTPS arrival rates against the packaged CLI and is skipped by default so `./mvnw clean verify` stays fast:

```sh
./mvnw -pl cli -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=CapacityIT -Djingle.capacity=true
```

Each step runs a 3s warm-up + 10s fixed rate and fails if error rate > 0.1%, p99 latency > 250 ms, scheduling lag > 50 ms, or sustained throughput < 100 RPS. Tune with `-Djingle.capacity.start`, `.step`, `.max`, `.seconds`, `.warmup`, `.p99Millis`, `.minimum`, and `.path`. Reports write to `cli/target/capacity-report.txt`.

## Measure line coverage

JaCoCo generates `target/site/jacoco/jacoco.xml` in every module during `clean verify`. Summarize and check the floor (default **80%**):

```sh
./coverage
./coverage 90
```

`./coverage` reads existing reports without rebuilding.

## Upstream frameworks

Arg owns CLI/argument parsing; Kindling owns HTTP/TLS transport. Jingle owns command names, semantics, exit codes, and response contracts.

Before changing Arg or Kindling:
1. Notify the maintainer which repo will change, why, and how Jingle will use it (before editing, pushing, or publishing).
2. Keep the change reusable and follow the owning repo's conventions and release process.
3. Verify Jingle against a staged artifact in a separate Maven cache, then pin the released version and update the CI commit SHA.

## Documentation style

- Keep **first-run tutorials** (`getting-started.md`) separate from **exact rules** (`reference.md`)—similar to Clojure's split between Getting Started and Reader Reference.
- Use comparison tables when introducing related forms or error codes.
- Distinguish JDK 21 runtime setup from day-to-day `.jgl` commands.
- Document operational concerns (config, logs, TLS, shutdown) alongside `jingle run`.
