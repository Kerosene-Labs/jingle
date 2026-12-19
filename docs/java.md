# Call Java from Jingle

Use a public static method to reuse a trusted library. Jingle resolves the exact signature when it loads the service. It calls the method only while evaluating a request.

## Try a JDK method

After the [Java 21 build](getting-started.md#build-once), run the [numbers service](examples/numbers/resources/numbers/number.jgl) from the repository root.

```sh
./jingle check docs/examples/numbers
./jingle eval docs/examples/numbers /api/numbers/-7
./jingle eval docs/examples/numbers /api/numbers/oops
```

The first request calls `Long.parseLong` and then `Math.max`. It returns status 200 and `{"value":0}`. The second takes the declared `InvalidInteger` arm and returns status 400 and `{"error":"Invalid integer"}`.

```jingle
import java "java.lang.Long.parseLong" as parseInteger
    accepts value as Text
    returns Integer
    fails with InvalidInteger on "java.lang.NumberFormatException"
```

Use the alias like any other function when the import declares no failures. For a fallible import, use `match` in the endpoint. The example binds `number` only in the success arm. A failure arm receives no Java exception or message. `import java` is its own declaration, so it stays in the file that declares it. Other files in the same resource bring the alias in with a normal [import line](reference.md#imports), such as `import parseInteger from "./lib/numbers"`.

Run `./jingle check fixtures/invalid/missing-java-case.jgl`. It exits 1 with JGL115 at the call on line 9. Restore the missing `on InvalidInteger` arm as shown in [number.jgl](examples/numbers/resources/numbers/number.jgl). Every case must return a response on every path.

## Install a Maven Central library

Use the [reverse project](examples/reverse/) to call Commons Lang. `jingle install` works on the current directory, so start there.

```sh
cd docs/examples/reverse
../../../jingle install
../../../jingle check .
../../../jingle eval . /api/reversals/reverse/Ada
../../../jingle run .
```

Expect one installed dependency, `OK .` and `{"status":200,"body":{"value":"adA"}}`. The last command serves the [web console](ui.md). Checking fails until the dependency is installed. Return to the repository root for the other examples.

To add the same library to your own project, run the following in the directory containing `resources/`.

```sh
jingle install org.apache.commons:commons-lang3:3.17.0
```

This adds a direct dependency to [jingle.toml](examples/reverse/jingle.toml). Use the same command with another exact version to change it. Commit both the manifest and [jingle.lock](examples/reverse/jingle.lock). After cloning or moving the project, review both files and run `jingle install` in the new directory. The CLI uses Maven Central directly. No Maven executable or application POM is required.

Remove the import and its callers before running `jingle remove org.apache.commons:commons-lang3`. If another dependency still needs Commons Lang, it stays on the classpath. The installed count includes transitive JARs.

See the [dependency reference](reference.md#project-dependencies) for cache locations, supported versions and recovery. For a local adapter that calls an installed library, put the adapter JAR on `JINGLE_JAVA_CLASSPATH` as below.

## Bring a library

[Names.java](examples/java-library/Names.java) is a small Java library. Its [Jingle caller](examples/java-library/resources/names/name.jgl) handles a lookup timeout and passes a typed list to an uppercase helper. Its [start script](examples/java-library/start.sh) compiles just the library and puts it on the classpath. Jingle source stays interpreted.

```sh
./docs/examples/java-library/start.sh check
./docs/examples/java-library/start.sh eval /api/names/Ada
./docs/examples/java-library/start.sh eval /api/names/slow
./docs/examples/java-library/start.sh run
```

Expect `{"names":["ADA","LIN"]}` with status 200 for Ada. The fixture throws a timeout for the literal name `slow`. The example maps it to `{"error":"Lookup timed out"}` with status 400, one of the currently supported response statuses. No network request is made.

To use your own library, compile it and set `JINGLE_JAVA_CLASSPATH` as the script does. Use the same setting when launching `run`, `lsp` or `mcp` for code that uses the library.

## Choose what to trust

Java libraries run in the service JVM with its permissions. They can access secrets, write to files, block a worker, start threads or change shared state. Only put reviewed, version-pinned artifacts and their trusted dependencies on the classpath. The host is responsible for verifying those artifacts.

An `import java` line is all a project needs to call a public static method of the JDK or of any class on the classpath. **Running a project runs its Java calls with your permissions**, so review a project from someone else before you use `run` or `eval`. `check`, `inspect`, `analyze`, `lsp` and `mcp` resolve the methods without calling them or initializing their classes.

- The `./jingle` launcher appends `JINGLE_JAVA_CLASSPATH` to the packaged CLI classpath. Use absolute paths separated by colons on macOS or Linux. Avoid empty entries, wildcards and untrusted directories. Use the install command to download project dependencies. With direct Java invocation use `java -cp "cli/target/jingle.jar:$JINGLE_JAVA_CLASSPATH" com.kerosenelabs.jingle.Main` followed by the command and arguments.
- JGL114 means the import could not be linked. Check the spelling, overload, exception mappings, library version and classpath.

See the [language reference](reference.md#java-imports-and-match) for type mappings, limits and failure handling.
