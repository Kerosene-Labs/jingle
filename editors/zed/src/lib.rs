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
        let command = binary
            .and_then(|binary| binary.path)
            .or_else(|| worktree.which("jingle"))
            .ok_or("Install jingle on PATH or set lsp.jingle.binary.path in Zed settings")?;
        Ok(zed::Command {
            command,
            args: vec!["lsp".into()],
            env: Default::default(),
        })
    }
}

zed::register_extension!(Jingle);
