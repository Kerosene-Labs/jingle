# Chapter 14 — Deploying and operating Jingle

[Contents](README.md) · [Previous: Testing and review](13-testing-and-review.md) · [Next: CRM capstone](15-capstone.md)

Deploying a Jingle application means deploying a specific interpreter and framework, the application declarations, locked dependencies and persistent state. All four must be compatible. Build and review them deliberately.

## 14.1 Release inputs

Collect and version:

| Input | Release consideration |
| --- | --- |
| Java runtime | Java 21 and the required native access flag for JDBC |
| Jingle executable | The reviewed, built `cli/target/jingle.jar` |
| Application project | Checked source, `jingle.toml` and lock where present |
| Dependencies | Exact trusted artifacts and any local Java libraries |
| Database | Schema status, configuration, backup and recovery plan |
| Identity and TLS | Certificates, private keys and secrets delivered securely |

The example operating environment is a private service host, not an internet-facing production architecture. Review network topology, privacy, availability and monitoring separately. Do not put a private key, user password or database backup in the application's Git tree.

## 14.2 Prepare the environment

Follow the [shared HTTPS deployment guide](../deployment.md) for the exact keystore setup. Provision a trusted TLS certificate that matches the intended hostname. Provide its PKCS#12 password via `JINGLE_TLS_PASSWORD`. Non-loopback listeners require the strong `JINGLE_SHARED_PASSWORD` in addition to TLS. Use a dedicated limited-privilege service account, restrict data and secret file permissions, and bind to a private interface where possible.

Run source checks and inspect schema status before starting the listener. For a new database, use `db init`. For existing databases, preview changes with `db sync --plan` and follow the recovery procedure in Chapter 8 before applying them.

Example service start, with host-specific paths and secrets provisioned externally:

```sh
java --enable-native-access=ALL-UNNAMED -jar /opt/jingle/jingle.jar \
  run /opt/jingle/crm --host 10.0.0.10 --port 8443 \
  --tls-keystore /etc/jingle/jingle.p12 \
  --database /var/lib/jingle/crm.sqlite --log-format json
```

The private address is illustrative; substitute the actual assigned interface. Supply the correct environment externally. A production service manager should handle controlled restarts, log retention and process supervision. For external JDBC storage, provision the approved driver and environment-specific settings instead of the local file path.

## 14.3 Smoke tests

Verify the service from an intended client, using a trusted certificate chain or the configured CA:

```sh
curl -i https://crm.example.test:8443/api/sales/deals
curl -i --user jingle https://crm.example.test:8443/api/sales/deals
```

The hostname is illustrative. The second command prompts for the shared credential. The first should fail without it. With local application users configured, test an application login and role as well: shared authentication alone should not be mistaken for an application session. Use a safely prepared test identity and never commit response tokens.

Inspect `/web`, the actual service routes and any required OpenAPI document. Exercise a read-only operation, a denied request and one representative write in an isolated integration environment. Verify a corresponding audit entry for the generated mutation.

## 14.4 Observe and diagnose

The runtime emits structured events on stderr; `--log-format json` is useful for log collectors. Responses include an `X-Request-Id` header. Record the status, request ID, relevant version and resource when investigating a failure. Avoid logging sensitive request bodies, session secrets or personal records.

| Symptom | Investigation |
| --- | --- |
| Listener will not bind | Address, port, TLS material, shared credential configuration |
| Client rejects TLS | Hostname, validity and trust chain; do not disable verification |
| 401 or 403 | Distinguish listener credential, application login, role and origin checks |
| Schema incompatibility | Database configuration and sync plan; preserve data |
| Job failure | Relevant logged event, called function, Java binding and retry semantics |
| Unexpected 500 | Correlate request ID, runtime log and exact deployed source |

The framework supplies logs and request correlation; a deployment still needs its own availability, resource and error monitoring. Do not infer high availability or a distributed scheduler from a single running process.

## 14.5 Change and recover

For each new release:

1. Verify the exact artifact and application commit.
2. Review all source, schema, dependency and permission changes.
3. Back up and rehearse recovery against a separate database.
4. Apply approved compatible migrations, then perform a controlled service rollout.
5. Smoke-test and monitor; decide in advance what triggers rollback.

Restoring an older application binary is not sufficient if data or schema has changed incompatibly. A rollback plan must cover both software and state. Use stable production releases rather than relying on development watch mode.

**Checkpoint:** write a release checklist for a private CRM installation, including expected access behavior for anonymous, ordinary and admin callers, one schema migration risk, and an explicit rollback strategy.
