# Indentation and Imports Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace `end` with four-space indentation, then require explicit imports for names declared in other Jingle files.

**Architecture:** A new `Layout` pass sits between `Lexer` and `Parser`. It enforces indentation and emits `INDENT` and `DEDENT` tokens, so the parser only consumes block markers. Imports are parsed per file, resolved against sources already loaded, and enforced by per-file visibility inside the existing per-resource `Symbols` table.

**Tech Stack:** Java 21, Maven wrapper, JUnit 5, Jackson.

**Spec:** [docs/superpowers/specs/2026-12-19-indentation-and-imports-design.md](../specs/2026-12-19-indentation-and-imports-design.md)

## Global Constraints

- Java 21. Verify with `./mvnw clean verify` from the root.
- Exactly four spaces per level. Tabs in leading whitespace are errors.
- No compatibility mode, aliases, wildcard imports, re-exports or formatter.
- `Lexer.scan` output changes only by dropping the `end` keyword.
- An import never causes a file to be read.
- Never suggest or reveal a private helper from another resource.
- Example programs keep the same behavior and responses.
- Follow [the documentation workflow](../../contributing.md). Update docs with the behavior.
- Tasks 1–4 are change 1, tasks 5–8 are change 2. The full build must pass after tasks 4 and 8. Between those points, the named module tests must pass.

## Review Focus

1. Old source that still has `end` lines: a JGL001 error on the first `end` line, never a crash or silent acceptance. (Task 2)
2. Whitespace-only lines, including ones with tabs or trailing at end of file: ignored, because editors create them constantly. (Task 1)
3. Two missing imports in one endpoint: the quick fix for the first is still offered, although the second error appears after it is applied. (Task 7)
4. An import path with the wrong letter case, such as `./lib/Labels`: JGL205 with the correct path on every platform, including case-insensitive macOS disks. (Task 5)
5. An imported name shadowed by an endpoint input or local: the local wins, and the import is reported as unused. (Task 6)

## File Map

| File | Responsibility |
| --- | --- |
| `interpreter/…/Layout.java` (new) | Turn source into parser tokens, enforce indentation |
| `interpreter/…/ImportPath.java` (new) | Validate, resolve and spell import paths |
| `interpreter/…/Parser.java`, `Lexer.java`, `Ast.java` | Block markers, import lines, block boundaries |
| `interpreter/…/Symbols.java`, `ResourceChecker.java`, `Program.java` | Visibility, import linking, unused imports |
| `interpreter/…/SourceError.java`, `SemanticModel.java` | Repair line, `IMPORT` references |
| `analysis/…/Importables.java` (new) | Find importable names without a successful check |
| `analysis/…/StaticAnalysis.java`, `SemanticTools.java`, `AnalysisReport.java` | Impact, completion, `error.import` |
| `project/…/Sources.java` | Scaffold syntax, raw source reading for completion |
| `lsp/…/TextDocumentService.java`, `Workspace.java` | Quick fixes and completion |

Java paths below omit `src/main/java/com/kerosenelabs/jingle/` and the matching test prefix.

## Before Task 1

- [ ] **Confirm the worktree is clean.** The maintainer must first commit or set aside the existing edits to examples, tests, docs and `JavaBinding`. Stop if `git status --short` shows anything except `docs/superpowers/`.
- [ ] **Branch and record ownership.** Run `git switch -c indentation-blocks`. Add an in-progress row to `docs/implementation.md` giving Claude the lead on indentation and imports, with a link to the spec. Note in L3 that the remaining grammar work stays with Codex.
- [ ] **Save baseline responses.** Run `./mvnw clean verify`, then copy `cli/target/jingle.jar` to the scratch directory. Save the status and body for each request below.

