# Jingle language reference

A program is a [resource project](#resource-projects) of UTF-8 source files with at least one endpoint. See the [greeting project](examples/greeting/) and the [language grammar](../spec/v0.ebnf). Use the [feature backlog](features.md) to follow proposed additions.

## Projects and shared declarations

Pass a project directory to `run`, `eval`, `inspect` and `analyze`. It requires a real `resources/` directory with at least one resource. MCP uses the same project checks. A missing layout produces JGL202, even when an endpoint could be parsed somewhere in the tree.

`check` also accepts one `.jgl` file. A file inside a project is checked together with the whole project. Any other file is checked alone, as a resource definition or as top-level endpoints. Top-level endpoints can be checked but not run. Move them into a resource to serve them.

Within one resource, references can point forward, including across files. A file still needs an [import](#imports) for each name it takes from another file. Jingle checks all declarations before serving requests, including unused helpers. Duplicate names, circular dependencies, recursion and overlapping routes fail checking. The primary diagnostic names the offending file and uses positions local to that file.

A top-level `let` is immutable. Checking bounds initializer expansion using text lengths, collection sizes and call counts. The interpreter materializes shared values once, on the first matched request with valid inputs. A function declares its result with `function name returns Type`, takes zero or more `accepts name as Type` lines, allows local `let` and `for each` statements and finishes with a single `return expression`. Call it with parentheses and comma-separated expressions, for example `greet(name)`. Argument order and types must match. A function sees its own parameters and the shared declarations its file declares or imports. It cannot read an endpoint's request or locals. Parameters and local bindings take precedence over project names.

See [labels.jgl](examples/catalog/resources/reports/lib/labels.jgl) and [its caller](examples/catalog/resources/reports/report.jgl). For Java embedding, `Program.parseFiles(Map<String, String>)` takes source names and their contents. `SourceError.file()` identifies the failing source, or returns null for anonymous `Program.parse(String)` input.

## Resource projects

Each directory immediately below `resources/` requires one singular definition with a matching `resource Name` declaration and at least one endpoint. Put `web` before `resource` to show it in the [web console](ui.md#choose-what-people-see). The prefix does not change who may call its API routes. Place endpoints inside that declaration. The local path `/` maps to the resource prefix itself. The local path `/{id}` in `resources/customers/customer.jgl` declares `/customers/{id}` and mounts at `/api/customers/{id}` at runtime. All routes require `allow public`. There is no implicit database access or generated CRUD.

- Use PascalCase for resource names, snake_case for the filename stem and pluralize its last word for the directory. For example, `OrderItem` becomes `resources/order_items/order_item.jgl`. The [naming rules](../interpreter/src/main/java/com/kerosenelabs/jingle/ResourceNames.java) handle common suffixes and a small irregular vocabulary, including `people/person.jgl` and `health/health.jgl`. Use `jingle add resource NAME` to apply the same rules automatically.
- Service, Validation, Policy, Event, Events, Error, Errors, Test and Tests are reserved, even when the corresponding files are absent. The scaffolder also rejects `Text`, `Integer`, `Boolean`, `List` and `GET` before creating any files. Resource roots allow only the definition, `service.jgl`, `validation.jgl`, `policy.jgl`, `events.jgl`, `errors.jgl`, `tests.jgl`, `types/` and `lib/`. Only comments and blank lines are accepted in reserved supporting files other than `service.jgl`.
- Put Java imports, private functions and immutable values in the resource definition, `service.jgl` or recursively under its `lib/`. Each resource has its own helper scope. Resources cannot import each other’s helpers.
- Put one `type Name` per file directly under `types/` or `resources/<plural>/types/`. A type has one or more `has field as Text` declarations using a scalar, list or inline object type. Any resource definition in the project can [import](#imports) a type. Duplicate type names fail even across directories.
- An optional `returns Name` after the endpoint path checks every 200 response against that type. Field names and types must match exactly, in any order. Explicit error responses keep their own shape.
- Use ordinary files and directories without symlinks in resource and type trees. The loader rejects mixing `resources/` with `src/`, root-level Jingle files, `application/` or `endpoints/`. Jingle also rejects misplaced `.jgl` files in other directories, including nested ones. Unrelated files such as README.md are allowed outside the source trees. The search skips Git metadata and does not follow directory symlinks.

See the [catalog walkthrough](resources.md) for examples and MCP setup.

## Source rules

- Each statement takes one line. Spaces and tabs separate tokens. Blank lines are allowed. `#` starts a comment outside a string. LF, CRLF and CR are accepted. A trailing newline is optional.
- Names match `[A-Za-z][A-Za-z0-9_]*` and are case sensitive. All keywords in the grammar, `GET`, scalar type names and boolean literals are reserved. The rule applies to path placeholders, field declarations and renames too. Every binding has a unique name within its visible scope. An import adds a name to its file.
- `endpoint METHOD "/path"` opens an endpoint. METHOD is `GET`, `POST`, `PUT`, `PATCH` or `DELETE`. `allow public` is its first required statement. Every route is public. Omitting this line is a source error.
- A route is `/` or a slash-separated list of literal segments and whole placeholders such as `/hello/{name}`. Literal segments match `[A-Za-z0-9_-]+`. A placeholder name can occur once. Any pair of routes that could match the same path is rejected, including `/users/current` and `/users/{id}`. Input types do not disambiguate them.
- Declare all inputs before local values using `accepts name as Text from path`, `accepts visits as Integer from query` or `accepts title as Text from body`. Each placeholder requires one matching path input. Path and query inputs are scalars. Body inputs may use any type. Query names are exact. All inputs are required. A `GET` endpoint cannot declare a body input (JGL105; see [this fixture](../fixtures/invalid/get-body.jgl)).

For example, [this rejected file](../fixtures/invalid/reserved-name.jgl) uses the reserved word `function` as a name. Change both uses to `greeting` to pass checking. Literal path segments and untyped JSON keys may contain reserved words.

### Indentation

Indentation defines blocks. Jingle has no closing word.

1. Top-level declarations start in column 1.
2. The body of `resource`, `type`, `function`, `import java`, `endpoint`, `for each`, `if`, `else`, `match` and `on` is exactly four spaces deeper than its header.
3. `else` aligns with its `if`. Each `on` is one level inside its `match`.
4. A block ends at the first following line with less indentation, or at end of file. That line must return to the level of an enclosing block.
5. Blank lines and comment-only lines never open or close a block, whatever their indentation.
6. A tab in leading whitespace is an error. Tabs between tokens are allowed.
7. A statement takes one line. There are no continuation lines.
8. `end` is an ordinary name.

Indentation errors are JGL003 and block further checking. The message gives the repair and the span covers the leading whitespace, or has length zero when there is none.

| Mistake | Message |
| --- | --- |
| A header with no body at end of file | `Add a body indented 4 spaces under this line.` |
| A header followed by a line at its own depth or less | `Expected 4 spaces before this statement, found 0. The line above needs an indented body.` |
| Any other line at the wrong depth, including a body | `Expected 8 spaces before this statement, found 6.` |
| A tab in leading whitespace | `Use spaces for indentation, not tabs.` |

A line that starts with `end` is JGL001 at any depth: `Remove 'end'. Indentation already closes this block.` Elsewhere in a line, `end` still works as a name. A header with no body at end of file reports at the end of the header line. A block that is missing its final `return`, `else` or `add` reports at the block's last token.

A misplaced line seldom changes the meaning silently. An endpoint or branch must finish with one `return`, `if` or `match`, a function with one `return` and a loop with one `add`. Moving one of these across a block boundary usually breaks that rule and fails checking.

### Imports

A file sees the names it declares and the names it imports. It sees nothing else from outside. An import line has one name and a path.

```jingle
import label from "./lib/labels"
import Summary from "./types/summary"
```

Imports come first in a file, before any declaration. Comments and blank lines may appear among them. Each line imports one name, without an alias. A comma or `as` after the name is JGL001 (`Import one name per line, without an alias.`). The order does not matter. [`import java`](#java-imports-and-match) is a different declaration. It has an indented body and comes after the imports.

A path uses forward slashes and leaves out `.jgl`. Each file has exactly one valid path from a given place. The path has two forms.

| Target | Form | Example, in `resources/reports/report.jgl` |
| --- | --- | --- |
| A file in or below the importing file's directory | Starts with `./` | `"./lib/labels"` |
| Any other file | Starts at the project root | `"types/status"` |

From `resources/reports/lib/labels.jgl`, the resource's service file is `"resources/reports/service"`, because it is outside the importing file's directory. Paths do not use `..`, a leading slash, a backslash, an empty segment or `.jgl`. There are no aliases, wildcards or re-exports. A file imports only what another file declares. It cannot import a name that file imported. The wrong path is JGL205. Its message gives the correct one. A name that the file does not declare is also JGL205, with a [spelling suggestion](#diagnostics) when one name there is close.

| Declaration | Who can import it |
| --- | --- |
| Type | Any resource definition in the project |
| Function, shared value or `import java` alias | Files in the same resource |
| Resource or endpoint | Nowhere |

Only an endpoint's `returns` can name a type, and helper files have no endpoints. A type import in `service.jgl` or `lib/` is therefore always unused (JGL206).

Helpers are private to their resource. A path to anything except a type in another resource is JGL205 (`Only types can be imported from another resource.`). The check never reveals whether that file or name exists. Type files cannot import, because a type's fields cannot name another type. Files may import from each other. Circular values and functions still fail with JGL111.

Names stay unique. Helper names are unique within a resource, and type names are unique within a project. A type and a helper can share a name, but one file cannot import both. That is JGL110, so rename one of the two. If the file already uses the name and needs the other one, the missing name is JGL203 for a type or JGL108 for a helper, and the message gives the location of the name in use. Importing the same name twice is also JGL110. A resource may import a type with its own name, as in `import Status from "types/status"` above `resource Status`.

An input or a local with the same name as an import hides the import where it is in scope. If that leaves no use, the import is unused.

A file checked on its own has nothing to import from, so any import in it is JGL205. Check it inside its project instead. `Program.parseFiles` treats its source names as project-relative paths and applies the same rules.

A name that is declared elsewhere but not imported fails with the line to add. A helper gives JGL108 and a type gives JGL203. In `check --json` the line is `error.import`, which is left out when there is none. For `./jingle check docs/examples/catalog` with the `label` import removed from `report.jgl`:

```text
resources/reports/report.jgl:7:26 [JGL108] Unknown name 'label'. Add 'import label from "./lib/labels"'.
```

```json
{"file":"resources/reports/report.jgl","error":{"code":"JGL108","line":7,"column":26,"length":5,"message":"Unknown name 'label'. Add 'import label from \"./lib/labels\"'.","import":"import label from \"./lib/labels\""}}
```

An import that no code uses is JGL206. Jingle reports it after the file's other names resolve, so a missing name or an endpoint failure appears first. Delete the line to repair it. Imports show up in [analysis](analysis.md#how-to-read-a-report) with the relation `IMPORT`. Rename edits the import line with the declaration, and is unavailable until the project checks without errors. In an editor, Jingle offers a quick fix for each of these. See [Zed](zed.md#use-the-language-server).

## Values and control flow

| Type | Source form | Path or query form |
| --- | --- | --- |
| `Text` | Double-quoted string with JSON escapes and paired Unicode surrogates | Decoded text. An empty query value is valid. |
| `Integer` | Signed 64-bit decimal, optional minus and ASCII digits | Same syntax and range. No decimal point, leading plus or whitespace. |
| `Boolean` | `true` or `false` | Exactly those lowercase words |

Write local and shared declarations as `let name as Type be expression`, for example `let greeting as Text be "Hello, " + name`. The annotation applies to the whole expression, including comparisons and function calls. Missing annotations produce JGL001 and type mismatches produce JGL109. Earlier bindings are visible in later expressions and both branches of a condition. Branch-local names stay in that branch. Redeclaring a visible name is an error.

| Expression | Operand types | Result |
| --- | --- | --- |
| `a + b` | Two Text values | Concatenated Text |
| `a is b`, `a is not b` | Same type | Boolean equality or inequality |
| `a is less than b`, `a is greater than b` | Two Integers | Boolean ordering |

Concatenation binds more tightly than comparison. Comparisons cannot be chained. There are no implicit conversions. Each endpoint or conditional branch has zero or more `let` or `for each` statements followed by exactly one `return`, `match` or `if … else`. An `if` requires a Boolean and both branches. The checker visits both branches, while evaluation visits only the chosen branch. Up to 32 nested conditions, matches and loops combined are allowed.

`return {"message": greeting, "visits": visits} with 200` returns a JSON object with status 200. The statuses a program may return are listed under [write requests](#write-requests). Keys must be unique decoded strings at each level. An empty object is allowed.

## Arrays and loops

- Write `let names as List of Text be ["Ada", "Lin"]`. The declaration supplies the array type exactly once. Array literals in other expressions, including function arguments, return values and nested lists, keep their own annotation, as in `greet([] as List of Text)`. Order and duplicates are preserved. Each element must match the declared type. Path and query inputs remain scalar.
- Declare a destination before the loop, for example `let greetings as List of Text be []`. Start the block with `for each name in names`. The source list declares the iterator's element type. Write any local `let` statements or nested loops, then exactly one `add expression to greetings`. The iterator and body locals stay inside the block.
- The destination must be a local list declared outside this loop at the same loop nesting level. A nested loop can append to a list declared in the enclosing loop body. Shared values and function parameters are read-only. A local list declared before an `if` is available to either branch.
- Jingle evaluates the source once and appends one element per iteration in order. Reads inside the loop see the original list. After the loop, the destination contains its previous elements followed by the additions. Other bindings keep their original values. An empty source skips the body and leaves the destination unchanged. Jingle checks the body even for empty lists.
- Declare nested lists with `List of List of Integer` and object arrays with a type such as `List of {"id": Integer}`. Inline object types require exact keys and field types. Object key order is irrelevant to equality. Array equality compares elements in order. Named nested object fields, indexing and arbitrary reassignment are unsupported.
- A field value can contain up to 16 levels of arrays and objects. A request or shared initializer may construct 10,000 array elements and nested object fields in total, including loop results. The same limit applies separately to expanded response values and to the operands of collection comparisons. Each repeated reference counts again during expansion. At most 64 collection expressions can be active at once. Shared initializer limit violations produce JGL112.

See the [runnable loop example](examples/people/resources/people/person.jgl). The words `List`, `of`, `for`, `each`, `in`, `add` and `to` are reserved.

## Project settings

An optional `jingle.toml` beside `resources/` can name the app. `name = "Corner store"` appears in the [web console](ui.md). Write it once, before any `[dependencies]` table, in double quotes without backslashes. The default is the directory name with its words separated, so `order_desk` becomes "Order desk".

## Project dependencies

[Install a library](java.md#install-a-maven-central-library) from the current resource project. Projects with no dependencies need no lock file.

- After the optional [name](#project-settings), `jingle.toml` accepts one `[dependencies]` table with one double-quoted `"group:artifact" = "version"` entry per line. Blank lines and `#` comments are allowed. Use exact release versions. Duplicate keys, ranges, snapshots, classifiers on direct requests and custom repositories are unsupported.
- A missing lock or a changed dependency list causes fresh Maven runtime resolution. Jingle ignores repositories in dependency POMs. Only release JARs are installed. JARs with a manifest `Class-Path` or an embedded JAR index are rejected to keep loading within the selected classpath.
- `jingle.lock` records the direct input digest followed by Maven coordinates and SHA-256 hashes in classpath order. A matching lock restores those exact JARs without resolving the graph again. A checksum mismatch fails installation. Restore a known good lock and check the cached artifact before retrying. Deleting the lock requests a fresh resolution.
- Installation caches downloads in `~/.jingle/repository/`, stores verified copies by hash in `~/.jingle/lib/` and records the installed lock for the project’s real path in `~/.jingle/projects/`. Only `install` and `remove` perform dependency resolution. Failed resolution leaves the project files intact. Removal keeps shared cached artifacts.
- Project loading checks the installed lock and hashes locally. Missing or stale installations require `jingle install` under the same user and project path. The CLI, LSP and MCP share this check. Restart a running service after changing dependencies. For a managed classpath the Java platform is the parent loader, followed by explicit host entries from `JINGLE_JAVA_CLASSPATH` and then the locked JARs. [Review a library](java.md#choose-what-to-trust) before installing it.

## Java imports and match

[Try the JDK and external JAR examples](java.md). An `import java "package.Class.method" as alias` block declares ordered `accepts name as Type` parameters, a required `returns Type` and zero or more `fails with Variant on "package.Exception"` lines. The alias shares the function namespace. Other files in the resource [import the alias](#imports) like any helper. The words `import`, `java`, `fails`, `match`, `on` and `success` are reserved.

The declaration must match one method exactly. No approval or host setting is needed for classes on the classpath. [Running a project runs its Java calls](java.md#choose-what-to-trust) with the permissions of the process.

Loading resolves each declared public static method on a public class without initializing that class. The checked program retains a method handle. Inherited methods, generic methods, raw lists, wildcards, Java arrays, objects and implicit conversions are unsupported. A missing class or incompatible overload fails checking even when unused. A shared initializer cannot call Java directly or through a helper. Analysis reports the `JAVA` effect transitively.

| Jingle | Java method parameter or result | Inside a Java list |
| --- | --- | --- |
| `Text` | `String` | `String` |
| `Integer` | `long` | `Long` |
| `Boolean` | `boolean` | `Boolean` |
| `List of T` | `java.util.List<T>` | `java.util.List<T>` |

Lists may nest. Arguments are immutable. Jingle checks returned elements and copies lists before exposing them. Nulls, malformed Unicode and invalid elements produce a sanitized 500 response. Java results count toward the existing text and collection limits.

Use a direct call for an import without failure mappings. Every declared checked exception needs an explicit mapping. Each variant maps to one distinct exception class. Matching uses the exact thrown class. An unmapped exception, including an unmapped subclass, produces `java_failure`. The runtime does not retry.

Use `match alias(arguments)` for an import with failure mappings. This is a terminal endpoint statement. Supply exactly one `on success name` block and one `on Variant` block per failure, in any order. Only the success block can read the result binding. Every arm must return a response, directly or through another conditional or match. The checker visits all arms and validates each 200 response. Execution invokes the matched operation once and runs only the selected arm.

## Persistent resources

A declaration beginning with `persistent resource` or `persistent web resource` owns a SQLite table named after its resource directory. The `web` modifier shows its exposed operations in the console. An ordinary resource has no table of its own. Models and foreign keys are checked when Jingle loads source, before it opens a database.

### Stored fields

Put `has` declarations at the start of a persistent resource. Each record has an `id` generated as a UUID. You may declare it explicitly with `has id as UUID automatically generated`. Omit `id` from write bodies.

- A field accepts `Text`, `Integer`, `Boolean`, or `UUID`. UUID inputs and outputs are strings with the canonical hyphenated form. Lookup and reference inputs may use uppercase hex digits. Jingle normalizes them to lowercase.
- Fields are required by default. Required Text must contain a non-whitespace character. Text is limited to 4,096 UTF-16 units per field and one model can have up to 32 fields in addition to its ID.
- `optional` permits omission. An absent field with no default is omitted from responses. `default` accepts a matching Text, Integer, or Boolean literal and applies on omission. Explicit JSON null is invalid.
- `unique` enforces distinct present values in the database. `references Customer` on a UUID field links it to a persistent resource in the same project. SQLite rejects a reference to a missing record and rejects deletes that would leave a reference behind.
- A stored field can combine modifiers in order, as in `has nickname as Text optional unique default "unknown"`. A reference field uses `references` after any `optional` or `unique` modifier. Jingle checks case-insensitive column-name collisions.

### Expose operations

After the fields, add one `allow public to OPERATION` line per operation that callers should reach. For example, `allow public to find` exposes a get-by-ID. A persistent resource without these lines has a table and exposes no generated routes. Handwritten endpoints and generated routes share the same route overlap checks. Generated operations are HTTP handlers and appear in inspection with their source access declaration. Custom Jingle expressions cannot call them directly.

| Operation | Route relative to `/api/<resource>` | Success |
| --- | --- | --- |
| `create` | POST `/` | 201 with the new record |
| `find` | GET `/{id}` | 200 with the record |
| `list` | GET `/` | 200 with `items` and a `next` cursor when more records exist |
| `replace` | PUT `/{id}` | 200 with the replacement record |
| `delete` | DELETE `/{id}` | 204 with no HTTP body |

List orders rows by UUID. Pass `?limit=25` to set a page size from 1 to 100. Omission uses 25. Pass the previous page's `next` value as `after` to continue. Jingle may cap a page sooner to limit returned text. Replace accepts all required fields and reapplies defaults for omitted fields. Each write commits independently before returning a success response.

Invalid requests return 400 before executing the operation. Missing IDs return 404. Unique and foreign-key conflicts return 409 `storage_conflict`. A busy or otherwise unavailable SQLite database can return 503 `storage_unavailable`. Unexpected SQL errors return a sanitized 500 `storage_failure`.

### Manage the database

`jingle db-init PROJECT` creates the initial schema in one transaction and accepts a repeated invocation against the same schema. It refuses a different existing schema. Use `--database FILE` with `db-init`, `eval`, or `run` to override `PROJECT/jingle.sqlite`. Relative override paths are resolved from the working directory. `eval` and `run` validate the existing schema before executing. Projects with no persistent resources need no database setup.

Schema validation compares stored definitions with the generated SQLite DDL. This initial version requires matching definitions and has no migration command. `check`, `inspect`, `analyze`, LSP, and MCP need no database file. Keep public development routes on loopback and use sample data.

## SQLite storage

For low-level text storage, the CLI also bundles `com.kerosenelabs.jingle.SQLite`. Use [Java imports](#java-imports-and-match) as in the [notes resource](examples/sqlite/resources/notes/note.jgl). All keys and values are Text. Keys are case-sensitive and shared across resources using the same file.

| Method | Result |
| --- | --- |
| `put(key, value)` | Inserts or replaces one entry and returns the supplied Text. |
| `get(key)` | Returns the saved Text. Map `java.util.NoSuchElementException` to handle a missing key. |
| `delete(key)` | Returns Boolean, true if a row was deleted. |

Set `JINGLE_SQLITE` to a file path, relative to the working directory or absolute. The parent directory must exist. Each operation opens a connection, creates the file and `jingle_entries` table if needed (even on a read), then closes the connection. Each write commits independently. Later endpoint failures do not roll it back. Missing configuration and SQL failures raise `java.lang.IllegalStateException`, which defaults to a sanitized 500 `java_failure`.

Both `eval` and `run` execute these calls. Checking and inspection leave the database untouched. Analysis reports Java calls. The resource storage flag refers to model declarations and stays false for these imports.

## Request handling

All JSON API endpoints mount under `/api` (`Program.API_PREFIX = "/api"`). Declarations stay unprefixed in source (for example, `endpoint GET "/{name}"` in the resource `Greeting` mounts at `/api/greetings/{name}`). Targets outside `/api` return 404 `not_found` on the API evaluator. Malformed targets are still rejected before matching. When running `jingle run`, the built-in [web console](ui.md) serves `/web` and `/web/...`, and `/` redirects to it.

`eval` takes a request target such as `/api/greetings/Ren%C3%A9e?visits=2`. Use the same target with `run`. The interpreter splits the raw path from the query at the first `?`, separates segments and pairs, then decodes percent-encoded UTF-8 once. A literal `+` stays a plus in a path and becomes a space in a query. Use `%2B` to send a query plus.

Request parsing happens before matching. A matched route converts inputs in declaration order, checks for extra query keys and evaluates the body in a new scope. Errors use a JSON `code` and add `field` for missing or invalid declared inputs. Over HTTPS they also carry `requestId`, described under [server log](#server-log). A program's explicit `return` controls its own response body.

| Status | Runtime code | Cause |
| --- | --- | --- |
| 400 | `malformed_request` | HTTPS only. The request line, a header, the query escape or `Content-Length` could not be parsed, or the body is not valid UTF-8 |
| 400 | `invalid_target` | Missing leading slash, a fragment marker, raw ASCII space or control, or more than 8,192 UTF-16 units |
| 400 | `invalid_path` | Empty segment, `.` or `..` segment, slash or backslash inside a decoded segment |
| 400 | `invalid_encoding` | Invalid percent escape or malformed UTF-8 |
| 400 | `invalid_query` | Expected nonempty key and `=` in each `&`-separated pair. A lone trailing `?` means no pairs. |
| 400 | `duplicate_query`, `unknown_query` | Repeated decoded key or undeclared query key |
| 400 | `missing_input`, `invalid_input` | Required input absent or conversion failed |
| 400 | `invalid_body` | The body is not one JSON object, contains a duplicate key or is not valid JSON |
| 400 | `unknown_body_field` | The body has a key that no `from body` input declares, including a key inside an object input |
| 400 | `unexpected_body` | A GET request has a body |
| 404 | `not_found` | No endpoint matches the path |
| 405 | `method_not_allowed` | The path matches endpoints for other methods only. Over HTTPS the response includes an `Allow` header listing them |
| 408 | `request_timeout` | HTTPS only. The request did not arrive within 10 seconds |
| 411 | `length_required` | HTTPS only. A POST, PUT or PATCH request sent no `Content-Length` |
| 413 | `payload_too_large` | The body exceeds 1,048,576 bytes. HTTPS refuses a larger declared length before reading any body byte |
| 415 | `unsupported_media_type` | A body was sent without `application/json`, optionally with `charset=utf-8` |
| 431 | `request_header_fields_too_large` | HTTPS only. The request head exceeds 16 KiB |
| 501 | `not_implemented` | HTTPS only. The method is not one of the five supported methods, or the request uses `Transfer-Encoding` |
| 505 | `http_version_not_supported` | HTTPS only. The protocol is not HTTP/1.0 or HTTP/1.1 |
| 500 | `call_limit` | More than 64 nested calls or 10,000 calls in one request |
| 500 | `collection_limit` | Exceeded a construction, expansion or evaluation depth limit for collections |
| 500 | `text_limit` | Exceeded 1,048,576 UTF-16 units in a concatenation, the combined text returned by Java and joins inside collections, the expanded response keys and text, or the combined operands of collection comparisons |
| 500 | `java_failure` | Unexpected Java exception or invalid library result |
| 500 | `internal_error` | Unexpected failure in the HTTP handler |

The local [Kindling transport](kindling.md#server-contract) can reject malformed requests before Jingle runs. For example, a malformed query percent escape yields `malformed_request` at that boundary and `invalid_encoding` from `eval`. An empty value such as `?visits=` reaches Jingle and fails Integer conversion. A bare `?visits` reaches Jingle and fails query syntax.

### Write requests

An endpoint declares one method: `endpoint GET`, `POST`, `PUT`, `PATCH` or `DELETE`. A route is identified by its method and path, so `PUT /items/{id}` and `PATCH /items/{id}` can coexist. Two endpoints conflict only when they share a method and their routes could match the same path. A request whose path matches only other methods receives 405 with those methods listed.

A `from body` input reads one field of a JSON object. The object must contain exactly the declared body inputs. Text needs a JSON string, Integer a JSON integer within 64 bits, and Boolean `true` or `false`. Nothing is coerced from one JSON kind to another. A list input is `List of Type` and takes a JSON array. An object input takes a JSON object whose keys are exactly its declared fields. Duplicate keys are rejected. The body is checked before any statement in the endpoint runs, so a rejected body has no effects. The error's `field` names the declared input.

Send bodies with `Content-Type: application/json`. Over HTTPS, `POST`, `PUT` and `PATCH` requests must declare a `Content-Length`. The [write example](examples/store/resources/items/item.jgl) declares all four methods on `/items`.

`return … with` accepts 200, 201, 204, 400, 404 and 409. `201` is allowed only in `POST` and `PUT` endpoints. `204` must be written `return {} with 204` and sends no body. Other statuses return the object as written.

## Command line

Use `./jingle` from the repository, `jingle` on PATH or `java -jar cli/target/jingle.jar`. The [walkthrough](getting-started.md) shows setup and the first request.

| Command | Behavior |
| --- | --- |
| `jingle new PROJECT` | Create the [catalog](examples/catalog/) with Health and Report under `resources/` and shared types under `types/`. Refuse an existing destination. |
| `jingle add resource NAME` | Scaffold a resource in the current directory. Reserved names fail before any files are created. |
| `jingle install [GROUP:ARTIFACT:VERSION]` | Restore [project dependencies](#project-dependencies) or add or replace one direct dependency. |
| `jingle remove GROUP:ARTIFACT` | Remove a direct dependency and resolve the remaining classpath. |
| `jingle inspect PROJECT` | Print the checked resource, response type and mounted `/api` route inventory as JSON. |
| `jingle mcp [--project DIR]` | Start the [read-only MCP server](resources.md#connect-an-agent-over-mcp) with an absolute `project` argument required on every tool call. Supply `--project DIR` to restrict all calls to that directory and disallow overrides. [Check proposed file contents](resources.md#try-a-field-change-without-writing-files) without saving. Standard output is reserved for the protocol. |
| `jingle analyze PROJECT [--at FILE:LINE:COLUMN]` | Print [symbol, reference, call and effect data](analysis.md#how-to-read-a-report) as JSON. Select a declaration or use with `--at` for direct references, outgoing calls and transitive impact. Unknown positions exit 2. |
| `jingle check PATH [--json]` | Check a project or [one file](#projects-and-shared-declarations). Parse, check routes, names, types and control flow. No listener or generated files. |
| `jingle db-init PROJECT [--database FILE]` | Initialize the project SQLite schema. |
| `jingle eval PROJECT TARGET [--method METHOD] [--body JSON] [--database FILE]` | Evaluate one `/api` request with all side effects and print a JSON object with `status` and `body`. The method defaults to GET. `--body` sends the JSON text as `application/json`. |
| `jingle run PROJECT [--port N] [--log-format FORMAT] [--database FILE] [--host ADDRESS] [--tls-keystore FILE]` | Check once, then serve HTTPS until interrupted. Defaults to `127.0.0.1:8443`. Use port 0 for an available port. See [shared HTTPS](#shared-https) for network binding and credentials. |
| `jingle lsp` | Serve [editor tools](zed.md) on standard input and output. |
| `jingle --version`, `jingle --help` | Show the packaged version or usage. No arguments also prints usage. |

Arg binds options anywhere after the command. Both `jingle check --json PATH` and `jingle check PATH --json` work. Supply a port as two tokens, such as `--port 8443`. Unknown and repeated options, missing option values and incorrect argument counts fail before the command runs. Use `--` to end option parsing for a filename that begins with two hyphens, for example `jingle check -- --draft.jgl`.

Exit 0 means the command succeeded, including `eval` when the request returned an error status. Exit 1 signals a source error. Exit 2 covers usage, file, encoding and startup failures. Normal output goes to stdout, errors and the `run` server log to stderr. `check --json` writes its structured source result to stdout. `lsp` reserves stdout for the protocol and exits 1 if closed before shutdown.

## Shared HTTPS

`--host ADDRESS` binds to the resolved address. An omitted host binds to IPv4 loopback. For non-loopback addresses, the server requires both `--tls-keystore FILE` and `JINGLE_SHARED_PASSWORD`. The TLS keystore contains one private key and its certificate chain in PKCS#12 format. `JINGLE_TLS_PASSWORD` unlocks it. Both listener modes allow TLS 1.2 and 1.3. Secrets are supplied by the environment.

Setting `JINGLE_SHARED_PASSWORD` enables HTTP Basic authentication for the whole instance, including loopback instances. The username is `jingle`. A missing or invalid credential returns 401 with `WWW-Authenticate` before API evaluation or console dispatch. Authenticated responses and refusals use `Cache-Control: no-store`. Browser write requests from another origin return 403 before running application code. The fetch metadata and origin checks apply to the API as well as the console in shared mode. Console writes require an Origin header or same-origin Fetch Metadata. API writes require `Content-Type: application/json`, including DELETE with an empty body. `eval` is a local invocation and is outside this HTTP boundary.

A local development certificate is printed only when Jingle generates one. For a configured identity, use the DNS name or IP in the certificate to reach the bound listener. The [deployment guide](deployment.md) covers configuration and verification.

## Server log

`jingle run` writes one line per event to stderr. Stdout carries the listener and web console URLs, plus the development certificate path when Jingle generates it. Every response Jingle produces has an `X-Request-Id` header with an ID generated by the server. Runtime errors repeat it as `requestId` in the body. A body returned by your program is never changed. Search the log for the ID to find the request.

```text
2026-12-18T15:04:05.123Z WARN  request id=0f3c… method=GET route=/greetings/{name} status=400 duration_ms=0.214 code=invalid_input field=visits
```

With `--log-format json` each line is an object with `time`, `level`, `event` and the same fields.

| Event | Level | Fields |
| --- | --- | --- |
| `server_started` | INFO | `address` |
| `request` | INFO, WARN for 4xx, ERROR for 5xx | `id`, `method`, `status`, `duration_ms`. `route` is the declared template, absent when nothing matched. [Web console](ui.md) requests use a fixed route such as `/web/{section}/{action}`. `code` and `field` appear for [runtime errors](#request-handling) only. An `internal_error` adds `error` and `at`, the exception type and code location. |
| `connection_failed` | WARN, INFO for a client that closes without sending a complete request | `id`, `phase`, `error`, `at`. No response was delivered. The phase is `handshake`, `read` or `write`. An untrusted certificate fails in `handshake`. A `write` failure shares its ID with the `request` that finished before it. |
| `malformed_request` | WARN | `id`, `status`, `error`, `at`. Kindling could not parse the request, so there is no method or route. |
| `worker_failed` | ERROR | `id`, `status`, `code`, `error`, `at`. A JVM error such as exhausted memory ended the request. |
| `server_stopped` | INFO | `requests`, `uptime_ms`. Absent after a forced kill. |

`duration_ms` covers evaluation and JSON encoding. It excludes the TLS handshake, reading the request and writing the response.

The log omits raw targets, input values, headers, bodies, exception messages and stack traces.

## Diagnostics

Layout, parsing or declaration failures can block further checking. Once declarations resolve, Jingle reports the first blocking failure in each independently checked endpoint. It also reports all field mismatches across the 200 branches of each fully parsed endpoint. It refuses to serve a partially valid program. Positions are one-based. Columns and span lengths count UTF-16 code units. A missing token at end of line or file can have length zero. `check --json` returns `file` with either `ok: true` or an `error` object. Further failures appear in `additional` as file/error pairs. A unique visible name one insertion, deletion, substitution or adjacent transposition away can supply a `suggestion` for JGL108. For a misspelled name in an import (JGL205), the suggestion comes from the names the file can import from that path. Ties omit it, and so does an error that has an `import` line. For an error in a known function call, `error.call` can include the function name, parameter names and types, and result type. A successful check may include `warnings` and still exits 0. The [analysis guide](analysis.md) explains how to follow a finding. For `./jingle check --json fixtures/invalid/unknown-name.jgl` the result is

```json
{
  "file": "fixtures/invalid/unknown-name.jgl",
  "error": {
    "code": "JGL108",
    "line": 4,
    "column": 22,
    "length": 4,
    "message": "Unknown name 'nmae'.",
    "suggestion": "name"
  }
}
```

For JGL108 and JGL203, `error.import` is the complete line to add. It is omitted when no valid line exists. A helper in another resource never gets one.

For JGL204, `error.field` carries `endpoint` (the declared route template, without `/api`), `type`, `name`, `reason`, `expected`, `actual` and the `declaration` location. The reason is `MISSING` when `actual` is null, `UNEXPECTED` when `expected` is null and `WRONG_TYPE` when the two types differ. The source span selects the closing brace for a missing field, the extra key for an unexpected field or the start of the mistyped expression.

| Code | Repair |
| --- | --- |
| JGL001 | Correct the expected syntax or statement boundary. Remove a leftover `end`. |
| JGL002 | Close the string and check JSON escapes and Unicode pairs. |
| JGL003 | Indent with exactly four spaces per level. |
| JGL101 | Start the route with `/` and use supported segments. |
| JGL102 | Give each placeholder a unique name. |
| JGL103 | Make the route distinct from earlier routes. |
| JGL104 | Explicitly declare `allow public` for an endpoint meant to be public. |
| JGL105 | Match each path input to exactly one placeholder. |
| JGL106 | Use each JSON field name once. |
| JGL107 | Keep Integer literals in the signed 64-bit range. |
| JGL108 | Check the name, scope and project directory. Add the import line the error shows. |
| JGL109 | Match the declared type of the binding, operand, condition, array element or append destination. |
| JGL110 | Choose a fresh binding name. |
| JGL111 | Break a cycle between shared values or functions. |
| JGL112 | Reduce nesting in arrays and objects (limit 16), calls and references (limit 64), or shorten a shared initializer that exceeds an evaluation limit. |
| JGL113 | Match the number of arguments to the function's `accepts` declarations. |
| JGL114 | Check the [classpath](java.md#choose-what-to-trust), exact Java signature and exception mappings. Move Java calls out of shared initializers. |
| JGL115 | Handle a fallible call directly in `match` with one success arm and each failure exactly once. |
| JGL201 | Choose a non-reserved PascalCase resource name. |
| JGL202 | Check the resource directory, definition name and placement of supporting files. |
| JGL203 | Declare one uniquely named response type per file and check references to it. Add the import line the error shows. |
| JGL204 | Match every field and type in the declared successful response. [See the multi-branch example](analysis.md#what-did-a-new-field-break). |
| JGL205 | Import a declared name using the path shown in the error. |
| JGL210 | Use supported stored field types and access rules, and point UUID references to persistent resources. |
| JGL206 | Remove the unused import. |
| JGL301 | Review a local or parameter with no uses, or a private helper or shared value unreachable from any endpoint. This is a warning. |
