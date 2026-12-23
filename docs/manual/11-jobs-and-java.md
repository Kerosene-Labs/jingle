# Chapter 11 — Background jobs, Java and dependencies

[Contents](README.md) · [Previous: Web console](10-web-console.md) · [Next: Tooling](12-tooling.md)

Jingle does not need to become a general-purpose Java replacement. It specifies service behavior and provides an explicit boundary for code running in a mature Java ecosystem.

## 11.1 Scheduled work

Inspect the [Ticket resource](../examples/crm/resources/ops/tickets/ticket.jgl). Its local zero-argument function `heartbeat` returns a status string, and its schedule is:

```jingle
every day at "08:00"
    run heartbeat
```

This declaration lives inside the resource. It is independent of the HTTP endpoint that also calls heartbeat. The daily time is UTC, not the developer's local time. Intervals such as `every 15 minutes` and `every hour`, and five-field cron declarations such as `schedule "*/5 * * * *"`, are supported. Each targets a zero-argument function in the same resource.

The runtime runs jobs during `jingle run`, on daemon virtual threads with overlap protection per scheduled job. If a job is still running, a concurrent trigger of that job is skipped. Failures are isolated and logged as `job_failed`. Watch reloads restart the scheduler. Running `check` or `eval` does not run the scheduler.

These are process-local triggers, not durable distributed workflows. A scheduled action might not run when the server is down; multiple server processes can execute the same action independently. External effects should be idempotent where possible, and critical work needs a deliberate recovery and monitoring strategy. The example heartbeat returns a string; it is not a complete ticket SLA system.

## 11.2 Explicit Java interop

Read the [Numbers example](../examples/numbers/) and the [Java guide](../java.md). The example binds the JDK's Long parser, giving it a Jingle name and an explicit typed contract. The contract names the Java exception expected from invalid input. The calling endpoint handles both the success and failure cases with `match`.

A binding is a declaration, not a Java snippet embedded in a Jingle string. A Java boundary includes:

- A fully qualified Java class and static method name.
- A local alias and declared ordered, typed parameters.
- An explicit return type.
- Named failure cases and Java exception class mappings where appropriate.

Jingle resolves exact public static methods. Number maps to Java `long`, Boolean to `boolean`, Text to String, and special string-based types to their documented String representation. Supported typed lists use the documented Java boundary mappings. Do not expect arbitrary Java objects, overload coercion, array conversion, instance methods or unconstrained generics to work. A Java Optional or Result is not automatically a Jingle Optional or Result.

A mapped checked failure becomes a handled Jingle result; unexpected exceptions surface as sanitized runtime failures, not arbitrary Java exception text in public responses. Use narrow mappings and test all declared failure cases. Java effects may not be hidden in shared initializers, directly or through calls.

## 11.3 A reviewable wrapper

For business logic that genuinely needs Java, prefer small, meaningful public static functions with clear parameters and return values. A reviewer should still be able to predict the purpose of a binding from its name, contract and call site. A name such as `validateMembership` is more informative than `invoke`.

This boundary is **not a Java sandbox**. Imported Java code can execute with the privileges of the Jingle JVM process and do work that Jingle's own type and effect system cannot completely describe. Dependencies, local JARs and wrapper implementations must be trusted and reviewed. Returning Text is not proof that a method is pure.

## 11.4 Reproducible dependencies

The [Reverse example](../examples/reverse/) demonstrates project-level Maven dependency resolution. A Jingle application does not need its own POM for this workflow. `jingle.toml` declares dependencies and `jingle.lock` records the resolved artifact hashes.

Experiment in a copy:

```sh
project="$(mktemp -d)/reverse"
cp -R docs/examples/reverse "$project"
launcher="$PWD/jingle"
(cd "$project" && "$launcher" install org.apache.commons:commons-lang3:3.17.0)
./jingle check "$project"
```

The install command operates in the current project directory; it does not take a project path as a positional argument. Commit manifest and lock together when deliberately changing a dependency. Never edit hashes as a way to make unexpected binaries appear trusted. Test changed behavior and review transitive dependencies before promotion.

Local JARs can be provided through `JINGLE_JAVA_CLASSPATH`, using absolute classpath entries. The [Java library example](../examples/java-library/) explains compiling such a library. These external binaries need their own provenance and reproducibility controls. Jingle's low-level [SQLite example](../examples/sqlite/) is distinct from generated persistent resources.

## 11.5 Lab: identify the opaque boundary

1. Trace the Java binding in Numbers to each branch of its calling endpoint.
2. Evaluate a valid integer, an invalid string, and an out-of-range integer using the route and input described by the example.
3. Explain which failures come from input decoding and which are mapped Java failures.
4. In the copied Ticket project, change the interval to a short development interval and observe the runtime logs. Do not change a deployed schedule.
5. For each external dependency, write down its purpose, owner, pin and potentially privileged behavior.

**Checkpoint:** why is a Java binding explicit but not automatically safe? Why can a local scheduler not guarantee an exactly-once financial transaction?

See the [Java guide](../java.md), [reference](../reference.md) and [dependency setup](../dependencies.md).
