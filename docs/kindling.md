# Kindling Integration

Only [`LocalServer`](../cli/src/main/java/com/kerosenelabs/jingle/LocalServer.java) imports `com.kerosenelabs.kindling`. The server ships inside `cli/target/jingle.jar` using [`io.kerosenelabs:kindling:0.8.0`](https://github.com/Kerosene-Labs/kindling/packages?version=0.8.0). See [Build & Maven dependencies](dependencies.md) for setup.

## Release provenance

- **Tag:** [`v0.8.0`](https://github.com/Kerosene-Labs/kindling/tree/v0.8.0) at `0317fc76ac85fa29668739b5d5962f1aa44d9b86`
- **SHA-256 (`kindling-0.8.0.jar`):** `8ab52a8f03e26315310efc3ab408fefc0e94e0cbd05d98b4c7689f4236eaef09`
- Verify locally on macOS:
  ```sh
  shasum -a 256 ~/.m2/repository/io/kerosenelabs/kindling/0.8.0/kindling-0.8.0.jar
  ```
- No local patches are required; the published JAR matches a Java 21 source build byte for byte.
- Previous pinned milestones: `v0.7.0` (`83bc9fb`, byte-counted bodies, `PATCH`, refused framing) and `v0.6.0` (GET-only with `ErrorHandler`).

## Server contract

| Kindling API | How Jingle uses it |
| --- | --- |
| `KindlingServer` | Singleton with virtual thread per connection. Jingle installs one accepting dispatcher and passes a caller-owned `SSLServerSocket` (`serve(SSLServerSocket)`). |
| `RequestHandler` | Catches all exceptions inside `handle` and returns sanitized `500` responses with an `X-Request-Id`. |
| `ErrorHandler` | Receives malformed requests, handler failures, and broken connections (logs exception type and location only—never payloads). Worker thread name `req:UUID` supplies the request ID. |
| `HttpRequest` | Uses `getResource()` (raw target) so Jingle can distinguish `?visits` from `?visits=`, reject duplicate query keys, and enforce [its own binding rules](reference.md#request-handling). |
| `HttpMethod` / `HttpStatus` | Supports `GET`, `POST`, `PUT`, `PATCH`, `DELETE`; Kindling handles `408`, `411`, `413`, `431`, `501`, and `505` framing refusals before dispatch. |
| `HttpResponse` | Uses `Builder.status`, `contentType`, and `content` (`charset=utf-8` on text, no body/`Content-Type` on `204`, `Connection: close`). |

[`HttpsIT`](../cli/src/test/java/com/kerosenelabs/jingle/HttpsIT.java) verifies loopback TLS, parity with `eval`, and cleanup against the packaged CLI. [`CliIT`](../cli/src/test/java/com/kerosenelabs/jingle/CliIT.java) tests startup failure on occupied ports.

## Open transport work

Delivered in `0.7.0` / `0.8.0`: byte-counted strict UTF-8 bodies, 16 KiB head / 1 MiB body limits, 10s read deadline (`408`), `PATCH`, `201`/`204`/`405`/`409`/`411`/`413`/`415`/`431`/`501`/`505`, redirect statuses (`301`/`302`/`303`/`307`/`308`), and CSS/JS content types.

Still open for future Kindling releases:
- Concurrency limits and worker timeouts
- Explicit bind-address overload, readiness checks, and graceful worker drain
- Upstream error mapping (`502`/`504`) once outbound HTTP clients land
- Per-route role policies (beyond single-credential shared mode)

## Target startup & shutdown sequence

1. Validate config and SQLite schema.
2. Install one `RequestHandler` on `KindlingServer.getInstance()`.
3. Bind the caller-owned `SSLServerSocket` and call `serve(SSLServerSocket)`.
4. Match `(method, path)` once, enforce auth/origin checks before decoding business inputs, and log without secrets or payloads.
5. On shutdown, drain active workers and close dependencies in reverse order.
