# Call Java from Jingle

Jingle can import `public static` methods from the JDK, Maven Central libraries, or local JARs. Method signatures are resolved and checked at load time; calls execute only when evaluating a request.

## Call a JDK method

Run the [numbers example](examples/numbers/resources/whole_numbers/whole_number.jgl) from the repository root:

```sh
./jingle check docs/examples/numbers
./jingle eval docs/examples/numbers /api/whole_numbers/-7
./jingle eval docs/examples/numbers /api/whole_numbers/oops
```

- `/api/whole_numbers/-7` calls `Long.parseLong` and `Math.max`, returning `200` with `{"value":0}`.
- `/api/whole_numbers/oops` triggers the `InvalidInteger` failure arm, returning `400` with `{"error":"Invalid integer"}`.

```jingle
import java "java.lang.Long.parseLong" as parseInteger
    accepts value as Text
    returns Number
    fails with InvalidInteger on "java.lang.NumberFormatException"
```

- **Infallible imports** (no `fails with` lines) are called like regular Jingle functions.
- **Fallible imports** must be handled directly with an exhaustive `match` inside an endpoint. Each failure arm runs without access to the Java exception message.
- **Sharing within a resource:** `import java` stays in the file that declares it; sibling files in the same resource bring the alias in with a regular [`import`](reference.md#imports) line (for example, `import parseInteger from "./lib/numbers"`).

Verify exhaustive checking by running:

```sh
./jingle check fixtures/invalid/missing-java-case.jgl
```

That exits `1` with `JGL115` because the `on InvalidInteger` arm is missing.

## Install a Maven Central library

The [reverse example](examples/reverse/) calls Apache Commons Lang. Run `jingle install` from inside the project directory:

```sh
cd docs/examples/reverse
../../../jingle install
../../../jingle check .
../../../jingle eval . /api/reversals/reverse/Ada
../../../jingle run .
```

Expect `OK .` and `{"status":200,"body":{"value":"adA"}}`.

To add a library to your own project:

```sh
jingle install org.apache.commons:commons-lang3:3.17.0
```

- This writes the pinned version to [`jingle.toml`](examples/reverse/jingle.toml) and locks the resolved classpath and SHA-256 hashes in [`jingle.lock`](examples/reverse/jingle.lock).
- Commit both files. After cloning or moving the project, run `jingle install` to restore the exact locked JARs—no Maven installation or `pom.xml` is needed.
- To remove a dependency, delete its imports and callers first, then run `jingle remove org.apache.commons:commons-lang3`. (Shared transitive JARs remain if another dependency still requires them.)

See the [dependencies reference](reference.md#project-dependencies) for cache locations, version rules, and recovery steps.

## Bring a local JAR

The [java-library example](examples/java-library/) compiles [`Names.java`](examples/java-library/Names.java) and calls it from [`name.jgl`](examples/java-library/resources/names/name.jgl):

```sh
./docs/examples/java-library/start.sh check
./docs/examples/java-library/start.sh eval /api/names/Ada
./docs/examples/java-library/start.sh eval /api/names/slow
./docs/examples/java-library/start.sh run
```

- `/api/names/Ada` returns `200` with `{"names":["ADA","LIN"]}`.
- `/api/names/slow` maps the timeout exception to `400` with `{"error":"Lookup timed out"}`.

For your own JARs, set `JINGLE_JAVA_CLASSPATH` to absolute colon-separated paths when launching `check`, `eval`, `run`, `lsp`, or `mcp`.

## Choose what to trust

**Running a Jingle project runs its Java calls with your process permissions.** Imported Java code can read files, access environment secrets, block workers, spawn threads, or mutate global state.

- Only place reviewed, version-pinned artifacts on the classpath.
- Review third-party `.jgl` projects before running `eval` or `run`.
- Static commands (`check`, `inspect`, `analyze`, `lsp`, `mcp`) resolve method signatures without calling them or initializing their classes.
- On macOS/Linux, `./jingle` appends `JINGLE_JAVA_CLASSPATH` to the CLI classpath. With direct Java execution, use:
  ```sh
  java -cp "cli/target/jingle.jar:$JINGLE_JAVA_CLASSPATH" com.kerosenelabs.jingle.Main <command> [args]
  ```
- **`JGL114`** means the declared Java import could not be linked. Double-check class/method spelling, exact parameter/return types, exception mappings, library version, and classpath.

See the [Java imports reference](reference.md#java-imports-and-match) for exact type mappings, limits, and failure behavior.
