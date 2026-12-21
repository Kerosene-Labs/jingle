# Jingle for VS Code

Syntax highlighting and full LSP support for `.jgl` files powered by `jingle lsp` (diagnostics, semantic tokens, CodeLens, inlay hints, folding ranges, document links, formatting, range formatting, hover, go-to-definition, references, rename, quick-fix code actions, call hierarchy, and completions).

## Build & Run Locally

```sh
cd editors/vscode
npm install
npm run compile
```

Open `editors/vscode` in VS Code and press **F5** to launch an Extension Development Host with `.jgl` support active.

## Configuration

| Setting | Default | Description |
| --- | --- | --- |
| `jingle.command` | `"jingle"` | Path to the `jingle` launcher (or `"java"`). |
| `jingle.args` | `["lsp"]` | Arguments to launch the stdio LSP server (for example, `["-jar", "/path/to/jingle.jar", "lsp"]`). |

Example `.vscode/settings.json` when running directly from a Jingle checkout:

```json
{
  "jingle.command": "java",
  "jingle.args": ["-jar", "/absolute/path/to/jingle/cli/target/jingle.jar", "lsp"]
}
```
