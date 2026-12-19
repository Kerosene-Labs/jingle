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
./jingle eval docs/examples/health.jgl /health
```

```text
OK docs/examples/health.jgl
{"status":200,"body":{"ready":true}}
```

## Write a service

Choose an unused filename. `new` copies [greeting.jgl](examples/greeting.jgl) from the JAR and refuses to overwrite files. The program includes `/health` and a second endpoint with two required inputs. `name` comes from the path, `visits` from the query. `let` names the greeting. `if` selects the response.

```sh
./jingle new hello.jgl
./jingle check hello.jgl
./jingle eval hello.jgl '/hello/Ada?visits=2'
./jingle eval hello.jgl '/hello/Ada?visits=0'
```

```text
Created hello.jgl
OK hello.jgl
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
{"status":400,"body":{"error":"Visits must be positive"}}
```

Change `"Hello, "` in your copy and repeat the first `eval`. Try omitting `?visits=2`. The runtime reports `missing_input` for `visits` before entering your code. Quote request targets to keep the shell from interpreting `?` or `&`.

## Organize a service by resource

Use the [resource walkthrough](resources.md) for a directory per resource, private helpers, reusable response types and read-only agent inspection. Start in an empty folder with `jingle add resource Customer`. The following section describes the alternative shared source layout.

## Work with multiple files

From the checkout, choose an unused directory name. The project starter creates the same service with separate route and helper files.

```sh
./jingle new --project hello
./jingle check hello
./jingle eval hello '/hello/Ada?visits=2'
./jingle eval hello /health
```

```text
Created hello
OK hello
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
{"status":200,"body":{"ready":true}}
```

- [src/routes/greeting.jgl](examples/directory/src/routes/greeting.jgl) calls `positive(visits)` and `greet(name)`.
- [src/routes/health.jgl](examples/directory/src/routes/health.jgl) serves `/health` independently.
- [src/shared.jgl](examples/directory/src/shared.jgl) defines both functions and the shared `prefix` value. Change `"Hello, "` here and repeat the request. The new value is available on the next invocation.

Run `./jingle run hello` to serve both routes. With `jingle` on PATH, you can also run `jingle check .` or `jingle run .` inside the project. Restart the server after edits.

If you check just `hello/src/routes/greeting.jgl`, you should see JGL108 for `positive` at line 5. Pass the project directory so Jingle sees [all shared definitions](reference.md#projects-and-shared-declarations). Use `./jingle check --json hello` for the file, line and column of a project error. A conflicting route also names the original declaration.

## Fix a source error

```sh
./jingle check fixtures/invalid/unknown-name.jgl
```

```text
fixtures/invalid/unknown-name.jgl:4:22 [JGL108] Unknown name 'nmae'.
```

Exit code 1 means the program failed checking. In a copy of [the fixture](../fixtures/invalid/unknown-name.jgl), change `nmae` to `name` on line 4. The same check now passes. See the [reference](reference.md#diagnostics) for structured output.

## Serve the program locally

```sh
./jingle run docs/examples/greeting.jgl
```

Startup prints the path to a temporary certificate and a URL on `127.0.0.1`. In another terminal, replace the example path below with the path after `Certificate:`. Use the URL the server printed if you changed the port.

```sh
curl --cacert '/path/from/startup/localhost.pem' 'https://127.0.0.1:8443/hello/Ada?visits=2'
```

The HTTP body is `{"message":"Hello, Ada","visits":2}`. The status travels in the HTTP response. `eval` includes both in its terminal output. Press Ctrl+C to stop. Restart after editing the source or when the one-day certificate expires. Each launch creates a new certificate. Your system trust store is unchanged.

If the address is in use, run `./jingle run docs/examples/greeting.jgl --port 0` for an available port. If the JAR is missing, rerun `./mvnw clean verify`. If TLS startup fails, check the selected JDK for `bin/keytool` and ensure loopback sockets are allowed.

This is a public, local development service. Keep it on loopback and use sample data. For syntax highlighting, follow the [Zed guide](zed.md).
