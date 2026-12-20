# Editor Setup (Zed & IntelliJ)

Jingle ships a built-in Language Server Protocol implementation (`jingle lsp`) that powers diagnostics, semantic highlighting, completion, signature help, hover, go-to-definition, find-references, call hierarchy, quick fixes, and rename.

## Install in Zed

1. [Build Jingle](getting-started.md#build-once) and verify `./jingle --version`. Make sure `jingle` is on your `PATH`, for example:
   ```sh
   ln -s "$PWD/jingle" "$HOME/.local/bin/jingle"
   ```
2. With Rust installed via `rustup`, open Zed's command palette, run **zed: install dev extension**, and select [`editors/zed/`](../editors/zed/). (See [Zed's extension guide](https://zed.dev/docs/extensions/developing-extensions).)
   The thin Rust extension only locates the launcher and starts `jingle lsp`—all language intelligence runs in Java.
3. Open this repository (its [`.zed/settings.json`](../.zed/settings.json) is already configured). For another workspace, add:

```json
{
  "languages": {
    "Jingle": { "semantic_tokens": "full" }
  }
}
```

If Zed cannot find `jingle` on your `PATH`, specify the launcher path explicitly:

```json
{
  "lsp": {
    "jingle": {
      "binary": { "path": "/absolute/path/to/jingle/jingle" }
    }
  }
}
```

Open [`greeting.jgl`](examples/greeting/resources/greetings/greeting.jgl): the status bar should display **Jingle**, with full semantic coloring even while editing an incomplete line.

## Using the language server

After rebuilding `jingle.jar`, run **editor: restart language server** in Zed. Open a project root (containing `resources/` and optional `types/`) for cross-file features.

| Feature | What it does |
| --- | --- |
| **Hover & Go to Definition** | Shows typed signatures and jumps to helpers, types, or `Summary` fields (even from JSON response keys). |
| **Live diagnostics** | Flags typos (`JGL108`), bad import paths (`JGL205`), unused imports (`JGL206`), and missing/wrong response fields (`JGL204`) with related locations. |
| **Quick fixes** | Adds missing imports, fixes wrong import paths/names, deletes unused imports, and repairs unique typos—without touching disk. |
| **Completion** | Lists valid helper/type names after `import`, canonical paths inside quotes (including unsaved files), and in-scope symbols. |
| **Signature help** | Highlights the active parameter in calls like `combine(a, b)`. |
| **Workspace symbols & Call hierarchy** | Searches declarations across the project and traces callers/callees. |
| **Rename** | Updates declarations, import lines, path placeholders, and typed `200` keys safely (requires a clean, error-free project check). |

If only response shapes fail (`JGL204`), navigation still works against the latest index. Incomplete syntax or unresolved names fall back gracefully to lexical tokens, contextual completions, and signature help while discarding stale bindings.

## IntelliJ IDEA setup

Configure a stdio language server in IntelliJ IDEA:

- **Command:** absolute path to `jingle` (or `java -jar /path/to/jingle.jar`)
- **Arguments:** `lsp`
- **File pattern:** `*.jgl`
- **Runtime:** Java 21

After rebuilding, select **Jingle** under **Language Services** in the status bar and restart the server.

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| Status bar shows **Plain Text** | Confirm the file ends in `.jgl` and the Jingle Zed extension is installed. |
| **Jingle** shown, but no colors | Check `"semantic_tokens": "full"` in Zed settings, inspect Zed's LSP logs, and verify `jingle --version`. |
| Running `jingle lsp` shows a blank terminal | Expected—it waits for JSON-RPC frames over stdio. Press `Ctrl+C` to exit. |

## Implementation & verification

[`LanguageServer.java`](../lsp/src/main/java/com/kerosenelabs/jingle/lsp/LanguageServer.java) speaks JSON-RPC over stdio with UTF-8 byte lengths, zero-based UTF-16 positions, and full-document sync. It overlays unsaved buffers on saved project files without running endpoints or opening ports.

- [`LanguageServerIT`](../cli/src/test/java/com/kerosenelabs/jingle/LanguageServerIT.java) tests the packaged CLI end-to-end without requiring Zed or Rust.
- To rebuild the Zed WASM adapter separately (requires `wasm32-wasip2`):

```sh
cd editors/zed
cargo build --locked --release --target wasm32-wasip2
```

This produces `target/wasm32-wasip2/release/jingle_zed.wasm` (loaded by Zed as `extension.wasm`). Local verification used Zed 1.31.0 on macOS.
