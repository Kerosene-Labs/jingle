# Edit Jingle in Zed

Open [greeting.jgl](examples/greeting/resources/greetings/greeting.jgl) in this project after installing the extension. The status bar should say **Jingle**. Keywords, strings, numbers, types, variables, comments, booleans and `+` receive colors from your theme. Try editing a string before saving. Highlighting works while the program is incomplete.

## Install from a checkout

1. [Build Jingle](getting-started.md#build-once) and verify `./jingle --version`. The extension looks for `jingle` on PATH. A link in an existing PATH directory works, for example `ln -s "$PWD/jingle" "$HOME/.local/bin/jingle"` from the root if that directory exists and the name is free. Alternatively set the absolute path below.
2. With Rust installed via rustup, use **zed: install dev extension** in the command palette and choose [editors/zed](../editors/zed/). This is the directory with `extension.toml`. See [Zed’s development setup](https://zed.dev/docs/extensions/developing-extensions). The small Rust extension only locates the launcher and starts `jingle lsp`. The lexer, interpreter and language server all run in Java.
3. Open this repository as a folder in Zed. Its [project settings](../.zed/settings.json) already enable full semantic tokens for Jingle. In another workspace, merge the following entry into its `.zed/settings.json` or your personal Zed settings.

```json
{
  "languages": {
    "Jingle": { "semantic_tokens": "full" }
  }
}
```

If Zed cannot find the command in your shell environment, add the following top-level setting with the absolute path to the executable **launcher**. The extension supplies the argument `lsp`.

```json
{
  "lsp": {
    "jingle": {
      "binary": { "path": "/absolute/path/to/jingle/jingle" }
    }
  }
}
```

## Use the language server

After rebuilding the JAR, focus a `.jgl` editor and run **editor: restart language server** from the command palette. Open the [catalog](examples/catalog/) as a folder or open this repository and navigate to [report.jgl](examples/catalog/resources/reports/report.jgl).

- Hover over `label(name)` to see the typed signature. Jump to its definition in `lib/labels.jgl`. On the JSON key `"label"`, the definition is the typed field in `types/summary.jgl`.
- In `types/summary.jgl`, add `has active as Boolean` at the end of the type. The server reports a missing field in the report endpoint. Clients that support related locations can jump to the new declaration. Try jumping from `label(name)` to the helper while the field is still missing. Undo the edit.
- Change `name` to `nmae` in the call without saving. JGL108 identifies the typo. The server offers a quick fix if it can verify the repair. Undo the change or apply the fix to clear the diagnostic.
- In [report.jgl](examples/catalog/resources/reports/report.jgl), delete the `import label` line without saving. JGL108 appears on `label(name)`. Apply the quick fix **Import 'label' from './lib/labels'** to add the line back. If a file lacks two imports, the server may show one error at a time. After you apply the first fix, the next missing import appears with its own fix.
- Change `./lib/labels` to `./lib/Labels`. JGL205 appears on the path, and the quick fix **Use './lib/labels'** repairs it. Undo that, then change the imported name to `lable`. JGL205 suggests `label`, and **Replace 'lable' with 'label'** repairs it. Undo that, then replace the call `label(name)` with `name`. JGL206 marks the import as unused, and **Remove unused import 'label'** deletes the line. None of these fixes writes to disk.
- On an import line, request completion after `import` to see the names the file can import, which are helpers from its own resource and, in a resource definition, types from anywhere in the project. Another resource's helpers are never offered. Inside the quotes, completion lists the paths for the name on that line. Some editors do not open the list when you type `"`. Invoke completion by hand if it does not appear. Completion also includes names and paths from unsaved files.
- Use go to definition or find references on an imported name. Both follow the import to the declaration. References include the import line itself. Rename needs a project that checks without errors, so an unused import turns it off until you remove the line.
- In [tag.jgl](examples/tags/resources/tags/tag.jgl), request signature help after the comma in `combine(a, b)`. It highlights `second as Text` even if you delete the second argument.
- Search for `label` with workspace symbols. Open projects include checked sibling files. Inspect references or a call hierarchy, request completions, open the symbol outline or rename a binding. The available UI actions depend on the editor. A rename must preserve binding identity. Resource names and endpoint templates require manual file or route changes.
- If only the response shapes fail, navigation still follows the current bindings. Renames require a passing check. An unresolved name or incomplete syntax can limit the editor to lexical highlighting, contextual completions and signature help. The server discards stale bindings on each edit.

For IntelliJ IDEA, configure a stdio language server with the absolute launcher path, argument `lsp`, and filename pattern `*.jgl`. Use a Java 21 runtime. After rebuilding, choose **Jingle** in the status bar’s **Language Services** menu and restart that server. Both editors share [the CLI's analysis](analysis.md).

## Troubleshooting

- **Plain Text** means the extension has not claimed the file. Check that its suffix is `.jgl` and that the Jingle extension is installed. Zed’s [language extension guide](https://zed.dev/docs/extensions/languages) describes suffix registration.
- **Jingle with no colors** means you should check the [semantic token setting](https://zed.dev/docs/semantic-tokens), the Jingle server in Zed’s language server logs and `jingle --version` in the same environment. Restart the language server after rebuilding the JAR or changing its path.
- **A blank terminal after `jingle lsp`** is expected. Only an LSP client should start that command. Use Ctrl+C to leave a manual session.

## Implementation and verification

[LanguageServer.java](../lsp/src/main/java/com/kerosenelabs/jingle/lsp/LanguageServer.java) speaks JSON-RPC over stdio with UTF-8 byte lengths, zero-based UTF-16 positions and full-document sync. It publishes diagnostics, clears obsolete findings and serves full semantic tokens, completion, [signature help](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_signatureHelp), hover, definition, references, document and [workspace symbols](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_symbol), call hierarchy, quick fixes and rename. It never runs an endpoint or opens a listener.

Open documents inside a local workspace folder or `rootUri` can use a resource project. Jingle combines saved sibling sources with all unsaved buffers in that project. Full changes and saves refresh the index. Closing a buffer restores the saved version for other open documents. Outside a workspace or without a project, analysis uses the supplied buffer alone. For cross-file navigation open the project root, including `resources/` and any `types/` directory.

[LanguageServerIT](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java) starts the packaged CLI, edits unsaved documents, checks cross-file results and decodes the returned colors. The Maven build runs this test without Zed or Rust. To check the adapter separately, use Rust with the `wasm32-wasip2` target installed.

```sh
cd editors/zed
cargo build --locked --release --target wasm32-wasip2
```

The resulting `target/wasm32-wasip2/release/jingle_zed.wasm` is the extension binary. Zed loads it as `extension.wasm` in the extension directory. Local verification used Zed 1.31.0 on macOS with this binary and the project settings.
