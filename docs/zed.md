# Highlight Jingle in Zed

Open [greeting.jgl](examples/greeting.jgl) in this project after installing the extension. The status bar should say **Jingle**. Keywords, strings, numbers, types, variables, comments, booleans and `+` receive colors from your theme. Try editing a string before saving. Highlighting works while the program is incomplete.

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

## Troubleshooting

- **Plain Text** means the extension has not claimed the file. Check that its suffix is `.jgl` and that the Jingle extension is installed. Zed’s [language extension guide](https://zed.dev/docs/extensions/languages) describes suffix registration.
- **Jingle with no colors** means you should check the [semantic token setting](https://zed.dev/docs/semantic-tokens), the Jingle server in Zed’s language server logs and `jingle --version` in the same environment. Restart the language server after rebuilding the JAR or changing its path.
- **A blank terminal after `jingle lsp`** is expected. Only an LSP client should start that command. Use Ctrl+C to leave a manual session.

## Implementation and verification

[LanguageServer.java](../lsp/src/main/java/com/kerosenelabs/jingle/lsp/LanguageServer.java) speaks JSON-RPC over standard input and output with UTF-8 byte lengths. It tracks only open buffers, uses full-document synchronization and serves `textDocument/semanticTokens/full` with UTF-16 positions. It uses the same [lexer](../interpreter/src/main/java/com/kerosenelabs/jingle/Lexer.java) as the checker. It never executes the program, binds a port or reads paths from document URIs. The server provides highlighting only. Run `jingle check` on the project directory for source diagnostics.

[LanguageServerIT](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java) starts the packaged CLI, edits an unsaved document and decodes the returned colors. The Maven build runs this test without Zed or Rust. To check the adapter separately, use Rust with the `wasm32-wasip2` target installed.

```sh
cd editors/zed
cargo build --locked --release --target wasm32-wasip2
```

The resulting `target/wasm32-wasip2/release/jingle_zed.wasm` is the extension binary. Zed loads it as `extension.wasm` in the extension directory. Local verification used Zed 1.31.0 on macOS with this binary and the project settings.