| Project | Requests |
| --- | --- |
| analysis | `/api/greetings/Ada` |
| catalog | `/api/health`, `/api/reports/Ada` |
| greeting | `/api/health`, `/api/greetings/Ada?visits=2`, `/api/greetings/Ada?visits=0` |
| java-library (through `start.sh eval`) | `/api/names/Ada`, `/api/names/slow` |
| numbers | `/api/numbers/7`, `/api/numbers/-7`, `/api/numbers/x` |
| people | `/api/people?empty=true`, `/api/people?empty=false` |
| reverse (after `jingle install`) | `/api/reversals/reverse/Ada` |
| tags | `/api/tags?left=a&right=b`, `/api/tags?left=&right=b` |

`store` has only write routes. The HTTPS tests cover it.

- [ ] **Commit** the spec, this plan and the board row: `git commit -m "Plan indentation blocks and imports"`.

---

## Change 1: indentation

### Task 1: Layout pass

**Files:** Create `interpreter/…/Layout.java`. Modify `interpreter/…/Lexer.java`. Test `interpreter/…/LayoutTest.java`.

**Interfaces:**
- Consumes: `Lexer.scan(String source, String file)`.
- Produces: `static List<Token> Layout.of(String source, String file)`, package-private, and `Kind.INDENT`, `Kind.DEDENT`.

Token rules:

- Drop comments. Keep `NEWLINE` and `EOF`.
- `INDENT` and `DEDENT` have empty text and the line and column of the next real token. At end of file they use the position of `EOF`.
- At end of file, emit a zero-length `NEWLINE` if the last line lacks one, then every open `DEDENT`, then `EOF`.

- [ ] **Step 1: Write failing tests.** Use a helper `shape(String)` that joins token kinds or text, with `>` for `INDENT`, `<` for `DEDENT` and `;` for `NEWLINE`, separated by spaces and omitting `EOF`.

```java
@Test void marksNestedBlocksAndClosesThemAtEndOfFile() {
    assertEquals("if a ; > return b ; < else ; > return c ; <", shape("if a\n    return b\nelse\n    return c"));
}

@Test void ignoresBlankAndCommentLinesAtAnyDepth() {
    assertEquals("if a ; ; ; > return b ; ; <", shape("if a\n\t\n  # note\n    return b\n \t"));
}

@ParameterizedTest @ValueSource(strings = {"\n", "\r\n", "\r"})
void acceptsEveryLineEnding(String line) {
    assertEquals("if a ; > return b ; <", shape("if a" + line + "    return b" + line));
}

@Test void placesDedentsAtTheNextToken() {
    var dedent = Layout.of("if a\n    return b\n\nelse", "x.jgl").stream()
            .filter(t -> t.kind() == Kind.DEDENT).findFirst().orElseThrow();
    assertEquals(List.of(3, 0), List.of(dedent.line(), dedent.column()));
}
```

Add a parameterized test, `rejects(source, line, column, length, message)`, that asserts code JGL003 and the one-based span:

| Source | Span | Message |
| --- | --- | --- |
| `if a\n      return b` | 2:1, 6 | `Expected 4 spaces before this statement, found 6.` |
| `if a\n        return b` | 2:1, 8 | `Expected 4 spaces before this statement, found 8.` |
| `if a\nreturn b` | 2:1, 0 | `Expected 4 spaces before this statement, found 0.` |
| `let a\n    let b` | 2:1, 4 | `Expected 0 spaces before this statement, found 4.` |
| `  let a` | 1:1, 2 | `Expected 0 spaces before this statement, found 2.` |
| `if a\n\treturn b` | 2:1, 1 | `Use spaces for indentation, not tabs.` |
| `if a` | 1:5, 0 | `Add a body indented 4 spaces under this line.` |

- [ ] **Step 2: Run** `./mvnw -pl interpreter test -Dtest=LayoutTest`. Expect a compilation failure because `Layout` doesn't exist.

- [ ] **Step 3: Implement `Layout.of`.** Process each line that has a non-comment token:

```text
opens    = previous line's first token is one of
           web resource type function endpoint for if else match on,
           or its first two tokens are: import java
expected = level + (opens ? 4 : 0)
found    = column of the line's first token

tab in the line's leading whitespace   -> JGL003
opens and found != expected            -> JGL003
not opens and found > level            -> JGL003
found % 4 != 0                         -> JGL003
opens                                  -> emit INDENT
otherwise                              -> emit (level - found) / 4 DEDENTs
level = found
```

