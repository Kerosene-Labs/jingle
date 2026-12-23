# Chapter 8 — Database lifecycle

[Contents](README.md) · [Previous: Persistence](07-persistence.md) · [Next: Security](09-security.md)

The definition of a persistent resource is a schema contract. A deployed database is a separate piece of state with a history. Changing one should never silently destroy the other.

## 8.1 Initialization and configuration

A project with persistent resources needs an initialized compatible database before serving them. In the local SQLite workflow, the default project database is `jingle.sqlite` within the project directory. Pass an explicit path in development and tests so different experiments do not share data.

```sh
db="$(mktemp -d)/directory.sqlite"
./jingle db init docs/examples/directory --database "$db"
./jingle db status docs/examples/directory --database "$db"
```

`db-init` is the older shorthand for `db init`. Initialization is not data seeding. Establishing the schema and creating the application's first records are separate steps.

Applications can specify a JDBC URL and database settings in their project configuration. The deployment environment can supply `JINGLE_DATABASE_URL`, `JINGLE_DATABASE_USER` and `JINGLE_DATABASE_PASSWORD`. For an external database, provision the server, permissions, backup procedures and the required driver; lock dependencies and test the actual dialect. Do not assume every JDBC driver or schema operation is portable merely because JDBC is the interface.

Never commit database credentials, local databases or backups to a public repository.

## 8.2 Planning a change

A source change could add a field, change a type, or remove a resource. These are not equivalent operations for stored data. Jingle's schema synchronization is conservative: it applies supported safe changes, retains retired storage instead of implicitly dropping it, and does not promise to migrate arbitrary incompatible changes.

Use the plan first:

```sh
./jingle db sync docs/examples/directory --database "$db" --plan
```

Read the report before applying any plan. If an operation cannot be applied safely, design an explicit migration and validate it independently. A change that is easy in source may be expensive or destructive in storage. Avoid attempting to fix a schema mismatch by deleting a database.

A review should record the old and new contracts, expected rows affected, compatibility during rollout, a verified backup, a recovery strategy and the person authorized to proceed.

On a disposable project copy, add an optional field to Customer; run the plan, apply the supported synchronization, and inspect the result:

```sh
project="$(mktemp -d)/directory"
cp -R docs/examples/directory "$project"
./jingle db init "$project" --database "$project/test.sqlite"
# Add an optional field, then:
./jingle check "$project"
./jingle db sync "$project" --database "$project/test.sqlite" --plan
./jingle db sync "$project" --database "$project/test.sqlite"
./jingle db status "$project" --database "$project/test.sqlite"
```

Make the schema edit only after initialization; otherwise the exercise will not demonstrate a change between versions. Repeat with a required field or incompatible type in the copy: compare the plan, not just the source checker.

## 8.3 Backup and restore

Jingle supplies database backup commands and a portable JSON backup format. A backup file can contain private records and authentication-related data; handle it as sensitive data even on a development machine. SQLite synchronization can also produce a safety backup.

```sh
backup="$(mktemp -d)/directory-backup.json"
./jingle db backup docs/examples/directory --database "$db" --out "$backup"
./jingle db backups docs/examples/directory --database "$db"
```

Use `db restore PROJECT --file BACKUP` with the intended database configuration. Restoring changes the database. Do not run it on a live database as a demonstration. Set up a separate initialized test database and verify the restored records, references, schema status and audit expectations. Review the restore safety backup and recovery behavior before using this operation in a real incident.

A successful backup command is not proof of recoverability. The operational test is a successful restore, independent inspection of the resulting data and a documented way to resume service.

## 8.4 Runtime compatibility

The source checker does not need to query the actual database to establish language validity. Conversely, a valid program does not prove a database is ready for it. Run database status and an application smoke test against the intended database before deployment. Both serving and evaluating persistent endpoints depend on compatible storage.

Maintain separate development, integration and production environments. For a deployment using an external JDBC database, use environment-specific configuration rather than embedding its credentials in resource source.

## 8.5 Review scenario

A team changes an optional nickname into a required field. Reviewers should ask:

1. What happens to existing records where the nickname is absent?
2. Can the current synchronization planner safely perform the change?
3. How will old and new clients behave during rollout?
4. What data transformation and validation are needed before requiring it?
5. Has restore been rehearsed on a fresh environment?

**Checkpoint:** distinguish initialization, schema synchronization, backup and restoration. Explain why a green `check` result is insufficient evidence to approve a production schema change.

See [deployment](../deployment.md) and [language reference](../reference.md) for operation and configuration details.
