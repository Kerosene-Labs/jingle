# Kindling integration

The [CLI](../cli/pom.xml) depends on [`io.kerosenelabs:kindling:0.5.1`](https://github.com/Kerosene-Labs/kindling/packages/2224233?version=0.5.1). The server ships inside `cli/target/jingle.jar`. Only [LocalServer](../cli/src/main/java/com/kerosenelabs/jingle/LocalServer.java) imports `com.kerosenelabs.kindling`. The [interpreter module](../interpreter/pom.xml) can build independently with Maven Central.

## Building Jingle

[GitHub Packages](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) requires authentication for Maven downloads, including public packages. Choose one setup below. With Kindling cached, run `./mvnw clean verify` normally.

### Download with GitHub Packages

If your Maven settings already configure a server named `github` with package read access, run `./mvnw clean verify`. Otherwise the [optional settings file](../.mvn/github-settings.xml) reads credentials from the environment and declares the GitHub Packages origin. In a POSIX shell with an authenticated GitHub CLI and the `read:packages` scope, use the following command from Jingle's root.

```sh
GITHUB_ACTOR="$(gh api user --jq .login)" GITHUB_TOKEN="$(gh auth token)" \
  ./mvnw -s .mvn/github-settings.xml clean verify
```

For a 401 or 403, check the account and package read scope. After correcting authentication, add `-U` to retry a cached resolution failure. Keep tokens out of POMs, source files and logs.

### Build from the public tag without GitHub credentials

Run from the Jingle root with Git and a full JDK 21. Use a new temporary directory so an existing Kindling checkout is unaffected.

```sh
work=$(mktemp -d)
git clone --depth 1 --branch v0.5.1 https://github.com/Kerosene-Labs/kindling.git "$work/kindling"
./mvnw -f "$work/kindling/pom.xml" clean install
./mvnw clean verify
```

The install step puts the locally built jar into your Maven cache. Use a separate cache for local development versions to keep released coordinates reproducible.

## Release provenance

The [v0.5.1 tag](https://github.com/Kerosene-Labs/kindling/tree/v0.5.1) points to [bd1a2a9eba2660e1753622adf365163d7707dc69](https://github.com/Kerosene-Labs/kindling/commit/bd1a2a9eba2660e1753622adf365163d7707dc69). The [tag workflow](https://github.com/Kerosene-Labs/kindling/actions/runs/50409108667) completed verification and published the Maven package. A fresh checkout at that tag passed the four query tests and two listener tests. The published JAR and POM matched the local Java 21 build byte for byte. Jingle requires no additional local patches.

The SHA-256 of `kindling-0.5.1.jar` is `7e8c08a0070704d2e107ba29a45913e682708a5d8165a1f666179d17063c78e5`. To check a download in the default cache on macOS, run

```sh
shasum -a 256 ~/.m2/repository/io/kerosenelabs/kindling/0.5.1/kindling-0.5.1.jar
```

## Server contract

[PR #20](https://github.com/Kerosene-Labs/kindling/pull/20) introduced `serve(SSLServerSocket)` in [0.5.0](https://github.com/Kerosene-Labs/kindling/tree/v0.5.0). Jingle creates the listener with an isolated TLS context on IPv4 loopback. Closing the listener stops acceptance without waiting for active workers. The CLI starts one Kindling singleton in its own JVM.

[PR #21](https://github.com/Kerosene-Labs/kindling/pull/21) fixed query handling in 0.5.1. Empty and bare parameters reach the handler, additional `=` and `?` characters remain in values and malformed percent escapes in the query produce a plain 400 before dispatch. Kindling’s convenience map keeps the last value for a key. Jingle uses the original target from `getResource()` so it can reject duplicates, distinguish `?visits` from `?visits=` and enforce [its own binding rules](reference.md#request-handling).

[HttpsIT](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) starts the packaged application on an ephemeral port, trusts only the printed certificate, compares HTTP results with in-memory evaluation and checks cleanup. [CliIT](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) exercises startup failure on an occupied port. The demo has no user authentication, request deadlines, bounded worker pool or graceful drain. Keep it on loopback.

| Source | Consequence for Jingle |
| --- | --- |
| [KindlingServer](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/src/java/com/kerosenelabs/kindling/KindlingServer.java) | Singleton, blocking serve, virtual thread per connection. Only the keystore overload sets JVM properties. Every matching handler runs. Install exactly one accepting dispatcher before serving. Use a fresh JVM per app and integration suite. |
| [RequestHandler](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/src/java/com/kerosenelabs/kindling/handler/RequestHandler.java) | Implement accepts, handle and handleError. Map known failures in handle. Jingle replies with a generic 500 on unexpected handler failure. |
| [HttpRequest](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/src/java/com/kerosenelabs/kindling/HttpRequest.java) | getPath separates the query. getResource retains it. The query accessor is spelled getQueryParmeters. Header lookup for Content-Length is case sensitive. A single character read cannot reliably consume a byte-framed body. Fix before writes. |
| [HttpMethod](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/src/java/com/kerosenelabs/kindling/constant/HttpMethod.java) and [HttpStatus](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/src/java/com/kerosenelabs/kindling/constant/HttpStatus.java) | Jingle v0 accepts GET only. The adapter maps 200, 400, 404 and 500. Requests with another method parsed by Kindling receive 404. K1 covers unsupported methods and additional statuses. |
| [HttpResponse](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/src/java/com/kerosenelabs/kindling/HttpResponse.java) | Use Builder.status, contentType and content. Do not also set Content-Type manually. Make the writer and length calculation explicitly agree on UTF-8. |

## Server work

**K0 — baseline.** The package includes the [MIT license](https://github.com/Kerosene-Labs/kindling/blob/v0.5.1/LICENSE.md). Keep the loopback tests running against K1. Test failure of the original keystore overload in Kindling independently of Jingle’s caller-owned listener.

**K1 — transport prerequisites.** Maintain changes in Kindling with its own tests and release pin. Update the CLI POM, source links and recorded checksum together after each upstream release.

- Read bounded bytes through one buffered stream, parse the head, normalize header names, reject ambiguous framing, read the exact body length across short reads, then decode strict UTF-8 for JSON. Set finite handshake/read deadlines, a concurrency limit, 16 KiB head and 1 MiB body defaults. Explicitly close after one response. Reject unsupported transfer encodings and require a length for writes. Document the HTTP subset.
- Handle malformed input before dispatch without logging payloads. Add 401, 403, 405, 408, 409, 411, 413, 415, 431, 501, 502, 503 and 504 with wire tests. Support Allow, WWW-Authenticate and Location. Verify the existing HTML content type. Reject line breaks in emitted headers. No body or Content-Length on 204. Provide a sanitized protocol error hook so Jingle can emit its JSON shape without a JSON dependency in Kindling.
- Add explicit bind address, isolated TLS context, readiness and stop/drain capability for interpreted applications. Preserve existing serve callers. Test a client TLS connection in the same process with separate trust settings. Bound active workers and drain time. Verify shutdown releases the port.
- Gate on TLS fixtures for split reads, multibyte text, empty and truncated bodies, mixed-case headers, unsupported methods, invalid lengths, excessive input, timeout and parallel requests. Verify **zero** domain calls on rejected requests. Test adapter failures independently of protocol failures.

## Proposed v1 startup

Validate configuration and schema, construct the session factory and shared outbound client, install one RequestHandler on KindlingServer.getInstance(), then serve. Bind the socket on the configured interface and pass it to serve(SSLServerSocket). K1 adds readiness and worker drain handling. Close dependencies in reverse order on startup failure or after drain. No secrets in arguments, diagnostics or source.

The dispatcher accepts every parsed request. Match method and path once, split before percent decoding, reject invalid escapes and encoded separators, decode query parameters once from the raw target and reject unexpected or repeated scalar keys. Return 404 for an unknown path, 405 with Allow for a known path with the wrong supported verb. Reject overlapping templates when loading the program. Authenticate and authorize before decoding business data or accessing storage. Only the adapter imports Kindling request/response types. Domain code receives typed values. Verify exactly one invocation per request, including failures.
