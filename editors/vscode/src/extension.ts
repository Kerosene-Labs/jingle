import * as vscode from "vscode";
import {
  LanguageClient,
  LanguageClientOptions,
  ServerOptions,
  TransportKind,
} from "vscode-languageclient/node";

let client: LanguageClient | undefined;

function startClient(context: vscode.ExtensionContext): void {
  if (client) {
    return;
  }
  const config = vscode.workspace.getConfiguration("jingle");
  const command = config.get<string>("command", "jingle");
  const args = config.get<string[]>("args", ["lsp"]);

  const serverOptions: ServerOptions = {
    command,
    args,
    transport: TransportKind.stdio,
  };

  const clientOptions: LanguageClientOptions = {
    documentSelector: [{ scheme: "file", language: "jingle" }],
    synchronize: {
      fileEvents: vscode.workspace.createFileSystemWatcher("**/*.jgl"),
    },
  };

  client = new LanguageClient(
    "jingle",
    "Jingle Language Server",
    serverOptions,
    clientOptions
  );

  context.subscriptions.push(client);
  void client.start();
}

export function activate(context: vscode.ExtensionContext): void {
  if (vscode.workspace.isTrusted) {
    startClient(context);
  } else {
    context.subscriptions.push(
      vscode.workspace.onDidGrantWorkspaceTrust(() => startClient(context))
    );
  }
}

export function deactivate(): Thenable<void> | undefined {
  return client?.stop();
}
