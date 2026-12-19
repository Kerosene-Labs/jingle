# Indentation blocks and explicit imports

**Status:** approved by the maintainer on 2026-12-19. Implemented.

## Intent

Remove `end` from Jingle and make every file show where its outside names come from. The maintainer dislikes `end` and wants imports. The assumed reason is less ceremony and code that can be understood one file at a time, by people and by agents.

## Goals

- Indentation alone defines a block. `end` is gone.
- A name declared in another file is usable only after an explicit import.
- Mistakes in either produce an error that states the repair.
- Every example, fixture, scaffold and document uses the new syntax.

## Non-goals

- Support for the old syntax, a compatibility mode or a migration command. Jingle is pre-release and [replaces superseded behavior directly](../../contributing.md#adding-a-language-feature).
- Import aliases, wildcard imports, re-exports or sharing helpers between resources.
- A formatter. That remains part of L3.
- Changes to expressions, types, evaluation or HTTP behavior.

**This fails if** a wrongly indented program runs with a different meaning, or if a missing import gives an error that doesn't say what to add.

## What it looks like

`resources/reports/report.jgl`

```text
import label from "./lib/labels"
import Summary from "./types/summary"

web resource Report
    endpoint GET "/{name}" returns Summary
        allow public
        accepts name as Text from path
        return {"label": label(name)} with 200
```

`if`, `else`, `match` and `on`:

```text
web resource Number
    import java "java.lang.Long.parseLong" as parseInteger
        accepts value as Text
        returns Integer
        fails with InvalidInteger on "java.lang.NumberFormatException"

    endpoint GET "/{raw}"
        allow public
        accepts raw as Text from path
        match parseInteger(raw)
            on success number
                if number is less than 0
                    return {"error": "Must be positive"} with 400
                else
                    return {"value": number} with 200
            on InvalidInteger
                return {"error": "Invalid integer"} with 400
```

## Part 1: indentation

### Rules

1. Top-level declarations start in column 1.
2. The body of `resource`, `type`, `function`, `import java`, `endpoint`, `for each`, `if`, `else`, `match` and `on` is exactly four spaces deeper than its header.
3. `else` aligns with its `if`. Each `on` is one level inside its `match`.
4. A block ends at the first following line with less indentation, or at end of file. That line must return to the level of an enclosing block.
5. Blank lines and comment-only lines never open or close a block, whatever their indentation.
6. A tab in leading whitespace is an error. Tabs between tokens remain allowed.
7. A statement still takes one line. There are no continuation lines.
8. `end` stops being a reserved word and becomes an ordinary name.

### Errors

Add **JGL003** for indentation: a tab, a depth that isn't a multiple of four, a level opened without a header, or a missing body. The message gives the expected and actual number of spaces. The span covers the leading whitespace, or has length zero when there is none.

For example: `Expected 8 spaces before this statement, found 6.`

Indentation errors block further checking, as other parse errors do.

### Why a wrong indent is unlikely to be silent

An endpoint or branch must finish with one `return`, `if` or `match`. A function finishes with one `return`, and a loop with one `add`. Moving a line across a block boundary usually breaks one of those rules. Tests must cover moving each kind of terminal statement in and out by one level.

### Implementation constraints

- Keep `Lexer.scan` output unchanged except for removing the `end` keyword. Rename and editor highlighting use it directly, and rename relies on the token count.
- Add a layout pass between the lexer and the parser that emits indent and dedent tokens. The parser consumes those where it now expects `end`, including when it skips bodies during the declaration pass.
- The syntax tree currently stores the `end` token as the end of a declaration. Use the last token of the block instead. A local stays visible until the first token after its block, or end of file, so completion works on a blank line inside a block.

## Part 2: imports

### Syntax

```text
import NAME from "PATH"
```

- Imports come first in a file, before any declaration. Comments and blank lines may appear among them.
- Each line imports one name. Order doesn't matter.
- `import java` keeps its meaning and position. It loses only its `end`.

### Paths

Paths use forward slashes and omit `.jgl`. There are two forms, and each target has exactly one valid spelling:

| Target | Form | Example from `resources/reports/report.jgl` |
| --- | --- | --- |
| In or below the importing file's directory | Starts with `./` | `"./lib/labels"` |
| Anywhere else | Relative to the project root | `"types/status"` |

A file at `resources/reports/lib/labels.jgl` therefore reaches its resource's service file with `"resources/reports/service"`. Reject `..`, absolute paths, backslashes, empty segments and an explicit `.jgl`. Using the wrong form is an error that gives the correct path.

### What can be imported

| Declaration | Importable from |
| --- | --- |
| Type | Any resource definition in the project, including types owned by another resource |
| Function, shared value or Java alias | Any definition or helper file in the same resource |
| Resource or endpoint | Nowhere |

- Helpers stay private to their resource. Importing anything except a type across resources is an error.
- An import must name something declared in the target file itself. Importing a name that the target only imported is an error.
- Type files can't contain imports, because their fields can't refer to other named types today.
- Files may import from each other. Circular values and functions still fail with JGL111.

### Names and scope

A file sees its own declarations and its imports. It sees nothing else from outside.

Existing uniqueness rules stay: helper names are unique within a resource, and type names are unique within a project. An import that repeats another import or a local top-level declaration fails with JGL110. Keeping these rules avoids needing import aliases.

### Errors

| Code | Situation | Repair given |
| --- | --- | --- |
| JGL108 | An unknown helper exists elsewhere in the same resource | The exact import line |
| JGL203 | An unknown response type exists elsewhere in the project | The exact import line |
| JGL205 | The path is invalid or missing, the name isn't in that file, or the target isn't importable | The correct path when one exists |
| JGL206 | The import is unused | Remove the line |

For the first two, `check --json` adds `error.import` with the complete line to insert. Spelling suggestions still use only visible names. A private helper in another resource is never suggested or revealed.

Unused imports are errors, reported alongside other independent failures. They must not hide an endpoint failure. When an endpoint fails to resolve, suppress JGL206 for that file, because its uses aren't fully known.

### Checking single files and embedded source

- `jingle check FILE` inside a project already checks the whole project, so imports resolve normally.
- A standalone file can't resolve an import and reports JGL205.
- `Program.parseFiles` with several sources treats the source names as project-relative paths and applies the same import rules.

### Implementation constraints

- Index all declarations before resolving imports, so file order doesn't matter.
- Keep one symbol table per resource and one type table per project. Add a set of visible names per file instead of creating separate file-level symbol tables.
- Resolve paths against the sources already loaded. An import must never cause another file to be read, so unsaved editor buffers and the ban on symlinks keep working.

## Tools

| Surface | Change |
| --- | --- |
| Semantic model | Record each imported name as an `IMPORT` reference to its declaration. It doesn't count as a use for JGL206, JGL301, call hierarchy or effects. |
| Rename | Update import lines with the declaration and its uses. Paths don't change. |
| Language server | Go to definition and find references work on imported names. Offer quick fixes to add a missing import and remove an unused one. Complete names and paths on import lines. Remove `end` from keyword completion. |
| MCP and `analyze` | Include import sites in references and impact, marked as imports. `check_project` and `check_changes` return `error.import`. |
| `jingle new` and `jingle add resource` | Generate the new syntax. The starter is copied from the catalog example. |
| Zed | Confirm four-space indentation and highlighting without `end`. Add indentation settings if the adapter supports them. |

## Required updates to examples, fixtures and docs

Convert **every project in `docs/examples`**: analysis, catalog, greeting, java-library, numbers, people, reverse, store and tags. Converting them belongs to the same change as the parser, because the tests run these files and the current parser rejects the new syntax. Behavior and responses must stay the same.

These need imports as well as indentation:

| File | Imports |
| --- | --- |
| `catalog/resources/health/health.jgl` | `Status` from `"types/status"` |
| `catalog/resources/reports/report.jgl` | `label` from `"./lib/labels"`, `Summary` from `"./types/summary"` |
| `reverse/resources/reversals/reversal.jgl` | `Result` from `"types/result"` |

Also update:

- `fixtures/`, keeping each invalid fixture failing for its original reason.
- Jingle source embedded in Java tests.
- `spec/v0.ebnf`, with indent and dedent tokens, imports and no `end`.
- The README, reference, getting started, resources, Java, UI, Zed and analysis guides.
- The proposed programs and the language contract in `docs/v1.md`, which now says that indentation is cosmetic.
- Documented line and column positions, such as the `analyze --at` command in `docs/contributing.md`, which move when imports are added.

## Approaches considered

| Choice | Tradeoff | Decision |
| --- | --- | --- |
| Indentation | Least to write, and headers already sit on their own lines. Whitespace becomes significant. | Recommended |
| Braces | Safer to paste. Still has closing markers, and `{}` already means an object. | Rejected |
| Keep `end` | No work. Doesn't address the request. | Rejected |
| Required imports | Each file explains itself. Adds a line or two to small files. | Recommended |
| Optional imports | Easier adoption. Leaves two ways to do everything and no guarantee for the reader. | Rejected |

The maintainer approved the recommended options on 2026-12-19.

## Delivery

1. **Precondition:** land or set aside the current uncommitted work. It touches many of the same examples, tests and docs.
2. **Ownership:** record on the [implementation board](../../implementation.md) that Claude leads this work. L3 currently assigns the grammar to Codex.
3. **Change 1, indentation:** layout pass, parser, tools, all examples and fixtures, grammar and docs.
4. **Change 2, imports:** parsing, resolution, errors, tools, the three examples above and docs.

Each change must leave `./mvnw clean verify` passing on its own.

## Proof

- Every example passes `jingle check` and returns the same responses as before.
- No `.jgl` file or embedded Jingle source uses `end` as a terminator.
- Indentation tests cover tabs, odd depths, skipped levels, empty bodies, comments at any depth, blank lines, CRLF, a missing final newline, nested `else` and moved terminal statements.
- Import tests cover both path forms, the wrong form, missing files and names, private helpers, types from another resource, indirect imports, duplicates, unused imports, cycles and unsaved buffers.
- Rename updates import lines across files and still refuses to change what another name refers to.
- Language server tests cover both quick fixes and completion on a blank line inside a block.
- The packaged CLI scaffolds a project that passes `jingle check`, then adds a resource that also passes.

## Left to the builder

Internal token and class names, exact wording beyond the facts required above, and how tests are divided between modules.
