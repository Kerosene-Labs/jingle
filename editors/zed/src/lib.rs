use zed_extension_api::{self as zed, settings::LspSettings, LanguageServerId};

struct Jingle;

impl zed::Extension for Jingle {
    fn new() -> Self {
        Self
    }

    fn language_server_command(
        &mut self,
        id: &LanguageServerId,
        worktree: &zed::Worktree,
    ) -> zed::Result<zed::Command> {
        let binary = LspSettings::for_worktree(id.as_ref(), worktree)?.binary;
        let args = binary
            .as_ref()
            .and_then(|b| b.arguments.clone())
            .unwrap_or_else(|| vec!["lsp".into()]);
        let env: Vec<(String, String)> = binary
            .as_ref()
            .and_then(|b| b.env.clone())
            .map(|vars| vars.into_iter().collect())
            .unwrap_or_default();
        let command = binary
            .and_then(|b| b.path)
            .or_else(|| worktree.which("jingle"))
            .ok_or("Install jingle on PATH or set lsp.jingle.binary.path in Zed settings")?;
        Ok(zed::Command { command, args, env })
    }
}

zed::register_extension!(Jingle);
