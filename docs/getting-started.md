# Getting Started

This guide takes you from a fresh checkout to a running Jingle API with typed validation, lists and loops, write endpoints, SQLite persistence, and a local HTTPS server with a built-in web console.

## Prerequisites

- **JDK 21** (full JDK, including `keytool` for local HTTPS)
- On macOS, select Java 21 if needed:
  ```sh
  export JAVA_HOME=$(/usr/libexec/java_home -v 21)
  ```
- Verify with `./mvnw -v`.

In this checkout, `./jingle` runs the locally built interpreter. If you add it to your `PATH`, you can invoke `jingle` from anywhere. On Windows, use `.\mvnw.cmd` and `java -jar cli/target/jingle.jar`.

## Build once

First-time setup requires installing the two pinned dependencies (Arg and Kindling)—see [Build & Maven dependencies](dependencies.md). Once cached, build and verify with:

```sh
./mvnw clean verify
./jingle --version
```

Maven builds and tests the Java runtime. Your `.jgl` files have no compile or build step: editing a source file takes effect on the next `check`, `eval`, or `run`.

Run `./jingle` or `./jingle --help` to see all commands and options.

## Create your first project

A Jingle service is just a directory. Scaffold the starter project, check it, and evaluate two requests:

```sh
./jingle new store
./jingle check store
./jingle eval store /api/reports/Ada
./jingle eval store /api/health
```

```text
Created store
OK store
{"status":200,"body":{"label":"Report for Ada"}}
{"status":200,"body":{"ready":true}}
```

- `new` copies the [catalog example](examples/catalog/) and refuses to overwrite an existing directory.
- Every resource lives in its own subdirectory under `resources/`.
- Every endpoint mounts under `/api` at runtime.
- `eval` executes one request in memory without opening a network port.

Try editing `"Report for "` in `store/resources/reports/lib/labels.jgl` and re-running `./jingle eval store /api/reports/Ada`. To add another resource, run `jingle add resource Customer` inside `store/` ([resources guide](resources.md)).

### Name your app

Add a `jingle.toml` file beside `resources/` to set the display name shown in the [web console](ui.md) (see [store/jingle.toml](examples/store/jingle.toml)):

```toml
name = "Corner store"
```

Without `jingle.toml`, the console formats the directory name instead (for example, `order_desk` becomes **Order desk**).

## Accept and validate inputs

The [greeting example](examples/greeting/resources/greetings/greeting.jgl) declares two required inputs: `name` from the path and `visits` from the query string. `let` binds a typed local value, and `if … else` chooses the response.

```sh
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=2'
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=0'
```

```text
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
{"status":400,"body":{"error":"Visits must be positive"}}
```

Try omitting `?visits=2`: Jingle rejects the request with `missing_input` for `visits` before executing your endpoint body. Always quote request targets containing `?` or `&` so your shell doesn't interpret them.

## Build lists with bounded loops

The [people example](examples/people/resources/people/person.jgl) transforms a `List of Text` using a bounded `for each` loop:

```jingle
let greetings as List of Text be []
for each name in names
    let greeting as Text be "Hello, " + name
    add greeting to greetings
```

Run it with both non-empty and empty inputs:

```sh
./jingle eval docs/examples/people '/api/people?empty=false'
./jingle eval docs/examples/people '/api/people?empty=true'
```

- `empty=false` returns `200` with `{"items":[{"message":"Hello, Ada"},{"message":"Hello, Lin"}]}`.
- `empty=true` returns `200` with `{"items":[]}`.

To see how Jingle catches type mismatches inside lists, run:

```sh
./jingle check fixtures/invalid/mixed-array.jgl
```