Read leading whitespace from the source split on `\r\n|\r|\n`, since tokens don't carry it. Build the error token with that whitespace as its text, so the existing `SourceError` length is correct.

- [ ] **Step 4: Run** the same command. Expect PASS.
- [ ] **Step 5: Commit** `git commit -m "Add an indentation layout pass"`.

### Task 2: Parse indented blocks and convert Jingle files

**Files:** Modify `Parser.java`, `Lexer.java`, `Ast.java`, `SemanticModel.java` in `interpreter/…`, every `.jgl` file in `docs/examples` and `fixtures`, `spec/v0.ebnf`, and all interpreter tests.

**Interfaces:**
- Consumes: `Layout.of`.
- Produces: `Definition`, `Endpoint` and `Loop` each gain a final `Token boundary`. `end` (or `Loop.last`) is the last real token of the declaration. `boundary` is its closing `DEDENT`. For a shared value, both are the last token of its expression.

- [ ] **Step 1: Convert the `.jgl` files.** Delete every line matching `^\s*end\s*$`. Existing indentation is already four spaces. Review the diff and confirm it contains only deletions.
- [ ] **Step 2: Convert the embedded sources in interpreter tests** (`ProgramTest`, `ProjectTest`, `ArrayTest`, `WriteTest`, `JavaBindingTest`). Remove `end`, and indent one-line sources such as `"endpoint GET \"/known\"\nallow public\n…"`. `JavaBindingTest` slices source at the last `end`, so rewrite that helper to use the whole indented body. Keep each test's original intent and error code. Replace tests for a missing `end` with the JGL003 missing-body case.
- [ ] **Step 3: Add failing parser tests** to `ProgramTest`.

```java
@Test void rejectsAnOldTerminatorWhereItAppears() {
    var error = assertThrows(SourceError.class, () -> Program.parse("""
            endpoint GET "/"
                allow public
                return {} with 200
            end
            """));
    assertEquals("JGL001", error.diagnostic().code());
    assertEquals(4, error.diagnostic().line());
}

@Test void allowsEndAsAName() {
    var app = Program.parse("""
            endpoint GET "/{end}"
                allow public
                accepts end as Text from path
                return {"end": end} with 200
            """);
    assertEquals(Map.of("end", "x"), app.get("/api/x").body());
}
```

Add `rejectsTerminalStatementsMovedAcrossABlock`. Start from one valid program with a function, a `for each`, a nested `if`/`else` and a `match`. Move each `return` and `add` one level in, then one level out. Assert that every variant throws `SourceError`.

Add `keepsLocalsVisibleUntilTheNextToken`. In a function followed by a blank line and another function, assert that a local's `visibility` ends at the start of the second `function` keyword, and that the first function's `extent` ends with its `return` expression.

- [ ] **Step 4: Run** `./mvnw -pl interpreter test`. Expect failures that mention the missing `end`.
- [ ] **Step 5: Implement.**
  - Build parser tokens with `Layout.of`. Remove `end` from `KEYWORDS`.
  - Add `private void open()` and `private Token close()`. They consume `INDENT` and `DEDENT`. `close()` fails with JGL001 `Expected the end of this block.`
  - Use them in all ten block forms. A function's and a Java import's `accepts` lines are inside its block. `else` follows the `if` body's `DEDENT`.
  - `skipBody()` starts inside an open block and skips to its matching `DEDENT`, counting nested markers instead of keywords.
  - `previousLineEnd()` skips `NEWLINE`, `INDENT` and `DEDENT`.
  - `SemanticModel` uses `end` for extents and `boundary` for visibility.
- [ ] **Step 6: Update `spec/v0.ebnf`.** Add `indent` and `dedent` terminals with the four-space rule, replace each `"end", line` with them, and rewrite the header comment.
- [ ] **Step 7: Run** `./mvnw -pl interpreter test`. Expect PASS.
- [ ] **Step 8: Run** `grep -rnE '^\s*end\s*$' docs/examples fixtures interpreter/src`. Expect no output.
- [ ] **Step 9: Commit** `git commit -m "Replace end with indentation in the interpreter and examples"`.

