# Run your first endpoint

Use a full JDK 21 including `keytool`. In this checkout, `./jingle` starts the locally built interpreter. If the launcher is on your PATH you can type `jingle` from any directory. On Windows the corresponding commands use `.\mvnw.cmd` and `java -jar cli/target/jingle.jar`.

## Build once

Start in the repository root. On macOS, select Java 21 with `export JAVA_HOME=$(/usr/libexec/java_home -v 21)` if needed. Check the Java version in `./mvnw -v`. Follow [the Arg and Kindling setup](dependencies.md) for the first build. Once the dependencies are cached, the usual build is

```sh
./mvnw clean verify
./jingle --version
```

The version command prints `jingle` and the version of the installed runtime. Maven builds and tests the Java runtime. When you change a `.jgl` file, rerun the command that reads it. There is no build step for your file.

Run `./jingle` or `./jingle --help`. Both print **Jingle — Write less. Get some REST.** followed by the commands registered with Arg.

## Create a project

A Jingle service is a directory. Choose an unused name.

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

`new` copies the [catalog](examples/catalog/) from the JAR and refuses to overwrite an existing directory. Each directory under `resources/` holds one resource. The report file starts with `import` lines for the helper and the type it uses from other files. At runtime Jingle mounts every endpoint under `/api`. `eval` runs one request in memory without opening a port.

Change `"Report for "` in `store/resources/reports/lib/labels.jgl` and repeat the first `eval`. Run `jingle add resource Customer` inside the directory to [add a resource](resources.md).

### Name your app

Put a `jingle.toml` beside `resources/` to choose the name people see in the [web console](ui.md). Each [example project](examples/) has one, such as the [store](examples/store/jingle.toml).

```toml
name = "Corner store"
```

Without it, the console uses the directory name. `jingle new` leaves it out, so a new project starts with the name of its directory.

## Accept and check inputs

The [greeting resource](examples/greeting/resources/greetings/greeting.jgl) declares two required inputs. `name` comes from the path, `visits` from the query. `let` names the greeting and `as Text` declares its type. `if` selects the response.

```sh
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=2'
./jingle eval docs/examples/greeting '/api/greetings/Ada?visits=0'
```

```text
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
{"status":400,"body":{"error":"Visits must be positive"}}
```

Try omitting `?visits=2`. The runtime reports `missing_input` for `visits` before entering your code. Quote request targets to keep the shell from interpreting `?` or `&`.

## Build an array with a loop

The [people example](examples/people/resources/people/person.jgl) passes two names to a function that returns a `List of Text`. Declare the type before `be` for both lists and scalars. The source list already declares the type of `name`.

```jingle
let greetings as List of Text be []
for each name in names
    let greeting as Text be "Hello, " + name
    add greeting to greetings
```

After the loop, the function returns `greetings`. The endpoint uses a second loop to put each greeting in a JSON object.

```sh
./jingle eval docs/examples/people '/api/people?empty=false'
./jingle eval docs/examples/people '/api/people?empty=true'
```

The first response has status 200 and a body of `{"items":[{"message":"Hello, Ada"},{"message":"Hello, Lin"}]}`. The second has the same status and an empty array in `items`.

Run `./jingle check fixtures/invalid/mixed-array.jgl` to see JGL109 at `42`. Replace it with another quoted name to keep the element type consistent. See [arrays and loops](reference.md#arrays-and-loops) for empty lists and limits.

## Call a Java method

Run `./jingle eval docs/examples/numbers /api/numbers/-7` to parse a number and clamp it to zero. Try `/api/numbers/oops` to take the failure arm. [Use your own JAR](java.md#bring-a-library) to return a typed list from Java.

## Check one file

`run`, `eval`, `inspect` and `analyze` take a project directory. `check` also accepts a single `.jgl` file.

```sh
./jingle check docs/examples/catalog/resources/reports/report.jgl
```

A file inside a project is checked together with that project, because its imports point at the project's other files. An error in another file therefore fails the check too. A file outside a project is checked alone, so it can't import anything. See [imports](reference.md#imports).

Use `jingle check --json .` inside a project to locate a misplaced source or a response that disagrees with its declared type. If you have an older `src/routes/` project, [migrate its routes and helpers](reference.md#resource-projects) first.

## Fix a source error

```sh
./jingle check fixtures/invalid/unknown-name.jgl
```

```text
fixtures/invalid/unknown-name.jgl:4:22 [JGL108] Unknown name 'nmae'. Did you mean 'name'?
```

Exit code 1 means the program failed checking. In a copy of [the fixture](../fixtures/invalid/unknown-name.jgl), change `nmae` to `name` on line 4. The same check now passes. See the [reference](reference.md#diagnostics) for structured output.

## Send write requests

The [write example](examples/store/resources/items/item.jgl) declares `POST`, `PUT`, `PATCH` and `DELETE` endpoints on `/items` (mounted at `/api/items`). Check it, then evaluate each request in memory:

```sh
./jingle check docs/examples/store
./jingle eval docs/examples/store /api/items --method POST --body '{"title":"Desk","quantity":3}'
./jingle eval docs/examples/store /api/items/7 --method PATCH --body '{"active":true}'
./jingle eval docs/examples/store /api/items/7 --method DELETE
./jingle eval docs/examples/store /api/items/7
```

The first request returns 201 with the object, the second returns 200, and the third returns 204 with an empty body. The last request uses GET, which the path does not declare, so it returns 405 with `method_not_allowed`. Quote the JSON so the shell passes it unchanged. Try a body with `"quantity":"3"` to see `invalid_input` for `quantity`. Over HTTPS, `run` serves the same routes; send `Content-Type: application/json` with each body.

## Serve the program locally

```sh
./jingle run docs/examples/greeting
```

Startup prints the path to a temporary certificate, the loopback URL on `127.0.0.1` and the built-in [web console](ui.md) URL (`/web`). In another terminal, replace the example path below with the path after `Certificate:`. Use the URL the server printed if you changed the port.

```sh
curl --cacert '/path/from/startup/localhost.pem' 'https://127.0.0.1:8443/api/greetings/Ada?visits=2'
```

The HTTP body is `{"message":"Hello, Ada","visits":2}`. Requests to unprefixed paths such as `/greetings/Ada?visits=2` return 404. Open `https://127.0.0.1:8443/web` in a browser to use the same endpoints through forms. The status travels in the HTTP response. `eval` includes both in its terminal output. Press Ctrl+C to stop. Restart after editing the source or when the one-day certificate expires. Each launch creates a new certificate. Your system trust store is unchanged.

The server logs each request to stderr.

```text
2026-12-18T15:04:05.123Z INFO  request id=0f3c… method=GET route=/greetings/{name} status=200 duration_ms=0.214
```

To investigate a failure, repeat the request with `curl -i` and search the log for the `X-Request-Id` value. Try `/api/greetings/Ada?visits=` for a 400 with `code=invalid_input field=visits`. Add `--log-format json` for one JSON object per line. The [server log reference](reference.md#server-log) lists every event and what is left out.

If `curl` reports an untrusted certificate, the log shows `connection_failed` with `phase=handshake`. Pass the current certificate path with `--cacert`.

If the address is in use, run `./jingle run docs/examples/greeting --port 0` for an available port. If the JAR is missing, rerun `./mvnw clean verify`. If TLS startup fails, check the selected JDK for `bin/keytool` and ensure loopback sockets are allowed.

This is a public, local development service. Keep it on loopback and use sample data. [Trace a change](analysis.md) in the terminal or use [Zed](zed.md) for live diagnostics and navigation.