That exits `1` with `JGL109` on `42`. See [arrays and loops](reference.md#arrays-and-loops) for rules and limits.

## Check a single file and fix diagnostics

While `run`, `eval`, `inspect`, and `analyze` take a project directory, `check` also accepts a single `.jgl` file:

```sh
./jingle check docs/examples/catalog/resources/reports/report.jgl
./jingle check fixtures/invalid/unknown-name.jgl
```

The second command fails with exit code `1`:

```text
fixtures/invalid/unknown-name.jgl:4:22 [JGL108] Unknown name 'nmae'. Did you mean 'name'?
```

- A file **inside** a project is checked together with its whole project so its imports resolve against sibling files.
- A file **outside** a project is checked standalone and cannot use imports.
- Pass `--json` (`./jingle check --json .`) for machine-readable diagnostics in CI or scripts. See [diagnostics](reference.md#diagnostics) for every error code.

## Send write requests

The [store example](examples/store/resources/items/item.jgl) defines `POST`, `PUT`, `PATCH`, and `DELETE` endpoints on `/items` (mounted at `/api/items`):

```sh
./jingle check docs/examples/store
./jingle eval docs/examples/store /api/items --method POST --body '{"title":"Desk","quantity":3}'
./jingle eval docs/examples/store /api/items/7 --method PATCH --body '{"active":true}'
./jingle eval docs/examples/store /api/items/7 --method DELETE
./jingle eval docs/examples/store /api/items/7
```

| Request | Status | Outcome |
| --- | --- | --- |
| `POST /api/items` | `201` | Returns the created object |
| `PATCH /api/items/7` | `200` | Returns the updated object |
| `DELETE /api/items/7` | `204` | Empty body |
| `GET /api/items/7` | `405` | `method_not_allowed` (no `GET` handler declared) |

Try `"quantity":"3"` to verify that Jingle rejects type mismatches with `invalid_input` instead of coercing strings to integers.

## Store resources in SQLite

Mark a resource `persistent resource` or `persistent web resource` to back it with a SQLite table. The [directory example](examples/directory/) defines a [customer](examples/directory/resources/customers/customer.jgl) with a unique email and an [order](examples/directory/resources/orders/order.jgl) that references the customer by ID.

Initialize a scratch database, create a customer, and read it back in a separate process:

```sh
db="$(mktemp -d)/directory.sqlite"
./jingle check docs/examples/directory
./jingle db-init docs/examples/directory --database "$db"
./jingle eval docs/examples/directory /api/customers --database "$db" --method POST --body '{"name":"Ada","email":"ada@example.test"}'
./jingle eval docs/examples/directory /api/customers --database "$db"
```

- `POST` returns `201` with a generated `id` and `active: true`.
- `GET` returns `200` with the record inside `items`.
- Repeating the `POST` returns `409` (`storage_conflict`) because `email` is unique.
- To create an order, `POST` to `/api/orders` with `customerId` set to the returned UUID and an integer `quantity`.

Start the HTTPS server and web console against the same database with:

```sh
./jingle run docs/examples/directory --database "$db"
```

Without `--database`, Jingle uses `jingle.sqlite` inside the project directory. If startup reports schema drift, keep the existing file and test against a fresh path. See [persistent resources](reference.md#persistent-resources) for all field modifiers, generated routes, and error codes.

For a larger multi-resource app with seeded data, try [Fieldwork CRM](examples/crm/README.md).

## Call a Java method

Run the [numbers example](examples/numbers/) to call `Long.parseLong` and `Math.max`, including exhaustive failure handling:

```sh
./jingle eval docs/examples/numbers /api/whole_numbers/-7
./jingle eval docs/examples/numbers /api/whole_numbers/oops
```

- `/api/whole_numbers/-7` returns `200` with `{"value":0}`.
- `/api/whole_numbers/oops` takes the `InvalidInteger` failure arm and returns `400` with `{"error":"Invalid integer"}`.

See the [Java interop guide](java.md) for Maven Central dependencies and custom JARs. For low-level key-value persistence using the bundled `com.kerosenelabs.jingle.SQLite` class, see the [notes example](examples/sqlite/resources/notes/note.jgl) and [SQLite storage reference](reference.md#sqlite-storage).

## Serve the program locally

Start a local HTTPS server for the greeting example:

```sh
./jingle run docs/examples/greeting
```

Startup prints three things:

- The path to a freshly generated, one-day loopback certificate
- The HTTPS listener URL (defaults to `https://127.0.0.1:8443`)
- The built-in [web console](ui.md) URL (`/web`)

In another terminal, pass the printed certificate path to `curl`:

```sh
curl --cacert '/path/from/startup/localhost.pem' 'https://127.0.0.1:8443/api/greetings/Ada?visits=2'
```

Response:

```json
{"message":"Hello, Ada","visits":2}
```

Open `https://127.0.0.1:8443/web` in a browser to try the same endpoints through generated forms. Unprefixed paths like `/greetings/Ada` return `404`. Press `Ctrl+C` to stop, and restart after editing source files.

### Reading request logs

Every request logs one line to stderr with a generated `X-Request-Id`:

```text
2026-12-18T15:04:05.123Z INFO  request id=0f3c… method=GET route=/greetings/{name} status=200 duration_ms=0.214
```

- Use `curl -i` and search stderr for the `X-Request-Id` header when debugging a failure.
- Add `--log-format json` for structured JSON log lines.
- See the [server log reference](reference.md#server-log) for every event type and redacted field.

### Common local issues

| Problem | Fix |
| --- | --- |
| Port already in use | Pass `--port 0` to pick any available port. |
| `curl` says certificate is untrusted | Pass the current startup certificate with `--cacert` (each restart generates a new one). |
| Missing `jingle.jar` | Run `./mvnw clean verify`. |
| TLS startup fails | Confirm JDK 21 includes `bin/keytool` and loopback sockets are permitted. |

## Next steps

- Organize multi-file services and connect AI agents: [Resources and types](resources.md)
- Customize the browser console: [Web console guide](ui.md)
- Reuse JDK or Maven libraries: [Java interop](java.md)
- Trace dependencies and impact: [Static analysis](analysis.md)
- Set up live diagnostics in your editor: [Zed & IntelliJ setup](zed.md)
- Deploy for a team on a private network: [Shared HTTPS deployment](deployment.md)
