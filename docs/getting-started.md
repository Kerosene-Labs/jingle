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

## Make one request without a server

Open [health.jgl](examples/health.jgl). It gives the path, explicitly allows public access and returns a JSON object with a boolean field.

```sh
./jingle check docs/examples/health.jgl
./jingle eval docs/examples/health.jgl /api/health
```

```text
OK docs/examples/health.jgl
{"status":200,"body":{"ready":true}}
```

## Write a service

Choose an unused filename. `new` copies [greeting.jgl](examples/greeting.jgl) from the JAR and refuses to overwrite files. The program declares `/health` and a second endpoint with two required inputs. At runtime Jingle mounts every JSON endpoint under `/api`. `name` comes from the path, `visits` from the query. `let` names the greeting and `as Text` declares its type. `if` selects the response.

```sh
./jingle new hello.jgl
./jingle check hello.jgl
./jingle eval hello.jgl '/api/hello/Ada?visits=2'
./jingle eval hello.jgl '/api/hello/Ada?visits=0'
```

```text
Created hello.jgl
OK hello.jgl
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
{"status":400,"body":{"error":"Visits must be positive"}}
```

Change `"Hello, "` in your copy and repeat the first `eval`. Try omitting `?visits=2`. The runtime reports `missing_input` for `visits` before entering your code. Quote request targets to keep the shell from interpreting `?` or `&`.

## Build an array with a loop

The [people example](examples/arrays.jgl) passes two names to a function that returns a `List of Text`. Declare the type before `be` for both lists and scalars. The source list already declares the type of `name`.

```jingle
let greetings as List of Text be []
for each name in names
    let greeting as Text be "Hello, " + name
    add greeting to greetings
end
```

After `end`, the function returns `greetings`. The endpoint uses a second loop to put each greeting in a JSON object.

```sh
./jingle eval docs/examples/arrays.jgl '/api/people?empty=false'
./jingle eval docs/examples/arrays.jgl '/api/people?empty=true'
```

The first response has status 200 and a body of `{"items":[{"message":"Hello, Ada"},{"message":"Hello, Lin"}]}`. The second has the same status and an empty array in `items`.

Run `./jingle check fixtures/invalid/mixed-array.jgl` to see JGL109 at `42`. Replace it with another quoted name to keep the element type consistent. See [arrays and loops](reference.md#arrays-and-loops) for empty lists and limits.

## Call a Java method

Run `./jingle eval docs/examples/java.jgl /api/numbers/-7` to parse a number and clamp it to zero. Try `/api/numbers/oops` to take the failure arm. [Use your own JAR](java.md#bring-a-library) to return a typed list from Java.

## Organize a service by resource

Start with `jingle add resource Customer` in an empty directory for a single resource, or create the [catalog](resources.md) below for a working example with two resources and typed responses.

## Work with multiple files

From the checkout, choose an unused directory name.

```sh
./jingle new --project store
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

If you have an older `src/routes/` project, [migrate its routes and helpers](reference.md#resource-projects) before checking the directory.

Run `./jingle run store` to serve both routes. With `jingle` on PATH, run `jingle check .` inside the project. Use `jingle check --json .` to locate a misplaced source or a response that disagrees with its declared type. Restart the server after edits.

## Fix a source error

```sh
./jingle check fixtures/invalid/unknown-name.jgl
```

```text
fixtures/invalid/unknown-name.jgl:4:22 [JGL108] Unknown name 'nmae'. Did you mean 'name'?
```

Exit code 1 means the program failed checking. In a copy of [the fixture](../fixtures/invalid/unknown-name.jgl), change `nmae` to `name` on line 4. The same check now passes. See the [reference](reference.md#diagnostics) for structured output.

## Send write requests

The [write example](examples/writes.jgl) declares `POST`, `PUT`, `PATCH` and `DELETE` endpoints on `/items` (mounted at `/api/items`). Check it, then evaluate each request in memory:

```sh
./jingle check docs/examples/writes.jgl
./jingle eval docs/examples/writes.jgl /api/items --method POST --body '{"title":"Desk","quantity":3}'
./jingle eval docs/examples/writes.jgl /api/items/7 --method PATCH --body '{"active":true}'
./jingle eval docs/examples/writes.jgl /api/items/7 --method DELETE
./jingle eval docs/examples/writes.jgl /api/items/7
```

The first request returns 201 with the object, the second returns 200, and the third returns 204 with an empty body. The last request uses GET, which the path does not declare, so it returns 405 with `method_not_allowed`. Quote the JSON so the shell passes it unchanged. Try a body with `"quantity":"3"` to see `invalid_input` for `quantity`. Over HTTPS, `run` serves the same routes; send `Content-Type: application/json` with each body.

## Serve the program locally

```sh
./jingle run docs/examples/greeting.jgl
```

Startup prints the path to a temporary certificate, the loopback URL on `127.0.0.1` and the built-in [web UI](ui.md) URL (`/web`). In another terminal, replace the example path below with the path after `Certificate:`. Use the URL the server printed if you changed the port.

```sh
curl --cacert '/path/from/startup/localhost.pem' 'https://127.0.0.1:8443/api/hello/Ada?visits=2'
```

The HTTP body is `{"message":"Hello, Ada","visits":2}`. Requests to unprefixed paths such as `/hello/Ada?visits=2` return 404. Open `https://127.0.0.1:8443/web` (or `/`) in a browser to explore and test routes interactively. The status travels in the HTTP response. `eval` includes both in its terminal output. Press Ctrl+C to stop. Restart after editing the source or when the one-day certificate expires. Each launch creates a new certificate. Your system trust store is unchanged.

The server logs each request to stderr.

```text
2026-12-18T15:04:05.123Z INFO  request id=0f3c… method=GET route=/hello/{name} status=200 duration_ms=0.214
```

To investigate a failure, repeat the request with `curl -i` and search the log for the `X-Request-Id` value. Try `/api/hello/Ada?visits=` for a 400 with `code=invalid_input field=visits`. Add `--log-format json` for one JSON object per line. The [server log reference](reference.md#server-log) lists every event and what is left out.

If `curl` reports an untrusted certificate, the log shows `connection_failed` with `phase=handshake`. Pass the current certificate path with `--cacert`.

If the address is in use, run `./jingle run docs/examples/greeting.jgl --port 0` for an available port. If the JAR is missing, rerun `./mvnw clean verify`. If TLS startup fails, check the selected JDK for `bin/keytool` and ensure loopback sockets are allowed.

This is a public, local development service. Keep it on loopback and use sample data. [Trace a change](analysis.md) in the terminal or use [Zed](zed.md) for live diagnostics and navigation.
