# Maintaining the documentation

Claude and Codex share one documentation set. The owner of a behavior change updates the relevant guide, reference, example and tests in the same change. The reviewer runs the documented command from the root and verifies both the result and a failure. Record results and remaining limitations in the handoff. For internal changes review the architecture notes and document any changed development steps.

## Planning a change

Choose a [feature issue](features.md) and check its prerequisites. Start the discussion with a request, the response a caller should receive and one case that must fail. Link the issue in the handoff so a reviewer can compare the implementation with the original example.

Describe supported behavior in the present tense. Keep proposals in the [design](v1.md) and on GitHub until their examples pass. Keep exact versions in dependency instructions and release records where readers need them to reproduce a build.

## Adding a language feature

1. Start with a small program and a rejected variant. Put runnable examples in docs/examples and use them as test inputs. Give each example project a `jingle.toml` with a [name](reference.md#project-settings) and at least one [`web resource`](ui.md#choose-what-people-see). Keep speculative examples in the design until they pass. Do not copy a runnable program into multiple pages.
2. Add a short guide for the task and a reference entry for precise grammar, types, defaults, effects, errors and evaluation. Update [the grammar](../spec/v0.ebnf) with the parser. Link both from the [index](README.md). Include one recovery step for common failures.
3. Run `./mvnw clean verify` and the guide commands. The [interpreter tests](../interpreter/src/test/java/com/kerosenelabs/jingle/ProgramTest.java) load the source files directly. The CLI packages [the catalog](examples/catalog/) as the starter, without its `jingle.toml`. Add assertions for each new example. Use the packaged [CLI](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java), [HTTPS](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) and [LSP](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java) suites for changes at those boundaries.
4. Update the implementation board with what shipped and what remains. When a feature graduates from proposal to supported behavior, link its reference from the design. During initial development, replace superseded behavior directly. Remove obsolete syntax, aliases and fallback paths. Update the interpreter, CLI, LSP and MCP together wherever a rule changes. No migration guide is required for pre-release language changes.

## Verify the user path

Run `./mvnw clean verify` on Java 21. This builds all [nine Maven modules](dependencies.md#maven-modules) and checks the executable JAR. Keep unit tests with the owning module and exercise both protocols through the packaged CLI in [McpIT](../cli/src/test/java/com/kerosenelabs/jingle/McpIT.java) and [LanguageServerIT](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java). Test `./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=2'` and `./jingle check fixtures/invalid/unknown-name.jgl` from the root. Expect a 200 response and a JGL108 error with exit code 1 respectively. Keep examples runnable from the packaged JAR. A source change must take effect on the next invocation without rebuilding the interpreter.

For semantic changes, compare `./jingle analyze docs/examples/catalog --at resources/reports/report.jgl:8:26` with the corresponding [MCP and LSP queries](analysis.md). Verify an invalid edit cannot silently change a binding.

For [Zed](zed.md) changes, build the adapter separately and check a `.jgl` file with an unfinished string. For [Arg and Kindling](dependencies.md) upgrades, compare the registry and source-tag builds. Check CLI output and exit codes for Arg changes. Compare HTTPS with `eval` for Kindling changes.

## Measure request capacity

[CapacityIT](../cli/src/test/java/com/kerosenelabs/jingle/CapacityIT.java) starts the packaged CLI with the [catalog](examples/catalog/) on an ephemeral loopback port and ramps the request rate over HTTPS. It is skipped unless the property is set, so `./mvnw clean verify` stays fast. Run it from the root:

```sh
./mvnw -pl cli -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=CapacityIT -Djingle.capacity=true
```

Each step holds a fixed arrival rate for 10 seconds after a 3-second warm-up. A step passes when at most 0.1% of requests fail, p99 latency measured from the scheduled arrival is 250 ms or less, and the generator sends each request within 50 ms of schedule. The search stops at the first failing step. The sustained rate is the last passing one, and the test fails if it is below 100 RPS. Tune the search with `-Djingle.capacity.start`, `.step`, `.max`, `.seconds`, `.warmup`, `.p99Millis`, `.minimum` and `.path`. The table is also written to `cli/target/capacity-report.txt`.

The load generator shares the machine with the server, so a result is a lower bound for that machine. Connection failures are reported by cause: `connect failed` means the connection was reset while opening, and `header parser received no bytes` means the server closed a connection that the client was reusing. Treat either as a finding, not as noise.

## Measure line coverage

JaCoCo runs in every build and writes each module's report to `target/site/jacoco/jacoco.xml`, so `./mvnw clean verify` stays green and fast without requesting coverage. Summarise the reports from the root:

```sh
./coverage
```

The script sums the line counters of the main sources in the [nine Maven modules](dependencies.md#maven-modules), prints each module and the global figure, and exits 1 when the global figure is below the floor. The floor is 80 percent by default, or pass a number: `./coverage 90` fails while the suite sits at 85.2 percent. Read the numbers only after a `clean verify` that includes your changes; the script reads existing reports and rebuilds nothing.

The floor applies to the global figure only; per-module floors remain open. Sources that never run in a module JVM keep their lines uncovered: [Main.java](../cli/src/main/java/com/kerosenelabs/jingle/Main.java) runs through the packaged JAR in a subprocess, `LocalTls.create` shells out to the JDK `keytool`, and `LocalServer.serve` blocks on a live socket. MCP and CLI still want in-process drivers for their remaining halves. The language server now runs end to end in [LanguageServerFlowTest](../lsp/src/test/java/com/kerosenelabs/jingle/lsp/LanguageServerFlowTest.java), which drives open, diagnostics, quickfixes, completions, call hierarchy, rename, watched files, malformed framing and shutdown through [LanguageServer.listen](../lsp/src/main/java/com/kerosenelabs/jingle/lsp/LanguageServer.java).

## Upstream frameworks

When a missing capability belongs in Arg or Kindling, tell the maintainer which project you plan to change, why, and how Jingle will use the result. Give this notice before starting upstream work and before pushing or publishing. Keep the change general enough for other users of the framework and follow its existing API style, tests and release process.

Arg owns command and input parsing. Kindling owns HTTP and TLS transport. Jingle owns command names, option meanings, exit codes, language behavior and its HTTP response contract. Avoid local copies or framework patches tied to one Jingle use case.

Test the upstream change with independent examples and existing callers. Verify Jingle against a staged package in a separate Maven cache. After upstream checks pass, publish the release, pin the registry version in Jingle and update the public source revision in CI. Rebuild from the published package and record the results.

## Documentation models

- [Clojure's getting started guide](https://clojure.org/guides/getting_started) and [reader reference](https://clojure.org/reference/reader) separate the first working session from precise source rules. Jingle starts with a file check and keeps grammar in a separate reference.
- [Groovy's syntax chapter](https://docs.groovy-lang.org/docs/latest/html/documentation/core-syntax.html) illustrates language forms and differences between them. Use comparison tables when Jingle gains multiple literal or binding forms.
- [JRuby's project guide](https://github.com/jruby/jruby) makes JVM integration visible to newcomers. Distinguish the JDK used for the runtime from the ordinary commands used to interpret source files.
- [Spring Boot's introduction](https://docs.spring.io/spring-boot/index.html) puts application startup and operational concerns in context. Document configuration, readiness, credentials and shutdown alongside the run command.