### Task 3: Convert the remaining modules

**Files:** Modify `project/…/Sources.java`, `lsp/…/TextDocumentService.java`, `editors/zed/languages/jingle/config.toml`, and the tests `SourcesTest`, `StaticAnalysisTest`, `WebUiTest`, `CliIT`, `LanguageServerIT`, `JavaLibraryIT`, `McpIT`.

**Interfaces:** Consumes the syntax from task 2. Produces no new API.

- [ ] **Step 1: Convert test sources** as in task 2. Two patterns need care:
  - `.replace("end", "    has …\nend")` in `LanguageServerIT` and `McpIT` becomes appending `"    has …\n"`.
  - `LanguageServerIT`'s first document starts with a two-space `let`. Move it to column 1 and subtract two from its expected columns, so it still tests JGL108 and lexical tokens.
- [ ] **Step 2: Add failing tests.**
  - `SourcesTest.scaffoldsIndentedResources`: `Sources.addResource(project, "Customer")` writes exactly:

```text
resource Customer
    endpoint GET "/"
        allow public
        return {} with 200
```

  - `LanguageServerIT`: completion on a whitespace-only line inside an endpoint offers that endpoint's input. Keyword completion doesn't contain `end`.
  - `CliIT`: `jingle new` followed by `jingle add resource` creates a project that passes `check`.
- [ ] **Step 3: Run** `./mvnw clean verify`. Expect failures in scaffolding and completion.
- [ ] **Step 4: Implement.** Update the `addResource` template. Remove `end` from the keyword list in `completion`. Set `hard_tabs = false` in the Zed config.
- [ ] **Step 5: Update positions in tests.** In `CliIT`, the analysis example's call moves from `17:32` to `15:32`.
- [ ] **Step 6: Run** `./mvnw clean verify`. Expect BUILD SUCCESS.
- [ ] **Step 7: Commit** `git commit -m "Use indentation in scaffolding, tools and tests"`.

### Task 4: Document indentation

**Files:** Modify `README.md`, `docs/reference.md`, `getting-started.md`, `resources.md`, `java.md`, `ui.md`, `zed.md`, `analysis.md`, `contributing.md`, `v1.md`, `implementation.md`.

- [ ] **Step 1: Update prose and snippets.** In the reference, replace "Indentation is cosmetic" with the eight rules from the spec and add a JGL003 row: `Indent with exactly four spaces per level.` Change the language contract and every proposed program in `v1.md`. In `zed.md`, add the new field at the end of the type.
- [ ] **Step 2: Update positions** and run each command:

| Document | Old | New |
| --- | --- | --- |
| `analysis.md`, greeting | `7:9` | `6:9` |
| `analysis.md`, greeting | `17:32` | `15:32` |
| `analysis.md`, tag | `18:18` | `15:18` |

- [ ] **Step 3: Compare responses** with the saved baseline. Expect identical status and body for every request.
- [ ] **Step 4: Run** `./mvnw clean verify` and `./jingle check fixtures/invalid/unknown-name.jgl`. Expect BUILD SUCCESS, then JGL108 at `4:22` with exit code 1.
- [ ] **Step 5: Check the Zed adapter** in Zed: pressing Tab inserts four spaces and highlighting works. If Zed isn't available, record that this wasn't checked on the board.
- [ ] **Step 6: Commit** `git commit -m "Document indentation blocks"`. Change 1 is ready for review.

---

## Change 2: imports

Start from change 1 with `git switch -c explicit-imports`.

### Task 5: Parse, resolve and enforce imports

**Files:** Create `interpreter/…/ImportPath.java`. Modify `Parser.java`, `Symbols.java`, `ResourceChecker.java`, `Program.java`, `SourceError.java`, `Ast.java`. Test `ImportPathTest.java`, `ImportTest.java`, `ProjectTest.java`, `SourcesTest.java`. Convert the catalog and reverse examples and the `response-fields` fixture.

