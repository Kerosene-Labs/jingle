# Kindling integration

The [CLI](../cli/pom.xml) depends on [`io.kerosenelabs:kindling:0.8.0`](https://github.com/Kerosene-Labs/kindling/packages?version=0.8.0). The server ships inside `cli/target/jingle.jar`. Only [LocalServer](../cli/src/main/java/com/kerosenelabs/jingle/LocalServer.java) imports `com.kerosenelabs.kindling`. The [interpreter module](../interpreter/pom.xml) can build independently with Maven Central.

## Building Jingle

See [Maven dependencies](dependencies.md) to resolve both Kindling and Arg, including the source build without GitHub credentials.

## Release provenance

The [v0.8.0 tag](https://github.com/Kerosene-Labs/kindling/tree/v0.8.0) points to [0317fc76ac85fa29668739b5d5962f1aa44d9b86](https://github.com/Kerosene-Labs/kindling/commit/0317fc76ac85fa29668739b5d5962f1aa44d9b86). The [tag workflow](https://github.com/Kerosene-Labs/kindling/actions/runs/50496026970) completed verification and published the Maven package. Kindling's 31 tests pass, including the redirect, content type and TLS wire tests. The published JAR matches a local Java 21 build from the same commit byte for byte, so Jingle requires no local patches.

The SHA-256 of `kindling-0.8.0.jar` is `8ab52a8f03e26315310efc3ab408fefc0e94e0cbd05d98b4c7689f4236eaef09`. To check a download in the default cache on macOS, run

```sh
shasum -a 256 ~/.m2/repository/io/kerosenelabs/kindling/0.8.0/kindling-0.8.0.jar
```

The [v0.7.0 release](https://github.com/Kerosene-Labs/kindling/tree/v0.7.0) at `83bc9fb4e3e0072a9ef25623f7ca5cbec80b60a4` introduced byte-counted bodies, PATCH and refused framing. The [v0.6.0 release](https://github.com/Kerosene-Labs/kindling/tree/v0.6.0) reproduces the earlier GET-only server.

## Server contract

[PR #20](https://github.com/Kerosene-Labs/kindling/pull/20) introduced `serve(SSLServerSocket)` in [0.5.0](https://github.com/Kerosene-Labs/kindling/tree/v0.5.0). Jingle creates the listener with an isolated TLS context. The default is IPv4 loopback. [Shared deployment](deployment.md) configures a different bind address on the caller-owned socket. Closing the listener stops acceptance without waiting for active workers. The CLI starts one Kindling singleton in its own JVM.

[PR #21](https://github.com/Kerosene-Labs/kindling/pull/21) fixed query handling in 0.5.1. Empty and bare parameters reach the handler, additional `=` and `?` characters remain in values and malformed percent escapes in the query produce a 400 before dispatch. Kindling’s convenience map keeps the last value for a key.

[PR #22](https://github.com/Kerosene-Labs/kindling/pull/22) added `ErrorHandler` in 0.6.0. Its default answer for a malformed request is now the status carried by `HttpRequest.Rejected`. Applications choose the response and reporting for failures that no request handler dealt with. Jingle answers with its own JSON errors and writes the [server log](reference.md#server-log).

Jingle uses the original target from `getResource()` so it can reject duplicates, distinguish `?visits` from `?visits=` and enforce [its own binding rules](reference.md#request-handling).

[HttpsIT](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) starts the packaged application on an ephemeral port, trusts only the printed certificate, compares HTTP results with in-memory evaluation and checks cleanup. [CliIT](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) exercises startup failure on an occupied port. The default local server binds to loopback. Shared mode checks a deployment credential before dispatch. Role policies, bounded workers, and graceful drain remain open.

| Source | Consequence for Jingle |
| --- | --- |
| [KindlingServer](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/KindlingServer.java) | Singleton, blocking serve, virtual thread per connection. Only the keystore overload sets JVM properties. Every matching handler runs. Install exactly one accepting dispatcher before serving. Use a fresh JVM per app and integration suite. |
| [RequestHandler](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/handler/RequestHandler.java) | Implement accepts, handle and handleError. Map known failures in handle. Jingle handles every exception in handle and replies with a generic 500 and request ID. |
| [ErrorHandler](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/handler/ErrorHandler.java) | Receives malformed requests, handler failures outside handle and broken connections with their phase. Messages can quote the client, so Jingle logs only the type and code location. Worker threads are named `req:UUID`, which Jingle uses as the [request ID](reference.md#server-log). |
| [HttpRequest](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/HttpRequest.java) | getPath separates the query and getResource retains it. The query accessor is spelled getQueryParmeters. getHeader ignores case. getContent returns the body read by byte count and decoded as strict UTF-8, or null. Refusals are `HttpRequest.Rejected` carrying the status to send. Transfer codings are refused. |
| [HttpMethod](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/constant/HttpMethod.java) and [HttpStatus](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/constant/HttpStatus.java) | Jingle accepts GET, POST, PUT, PATCH and DELETE. Kindling answers any other method with 501. Jingle maps 200, 201, 204, 400, 404, 405, 409, 413, 415 and 500, answers 403 to a [cross-site console form](ui.md#request-checks) and redirects `/` to the [web console](ui.md) with 302. Kindling sends 408, 411, 413, 431, 501 and 505 for refused framing. |
| [HttpResponse](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/src/java/com/kerosenelabs/kindling/HttpResponse.java) | Use Builder.status, contentType and content. Do not also set Content-Type manually. Text types declare `charset=utf-8`. A redirect status requires a Location header. The head is ASCII, the body is UTF-8 and Content-Length counts bytes. A 204 has no body or Content-Type. Header text with a line break is refused. Every response sends `Connection: close`. |

## Server work

**K0 — baseline.** The package includes the [MIT license](https://github.com/Kerosene-Labs/kindling/blob/v0.8.0/LICENSE.md). Keep the loopback tests running against K1. Test failure of the original keystore overload in Kindling independently of Jingle’s caller-owned listener.

**K1 — transport prerequisites.** Maintain changes in Kindling with its own tests and release pin. Update the CLI POM, source links and recorded checksum together after each upstream release.

Delivered in 0.7.0: byte-counted bodies with strict UTF-8, bounded heads and bodies, malformed framing refused before dispatch, PATCH, 201, 204, 405, 409, 411, 413, 415, 431, 501 and 505, and a 10-second read deadline that answers 408. Delivered in 0.8.0: 301, 302, 303, 307 and 308, the CSS and JavaScript types and the declared encoding of text. Open: a concurrency limit, an explicit bind address overload, readiness, drain and a worker timeout, and the upstream error mapping for 502 and 504 when outbound clients land.

- Read bounded bytes through one buffered stream, parse the head, normalize header names, reject ambiguous framing, read the exact body length across short reads, then decode strict UTF-8 for JSON. Set finite handshake/read deadlines, a concurrency limit, 16 KiB head and 1 MiB body defaults. Explicitly close after one response. Reject unsupported transfer encodings and require a length for writes. Document the HTTP subset.
- Handle malformed input before dispatch without logging payloads. Add 401, 403, 405, 408, 409, 411, 413, 415, 431, 501, 502, 503 and 504 with wire tests. Support Allow, WWW-Authenticate and Location. Verify the existing HTML content type. Reject line breaks in emitted headers. No body or Content-Length on 204. Report these failures through `ErrorHandler`.
- Add explicit bind address, isolated TLS context, readiness and stop/drain capability for interpreted applications. Preserve existing serve callers. Test a client TLS connection in the same process with separate trust settings. Bound active workers and drain time. Verify shutdown releases the port.
- Gate on TLS fixtures for split reads, multibyte text, empty and truncated bodies, mixed-case headers, unsupported methods, invalid lengths, excessive input, timeout and parallel requests. Verify **zero** domain calls on rejected requests. Test adapter failures independently of protocol failures.

## Proposed startup and shutdown sequence

Validate configuration and schema, construct the session factory and shared outbound client, install one RequestHandler on KindlingServer.getInstance(), then serve. Bind the socket on the configured interface and pass it to serve(SSLServerSocket). K1 adds readiness and worker drain handling. Close dependencies in reverse order on startup failure or after drain. No secrets in arguments, diagnostics or source.

The dispatcher accepts every parsed request. Match method and path once, split before percent decoding, reject invalid escapes and encoded separators, decode query parameters once from the raw target and reject unexpected or repeated scalar keys. Return 404 for an unknown path, 405 with Allow for a known path with the wrong supported verb. Reject overlapping templates when loading the program. Authenticate and authorize before decoding business data or accessing storage. Only the adapter imports Kindling request/response types. Domain code receives typed values. Verify exactly one invocation per request, including failures.
