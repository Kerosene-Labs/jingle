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
end
```

Use the alias like any other function when the import declares no failures. For a fallible import, use `match` in the endpoint. The example binds `number` only in the success arm. A failure arm receives no Java exception or message.

Run `./jingle check fixtures/invalid/missing-java-case.jgl`. It exits 1 with JGL115 at the call on line 10. Restore the missing `on InvalidInteger` arm as shown in [number.jgl](examples/numbers/resources/numbers/number.jgl). Every case must return a response on every path.

## Install a Maven Central library

Use the [reverse project](examples/reverse/) to call Commons Lang. From the repository root, run the example in a subshell so the grant stays local.

```sh
(
    export PATH="$PWD:$PATH"
    cd docs/examples/reverse
    jingle install
    export JINGLE_JAVA_ALLOW='org.apache.commons.lang3.StringUtils.reverse(Text):Text'
    jingle check .
    jingle eval . /api/reversals/reverse/Ada
)
```

Expect one installed dependency, `OK .` and `{"status":200,"body":{"value":"adA"}}`. Without the grant, checking fails with JGL114. Review the library before granting its signature.

To add the same library to your own project, run the following in the directory containing `resources/`.

```sh
jingle install org.apache.commons:commons-lang3:3.17.0
```

This adds a direct dependency to [jingle.toml](examples/reverse/jingle.toml). Use the same command with another exact version to change it. Commit both the manifest and [jingle.lock](examples/reverse/jingle.lock). After cloning or moving the project, review both files and run `jingle install` in the new directory. The CLI uses Maven Central directly. No Maven executable or application POM is required.

Remove the import and its callers before running `jingle remove org.apache.commons:commons-lang3`. If another dependency still needs Commons Lang, it stays on the classpath. The installed count includes transitive JARs.

See the [dependency reference](reference.md#project-dependencies) for cache locations, supported versions and recovery. For a local adapter that calls an installed library, put the adapter JAR on `JINGLE_JAVA_CLASSPATH` and grant its entry points as below.

## Bring a library

[Names.java](examples/java-library/Names.java) is a small Java library. Its [Jingle caller](examples/java-library/resources/names/name.jgl) handles a lookup timeout and passes a typed list to an uppercase helper. Compile just the library. Jingle source stays interpreted.

```sh
mkdir -p cli/target/java-example
javac --release 21 -d cli/target/java-example docs/examples/java-library/Names.java
jar --create --file cli/target/names.jar -C cli/target/java-example .
(
    export JINGLE_JAVA_CLASSPATH="$PWD/cli/target/names.jar"
    export JINGLE_JAVA_ALLOW='example.Names.uppercase(List of Text):List of Text;example.Names.lookup(Text):Text!java.util.concurrent.TimeoutException'
    ./jingle check docs/examples/java-library
    ./jingle eval docs/examples/java-library /api/names/Ada
    ./jingle eval docs/examples/java-library /api/names/slow
)
```

Expect `{"names":["ADA","LIN"]}` with status 200 for Ada. The fixture throws a timeout for the literal name `slow`. The example maps it to `{"error":"Lookup timed out"}` with status 400, one of the currently supported response statuses. No network request is made.

Use the same settings when launching `run`, `lsp` or `mcp` for code that uses the library. Set them on the host process. Jingle does not read trust settings from project files. The subshell above keeps these permissions local to the example.

## Choose what to trust

Java libraries run in the service JVM with its permissions. They can access secrets, write to files, block a worker, start threads or change shared state. Only put reviewed, version-pinned artifacts and their trusted dependencies on the classpath. The host is responsible for verifying those artifacts. Grants limit the methods Jingle source may call directly. They do not sandbox library code. All source loaded by that process shares its grants, including projects opened by an editor or MCP server.

- The `./jingle` launcher appends `JINGLE_JAVA_CLASSPATH` to the packaged CLI classpath. Use absolute paths separated by colons on macOS or Linux. Avoid empty entries, wildcards and untrusted directories. Use the install command to download project dependencies. With direct Java invocation use `java -cp "cli/target/jingle.jar:$JINGLE_JAVA_CLASSPATH" com.kerosenelabs.jingle.Main` followed by the command and arguments.
- `JINGLE_JAVA_ALLOW` adds exact signatures separated by semicolons. Each grant is `package.Class.method(Type,Type):Result!package.Exception`. Use Jingle type spellings, no spaces around commas or separators, and one `!fully.qualified.Exception` per mapping in declaration order. Omit that suffix for methods with no declared failures. The Jingle alias and parameter names do not affect the grant.
- JGL114 means the import could not be authorized or linked. Check the spelling, overload, exception mappings, library version and host settings. Review the method before granting access.

See the [language reference](reference.md#java-imports-and-match) for built-in grants, type mappings, limits and failure handling.