**Interfaces:**
- Produces:
  - `record Ast.Import(Token name, Token path) {}`
  - `static String ImportPath.resolve(Token path, String text, String from)` returns a source key such as `resources/reports/lib/labels.jgl`, or throws JGL205. `text` is the decoded string.
  - `static String ImportPath.spelling(String from, String target)` returns the one valid path.
  - `String SourceError.importLine()` returns the complete line to add, or null.
  - `Set<String> Symbols.visible(Set<String> locals, String file)` replaces `visible(Set<String>)`.

- [ ] **Step 1: Write failing `ImportPathTest` cases** from `resources/reports/report.jgl`.

| Input | Result |
| --- | --- |
| `./lib/labels` | `resources/reports/lib/labels.jgl` |
| `types/status` | `types/status.jgl` |
| `resources/orders/types/total` | `resources/orders/types/total.jgl` |
| `resources/reports/lib/labels` | JGL205 containing `"./lib/labels"` |
| `../orders/order`, `/types/status`, `types\status`, `types//status`, `types/./status`, `./lib/labels.jgl`, `./`, empty | JGL205 |

Also assert `spelling("resources/reports/lib/labels.jgl", "resources/reports/service.jgl")` equals `resources/reports/service`.

- [ ] **Step 2: Write failing `ImportTest` cases** using `ResourceChecker` with in-memory sources. Each asserts the code, file, token span and, where listed, `importLine()`.

| Test | Expected |
| --- | --- |
| `usesImportedHelpersValuesAliasesAndTypes` | Evaluates to 200 |
| `importsTypesOwnedByAnotherResource` | Evaluates to 200 |
| `suggestsTheLineForAnUnimportedHelper` | JGL108, `import label from "./lib/labels"` |
| `suggestsTheLineForAnUnimportedType` | JGL203, `import Summary from "./types/summary"` |
| `neverRevealsAnotherResourcesHelper` | JGL108, null line, name absent from candidates |
| `rejectsImportingAnotherResourcesHelper` | JGL205, `Helpers are private to their resource.` The same result whether or not the name exists. |
| `rejectsMissingFilesAndNames` | JGL205 |
| `correctsLetterCase` (`./lib/Labels`) | JGL205 containing `"./lib/labels"` |
| `rejectsImportingAnImportedName` | JGL205 naming the declaring file |
| `rejectsImportingAResource` | JGL205 |
| `rejectsDuplicateImportsAndLocalCollisions` | JGL110 |
| `rejectsImportsAfterADeclarationOrInsideAResource` | JGL001, `Put imports before the first declaration.` |
| `rejectsImportsInTypeFiles` | JGL001, `Type files cannot import names.` |
| `allowsFilesToImportFromEachOther` | Evaluates to 200 |
| `stillRejectsCircularValues` | JGL111 |
| `rejectsImportsInStandaloneSource` | JGL205 |

- [ ] **Step 3: Run** `./mvnw -pl interpreter test -Dtest='Import*Test'`. Expect a compilation failure.
- [ ] **Step 4: Implement.**
  - Parse leading `import NAME from "PATH"` lines before the first declaration, stopping at `import java`. `startsResource()` must look past them without moving the cursor.
  - `ResourceChecker` records every loaded file. In `check()`, for each scope: link imports, then run `checkAll()`. Move `checkAll()` out of `definition()`, because type imports need every resource loaded.
  - `Program.parseFiles` links imports through the same code, using its source names as paths.
  - `Symbols.resolve` checks visibility before its cache. A name is visible if it is declared in the reference's file or imported there. Otherwise throw JGL108, with `importLine()` when this resource declares it elsewhere.
  - Response types use the same per-file visibility and throw JGL203.
  - Check privacy from the path before looking up the name, so the error reveals nothing.
  - When a path or name is wrong but that name is importable from another file, include the correct line in the JGL205 message and `importLine()`.
- [ ] **Step 5: Add imports to example and fixture sources.**

