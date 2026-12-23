# Chapter 2 — Installing Jingle and creating a project

[Contents](README.md) · [Previous](01-foundations.md) · [Next](03-project-structure.md)

## Learning objectives

Prepare the Java 21 toolchain, build the runtime, scaffold your first application, evaluate a request, and access a generated HTTPS console.

## 2.1 Build the runtime once

You need a full **JDK 21**, including `keytool`, Git and network access to retrieve build dependencies. The repository includes a Maven wrapper, so a separately installed Maven is not required. Check the selected Java version:

```sh
java -version
./mvnw -v
```

The Jingle build depends on pinned releases of Kerosene Labs' Arg (CLI) and Kindling (HTTP transport). Choose one first-time setup in [Build & Maven Dependencies](../dependencies.md#first-time-setup-choose-one). The public-tag option builds those two dependencies in a temporary directory; the GitHub Packages option requires read access to packages. Follow the pins there, rather than using arbitrary latest versions.

After dependencies are available, run:

```sh
./mvnw clean verify
./jingle --version
./jingle --help
```

The CLI is packaged at `cli/target/jingle.jar`. The wrapper launches that JAR. If you are using Windows, run the Maven wrapper as `mvnw.cmd` and invoke `java --enable-native-access=ALL-UNNAMED -jar cli/target/jingle.jar` instead of the Unix launcher.

**Distinguish two workflows:** Maven builds the Java implementation of Jingle; the Jingle CLI loads and checks application source directly. You should not run a Maven build each time you edit a `.jgl` file.

## 2.2 Scaffold and inspect a project

Run the following from the repository root:

```sh
work=$(mktemp -d)
./jingle new "$work/my-catalog"
./jingle check "$work/my-catalog"
./jingle inspect "$work/my-catalog"
```

This creates the same starter layout as the [catalog example](../examples/catalog/). `new` refuses to overwrite an existing target. Inspect the resulting tree, open the resource files, and find the shared type and private helper. Do not edit the canonical example files in the repository while learning.

The `check` command validates Java bindings, declarations and application contracts without executing handlers. `inspect` prints a structured inventory of resources, mounted routes and types. The next chapter explains the files themselves.

## 2.3 Evaluate an HTTP request without a server

```sh
./jingle eval "$work/my-catalog" /api/health
./jingle eval "$work/my-catalog" /api/reports/Ada
```

Expected results:

```json
{"status":200,"body":{"ready":true}}
{"status":200,"body":{"label":"Report for Ada"}}
```

These are two separate results, one from each invocation. `eval` executes one request in the current process without a listening socket. Notice that it reports HTTP status in JSON; a returned 400 or 500 is not necessarily a failed CLI invocation. When scripting, inspect both the command's exit code and the returned status.

Edit the copied `resources/reports/lib/labels.jgl` by hand. Change only the text prefix in the function return expression, check the project, and evaluate the report again. There is no generated output file to rebuild.

## 2.4 Serve over local HTTPS

```sh
./jingle run "$work/my-catalog" --port 0
```

The default bind address is loopback; port 0 selects an available port. The runtime prints its HTTPS URL, web console URL, and local certificate path. In a second terminal, set the values from your own output:

```sh
base='https://127.0.0.1:REPLACE_PORT'
cert='/replace/with/printed/certificate.pem'
curl --cacert "$cert" "$base/api/reports/Ada"
```

Unlike `eval`, the HTTP body contains the response object directly. Open the printed web console URL in a browser and use the report form. Trust the specific local certificate using your normal system/browser workflow; do not make disabling certificate checks a habit.

Press Ctrl+C to stop the server. You can run `./jingle run "$work/my-catalog" --port 0 --watch` to reload valid Jingle source changes without rebuilding the JAR. Invalid edits do not become the active program; read the reload diagnostics before proceeding.

## 2.5 Practice diagnosing a mistake

Try one deliberately invalid fixture from the repository:

```sh
./jingle check fixtures/invalid/unknown-name.jgl
./jingle check --json fixtures/invalid/unknown-name.jgl
```

The diagnostic is `JGL108` and the exit code is 1. A successful check exits 0; usage, startup and tooling errors generally exit 2. Chapter 13 develops a systematic diagnostic workflow.

| Symptom | First check |
| --- | --- |
| Launcher cannot find the JAR | Was the runtime built? |
| Maven rejects the release level | Are Maven and Java using JDK 21? |
| Missing framework artifacts | Did you follow pinned dependency setup? |
| Invalid local cert after restarting | Use the newly printed certificate. |
| A route gives 404 | Check the mounted path from `inspect`; do not forget `/api`. |

**Checkpoint:** From memory, create a scratch project, find its report helper, change the prefix and demonstrate the resulting JSON response.
