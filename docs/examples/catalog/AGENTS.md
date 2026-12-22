# Jingle Application

This project is built with **Jingle** (`.jgl`). Read [.agents/skills/jingle/SKILL.md](.agents/skills/jingle/SKILL.md) before editing routes, types, persistent resources, or auth rules.

## Common commands

```sh
jingle check . --json          # Validate all .jgl files
jingle fmt .                   # Format canonically (4-space indent)
jingle inspect .               # Inspect routes, types, and models
jingle db-init .               # Create/verify database schema (SQLite by default)
jingle eval . /api/health      # Evaluate one request directly
jingle run . --port 0 --watch  # Serve HTTPS, /web, and /openapi.json with live reload
```

## Conventions

- Keep resources under `resources/<plural>/<singular>.jgl` with private helpers in `lib/` and types in `types/`.
- Endpoints and persistent `access` rules are authenticated by default; use `allow public` / `allow role "NAME"` on endpoints, or `access` (`has ...`, `public has ...`, `role "NAME" has ...`) on persistent resources.
- Use `jingle.toml` for app `name`, optional `[database]` JDBC settings (default: local `jingle.sqlite`), and `[dependencies]`.
- Always run `jingle check . --json` and `jingle fmt . --check` after editing `.jgl` files.
