# Chapter 9 — Identity, access and review

[Contents](README.md) · [Previous: Database lifecycle](08-database-lifecycle.md) · [Next: Web console](10-web-console.md)

Security is part of an application's behavior. The developer manual treats permissions as an explicit design decision rather than a deployment afterthought.

## 9.1 Authentication versus authorization

Authentication establishes a caller identity; authorization decides whether the caller can do something. In Jingle, endpoints are protected unless declared public. An endpoint can state `allow public` or require a role using `allow role "admin"`. A persistent resource grants its individual CRUD operations in an `access` block: ordinary `has` applies to authenticated callers, `public has` to public callers, and `role "admin" has` to the named role.

Read the access blocks in the [directory example](../examples/directory/) and the [CRM](../examples/crm/README.md). The directory is intentionally public for experimentation; CRM is authenticated and reserves destructive operations for administrators. Neither example removes the need for a deployment-specific threat model.

A role is not the same as a row owner. A field named owner does not implement a per-record policy. Think through who should read or change which records; do not infer protections from labels in a user interface.

## 9.2 Built-in accounts

The runtime can maintain local user accounts and sessions backed by the database. Roles are normalized to lowercase. Account passwords are hashed and sessions are stored using hashed token identifiers. Login returns a session token and establishes a session cookie; treat those values as credentials.

Use a disposable database for this lab, then create an operator and administrator. Account creation requires a password, either via the documented option or environment variable; avoid command-line arguments and shell history for secrets. For a Bash shell:

```sh
db="$(mktemp -d)/crm.sqlite"
./jingle db init docs/examples/crm --database "$db"
read -rs -p 'Test administrator password: ' pw; printf '\n'
JINGLE_USER_PASSWORD="$pw" ./jingle user-add docs/examples/crm admin@example.test \
  --database "$db" --role admin
unset pw
./jingle user-list docs/examples/crm --database "$db"
```

Choose a sufficiently strong test password (minimum eight characters). Repeat with a different email and a non-admin role. The account management commands also support removing users; removal revokes that user's sessions. No privileged test account should exist in a production environment accidentally.

## 9.3 Exercise the HTTP boundary

Run the CRM locally with the same explicit database and the default loopback binding. Check the address printed by the runtime. Open the console in a browser and log in to the test account. In another terminal, request a protected CRM route without a session (adjust the URL to the printed address).

```sh
curl -i --cacert "/path/from/startup/localhost.pem" https://127.0.0.1:8443/api/sales/deals
```

Expected: an unauthenticated request is rejected (401). A signed-in caller without an allowed role receives 403 when attempting a role-restricted operation. Use the console or an HTTP client that securely maintains the session to test the same route with the two accounts. Test a destructive operation only on a disposable record. Inspect the audit trail afterward.

The authentication endpoints are POST `/api/auth/login`, GET `/api/auth/me` and POST `/api/auth/logout`. Login accepts a JSON email and password. The runtime supports a session cookie and token authentication; do not put tokens in URLs or logs. Session cookies use protective attributes including HttpOnly, SameSite and Secure; account for the browser's handling of secure cookies on local origins. Test the actual deployment origin as well.

**Important:** `jingle eval` executes with the CLI principal and bypasses normal application access checks. It is useful for checking endpoint behavior, not proving that unauthenticated or unauthorized HTTP clients are blocked.

## 9.4 Listener access and TLS

The application accounts above are distinct from the shared listener credential. A non-loopback listener must be configured with TLS and a strong shared password (`JINGLE_SHARED_PASSWORD`, 24–256 printable non-space characters). TLS uses the configured PKCS#12 material and `JINGLE_TLS_PASSWORD`. Do not weaken certificate verification in clients.

The shared credential protects the listener using HTTP Basic authentication. If there are application accounts, it is the outer gate; the application session still determines the caller's roles. If shared access is configured and there are no application accounts, the runtime's shared-access principal has elevated access instead. This distinction is important when switching from a single shared-credential installation to a multi-user application.

A client passing both gates needs the Basic authorization header for listener access and a session cookie for the application identity. One Authorization header cannot carry both Basic and Bearer credentials simultaneously. Test these layers separately.

## 9.5 Threat-model questions

- Can an unauthenticated client access any customer data?
- Which callers may create, update, replace or delete records?
- Do protected routes stay protected even if not advertised in the UI?
- Are Java dependencies and server-side capabilities trusted?
- Can secrets, login tokens, PII or backups appear in logs or source control?
- Is audit access limited and has retention been decided?

Framework validation and generated security controls help, but do not certify a system's compliance or make deployment automatically safe.

**Checkpoint:** describe the difference between the listener's shared credential, an authenticated user and a role. Demonstrate that an administrative operation is rejected for an ordinary user over HTTP.

See the [deployment guide](../deployment.md), [resource guide](../resources.md) and [language reference](../reference.md).