| File | Lines, followed by one blank line |
| --- | --- |
| `catalog/…/health.jgl` | `import Status from "types/status"` |
| `catalog/…/report.jgl` | `import label from "./lib/labels"`, `import Summary from "./types/summary"` |
| `reverse/…/reversal.jgl` | `import Result from "types/result"` |
| `fixtures/invalid/response-fields/…/report.jgl` | `import Summary from "types/summary"` |

- [ ] **Step 6: Add imports to multi-file test sources** in `ProjectTest` and `SourcesTest`, for example `import decorate from "./c"`. Add a `SourcesTest` case where an unsaved helper buffer is imported, and one where a symlinked helper still fails with JGL202.
- [ ] **Step 7: Run** `./mvnw -pl interpreter,project -am test`. Expect PASS.
- [ ] **Step 8: Commit** `git commit -m "Require imports across Jingle files"`.

### Task 6: Unused imports and analysis

**Files:** Modify `Symbols.java`, `ResourceChecker.java`, `Program.java`, `Ast.java`, `SemanticModel.java`, and `StaticAnalysis.java`, `SemanticTools.java`, `AnalysisReport.java` in `analysis/…`. Test `ImportTest`, `StaticAnalysisTest`, `CliIT`, `McpIT`.

**Interfaces:**
- Consumes: `Ast.Import`, `SourceError.importLine()`.
- Produces: `Relation.IMPORT`. Its `from` is the importing resource, or null for embedded sources without one. Its `at` is the imported name. `Ast.Scope` gains `List<LinkedImport> imports`, where `record LinkedImport(Token name, Token declaration) {}`.

- [ ] **Step 1: Write failing tests.**
  - `ImportTest.reportsUnusedImports`: JGL206 on the imported name, message `Unused import 'label'.`
  - `ImportTest.reportsAnImportShadowedByAnInput`: JGL206, with no other error.
  - `ImportTest.keepsEndpointFailuresAheadOfUnusedImports`: an unresolved name in one file hides JGL206 in that file only. An unused import in a second resource is still in `failures()`.
  - `ImportTest.keepsNavigationForUnusedImports`: `linkedModel()` is not null when JGL206 and response mismatches are the only failures.
  - `StaticAnalysisTest.tracksImportsWithoutCountingThemAsUses`: `label` has one `IMPORT` and one `CALL` reference, incoming calls don't include the import, and a helper imported only by an unused helper still gets JGL301.
  - `StaticAnalysisTest.renamesImports`: renaming `label` edits the declaration, import and call. Renaming it to a name already visible in the importing file is refused.
  - `StaticAnalysisTest.completesOnlyVisibleNames`: an unimported helper or type isn't offered.
  - `CliIT` and `McpIT`: a missing import returns `error.import` with the complete line from `check --json`, `check_project` and `check_changes`.
- [ ] **Step 2: Run** `./mvnw -pl interpreter,analysis -am test`. Expect failures for the missing behavior.
- [ ] **Step 3: Implement.**
  - Mark an import as used when `resolve` or a response type uses it. After linking every endpoint, add JGL206 for the rest. Skip files that have a failure where `field()` is null.
  - Treat JGL206 as fully linked when deciding whether to attach `linkedModel`.
  - `StaticAnalysis` adds `IMPORT` references only to `uses`, not to dependencies, initializers or `byFile`.
  - `SemanticTools.complete` offers top-level names declared or imported in the file. Delete `resourceOf` if nothing else uses it.
  - `AnalysisReport.failure` adds `import`. `use` accepts a null `from`.
- [ ] **Step 4: Run** the same command. Expect PASS.
- [ ] **Step 5: Commit** `git commit -m "Track imports in diagnostics and analysis"`.

### Task 7: Editor support

**Files:** Create `analysis/…/Importables.java`. Modify `project/…/Sources.java`, `lsp/…/TextDocumentService.java`, `lsp/…/Workspace.java`. Test `ImportablesTest`, `SourcesTest`, `LanguageServerIT`.

