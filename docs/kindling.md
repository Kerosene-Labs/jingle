# Kindling integration

The [CLI](../cli/pom.xml) depends on [`io.kerosenelabs:kindling:0.6.0`](https://github.com/Kerosene-Labs/kindling/packages/2224233?version=0.6.0). The server ships inside `cli/target/jingle.jar`. Only [LocalServer](../cli/src/main/java/com/kerosenelabs/jingle/LocalServer.java) imports `com.kerosenelabs.kindling`. The [interpreter module](../interpreter/pom.xml) can build independently with Maven Central.

## Building Jingle

See [Maven dependencies](dependencies.md) to resolve both Kindling and Arg, including the source build without GitHub credentials.

## Release provenance

The [v0.6.0 tag](https://github.com/Kerosene-Labs/kindling/tree/v0.6.0) points to [664b753f85106fa607d762fded0f3ccaaf56c5f4](https://github.com/Kerosene-Labs/kindling/commit/664b753f85106fa607d762fded0f3ccaaf56c5f4). The [tag workflow](https://github.com/Kerosene-Labs/kindling/actions/runs/50433103480) completed verification and published the Maven package. A fresh checkout at that tag passed the four error handler tests, four query tests and two listener tests. The published JAR and POM matched the local Java 21 build byte for byte. Jingle requires no additional local patches.

The SHA-256 of `kindling-0.6.0.jar` is `95a255873ba42b99a282573288188f5981ff174dfc7a853a8a1ff17b861cec65`. To check a download in the default cache on macOS, run

```sh
shasum -a 256 ~/.m2/repository/io/kerosenelabs/kindling/0.6.0/kindling-0.6.0.jar
```

## Server contract

[PR #20](https://github.com/Kerosene-Labs/kindling/pull/20) introduced `serve(SSLServerSocket)` in [0.5.0](https://github.com/Kerosene-Labs/kindling/tree/v0.5.0). Jingle creates the listener with an isolated TLS context on IPv4 loopback. Closing the listener stops acceptance without waiting for active workers. The CLI starts one Kindling singleton in its own JVM.

[PR #21](https://github.com/Kerosene-Labs/kindling/pull/21) fixed query handling in 0.5.1. Empty and bare parameters reach the handler, additional `=` and `?` characters remain in values and malformed percent escapes in the query produce a 400 before dispatch. Kindling’s convenience map keeps the last value for a key.

[PR #22](https://github.com/Kerosene-Labs/kindling/pull/22) added `ErrorHandler` in 0.6.0. Applications choose the response and reporting for failures that no request handler dealt with. Jingle answers with its own JSON errors and writes the [server log](reference.md#server-log).

Jingle uses the original target from `getResource()` so it can reject duplicates, distinguish `?visits` from `?visits=` and enforce [its own binding rules](reference.md#request-handling).

[HttpsIT](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) starts the packaged application on an ephemeral port, trusts only the printed certificate, compares HTTP results with in-memory evaluation and checks cleanup. [CliIT](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) exercises startup failure on an occupied port. The local server binds to loopback. Keep it there and use sample data. It lacks user authentication, request deadlines, a bounded worker pool and graceful drain.

| Source | Consequence for Jingle |
| --- | --- |
| [KindlingServer](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/KindlingServer.java) | Singleton, blocking serve, virtual thread per connection. Only the keystore overload sets JVM properties. Every matching handler runs. Install exactly one accepting dispatcher before serving. Use a fresh JVM per app and integration suite. |
| [RequestHandler](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/handler/RequestHandler.java) | Implement accepts, handle and handleError. Map known failures in handle. Jingle handles every exception in handle and replies with a generic 500 and request ID. |
| [ErrorHandler](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/handler/ErrorHandler.java) | Receives malformed requests, handler failures outside handle and broken connections with their phase. Messages can quote the client, so Jingle logs only the type and code location. Worker threads are named `req:UUID`, which Jingle uses as the [request ID](reference.md#server-log). |
| [HttpRequest](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/HttpRequest.java) | getPath separates the query. getResource retains it. The query accessor is spelled getQueryParmeters. Header lookup for Content-Length is case sensitive. A single character read cannot reliably consume a byte-framed body. Fix before writes. |
| [HttpMethod](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/constant/HttpMethod.java) and [HttpStatus](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/constant/HttpStatus.java) | Jingle accepts GET only. The adapter maps 200, 400, 404 and 500. Requests with another method parsed by Kindling receive 404. K1 covers unsupported methods and additional statuses. |
| [HttpResponse](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/src/java/com/kerosenelabs/kindling/HttpResponse.java) | Use Builder.status, contentType and content. Do not also set Content-Type manually. Make the writer and length calculation explicitly agree on UTF-8. |

## Server work

**K0 — baseline.** The package includes the [MIT license](https://github.com/Kerosene-Labs/kindling/blob/v0.6.0/LICENSE.md). Keep the loopback tests running against K1. Test failure of the original keystore overload in Kindling independently of Jingle’s caller-owned listener.

**K1 — transport prerequisites.** Maintain changes in Kindling with its own tests and release pin. Update the CLI POM, source links and recorded checksum together after each upstream release.

- Read bounded bytes through one buffered stream, parse the head, normalize header names, reject ambiguous framing, read the exact body length across short reads, then decode strict UTF-8 for JSON. Set finite handshake/read deadlines, a concurrency limit, 16 KiB head and 1 MiB body defaults. Explicitly close after one response. Reject unsupported transfer encodings and require a length for writes. Document the HTTP subset.
- Handle malformed input before dispatch without logging payloads. Add 401, 403, 405, 408, 409, 411, 413, 415, 431, 501, 502, 503 and 504 with wire tests. Support Allow, WWW-Authenticate and Location. Verify the existing HTML content type. Reject line breaks in emitted headers. No body or Content-Length on 204. Report these failures through `ErrorHandler`.
- Add explicit bind address, isolated TLS context, readiness and stop/drain capability for interpreted applications. Preserve existing serve callers. Test a client TLS connection in the same process with separate trust settings. Bound active workers and drain time. Verify shutdown releases the port.
- Gate on TLS fixtures for split reads, multibyte text, empty and truncated bodies, mixed-case headers, unsupported methods, invalid lengths, excessive input, timeout and parallel requests. Verify **zero** domain calls on rejected requests. Test adapter failures independently of protocol failures.

## Proposed startup and shutdown sequence

Validate configuration and schema, construct the session factory and shared outbound client, install one RequestHandler on KindlingServer.getInstance(), then serve. Bind the socket on the configured interface and pass it to serve(SSLServerSocket). K1 adds readiness and worker drain handling. Close dependencies in reverse order on startup failure or after drain. No secrets in arguments, diagnostics or source.

The dispatcher accepts every parsed request. Match method and path once, split before percent decoding, reject invalid escapes and encoded separators, decode query parameters once from the raw target and reject unexpected or repeated scalar keys. Return 404 for an unknown path, 405 with Allow for a known path with the wrong supported verb. Reject overlapping templates when loading the program. Authenticate and authorize before decoding business data or accessing storage. Only the adapter imports Kindling request/response types. Domain code receives typed values. Verify exactly one invocation per request, including failures.
