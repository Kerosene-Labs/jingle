# Jingle

**Write less. Get some REST.**

Jingle is an interpreted language for writing small REST services. It checks a single `.jgl` file or a whole project once, then evaluates the selected endpoint for each request. You can try a request in the terminal or serve the same program over HTTPS with [Kindling](docs/kindling.md).

**v0.1.0** supports public GET endpoints, typed path and query inputs, immutable local values, conditions and JSON responses. The CLI uses [Arg](https://github.com/Kerosene-Labs/arg) for command and option parsing. The built-in `jingle lsp` provides light syntax highlighting in [Zed](docs/zed.md).

## Try a request

Use a full JDK 21. For the first build, [resolve Arg 0.2.0 and Kindling 0.5.1](docs/dependencies.md) via GitHub Packages or their public source tags. Then run these commands from the repository root.

```sh
./mvnw clean verify
./jingle check docs/examples/greeting.jgl
./jingle eval docs/examples/greeting.jgl '/hello/Ada?visits=2'
```

```json
{"status":200,"body":{"message":"Hello, Ada","visits":2}}
```

Try `visits=0` to take the error branch. Use `./jingle run docs/examples/greeting.jgl` for loopback HTTPS. The server is for local development. See the [walkthrough](docs/getting-started.md) for certificate verification and a new file of your own.

## Split a service across files

```sh
./jingle new --project hello
./jingle check hello
./jingle eval hello '/hello/Ada?visits=2'
./jingle run hello
```

The [project starter](docs/examples/directory/src/) puts each route in its own file and shares typed functions and immutable values across them. [Learn how project loading works](docs/getting-started.md#work-with-multiple-files).

## Project layout

Open [pom.xml](pom.xml) as a Maven project. The wrapper pins Maven 3.10.0. Maven builds the Java runtime into one executable JAR at `cli/target/jingle.jar`. Run `java -jar cli/target/jingle.jar --help` for the command list. Changes to Jingle source take effect on the next invocation.

| Directory | Purpose |
| --- | --- |
| [interpreter](interpreter/) | Lexer, checked syntax tree, request binding and evaluation. Build independently with `./mvnw -pl interpreter -am clean verify`. |
| [cli](cli/) | Arg commands, Kindling adapter, local TLS and language server in Java. Includes tests that launch the packaged JAR. |
| [editors/zed](editors/zed/) | Zed language registration and a small Rust launcher for `jingle lsp`. |
| [docs/examples](docs/examples/) | Runnable programs used by the tests and starter command. |

[Documentation](docs/README.md) · [Language reference](docs/reference.md) · [Implementation board](docs/implementation.md) · [v1 proposal](docs/v1.md)