**Interfaces:**
- Consumes: `ImportPath.spelling`, which becomes public with its class, and `SourceError.importLine()`.
- Produces:
  - `static Map<String, String> Sources.texts(Path root, Map<String, String> documents)` reads `.jgl` files under `resources/` and `types/` with buffers overlaid. It skips symlinks and doesn't check anything.
  - `record Importables.Candidate(String name, String path) {}`
  - `static List<Candidate> Importables.of(Map<String, String> texts, String file)`

- [ ] **Step 1: Write failing tests.**
  - `ImportablesTest`: finds functions, values, Java aliases and types, spells each path for the importing file, excludes other resources' helpers and the file's own names, and works when the importing file is unfinished.
  - `LanguageServerIT`, missing import: the code action is titled `Import 'label' from './lib/labels'` and inserts the line after existing imports, or before the first declaration followed by a blank line.
  - `LanguageServerIT`, two missing imports in one endpoint: the first fix is still offered.
  - `LanguageServerIT`, unused import: `Remove unused import 'label'` deletes the whole line.
  - `LanguageServerIT`, completion: `import la` offers `label`. `import label from "` offers `./lib/labels`.
  - `LanguageServerIT`, navigation: go to definition and find references work from the import line.
  - Run the insertion and removal cases with CRLF source and a file without a final newline.
- [ ] **Step 2: Update existing positions.** In the catalog report, zero-based line 4 becomes 7. Where a test counts `label` references, add the import.
- [ ] **Step 3: Run** `./mvnw clean verify`. Expect the new tests to fail.
- [ ] **Step 4: Implement.**
  - `Importables` scans tokens for top-level declarations instead of parsing, so it works on broken files.
  - Import fixes skip the existing preview comparison. The checker already supplied the exact line, and the preview would reject a fix that reveals the next error. Keep the preview for spelling fixes.
  - Insert the file's own line ending.
  - Complete import lines before the generic `from` rule, which offers `path` and `query`.
- [ ] **Step 5: Run** `./mvnw clean verify`. Expect BUILD SUCCESS.
- [ ] **Step 6: Commit** `git commit -m "Support imports in the language server"`.

### Task 8: Document imports and verify

**Files:** Modify `spec/v0.ebnf`, `README.md`, `docs/reference.md`, `getting-started.md`, `resources.md`, `java.md`, `zed.md`, `analysis.md`, `contributing.md`, `v1.md`, `implementation.md`.

- [ ] **Step 1: Update the grammar.** Add `jingleImport = "import", name, "from", string, line ;` at the start of `file`, `resourceFile` and `helperFile`.
- [ ] **Step 2: Update the reference.** Add an imports section with the path table, visibility, privacy and standalone-file rules. Replace the statements that types and helpers are visible without imports. Document `error.import`. Update JGL108 and JGL203, and add:

| Code | Repair |
| --- | --- |
| JGL205 | Import a declared name using the path shown in the error. |
| JGL206 | Remove the unused import. |

- [ ] **Step 3: Update guides and proposals.** Add imports to multi-file snippets, including the JSON source in `resources.md` and the programs in `v1.md`. Show a missing-import error and its repair in `resources.md`.
- [ ] **Step 4: Update positions.** `report.jgl:5:26` becomes `8:26` in `analysis.md` and `contributing.md`. Re-run the README's JGL204 example and paste its actual position. Run every documented `--at` command.
- [ ] **Step 5: Check the whole change.**
  - `./mvnw clean verify` gives BUILD SUCCESS.
  - Every project in `docs/examples` passes `./jingle check`.
  - Responses match the saved baseline.
  - `grep -rnE '^\s*end\s*$' docs README.md fixtures --include='*.md' --include='*.jgl'` finds nothing outside `docs/superpowers`.
  - `./jingle new` followed by `./jingle add resource` in the scratch directory passes `check`.
- [ ] **Step 6: Update the board.** Move the row to delivered capabilities with its proof commands. Mark the spec implemented.
- [ ] **Step 7: Commit** `git commit -m "Document explicit imports"`. Change 2 is ready for review.
