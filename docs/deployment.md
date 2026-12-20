# Shared HTTPS Deployment

Shared mode runs a single Jingle instance for a team over a private network or VPN. Every request—API endpoints, `/web` console pages, and health routes—requires the same [HTTP Basic](https://www.rfc-editor.org/rfc/rfc7617.html) credential: username `jingle` and password `JINGLE_SHARED_PASSWORD`.

## 1. Prepare the host

1. Copy `cli/target/jingle.jar` and your project directory to a host with **Java 21**.
2. Create a persistent directory writable by the service account for the SQLite database (or configure `[database]` in `jingle.toml` to point at an external JDBC server like PostgreSQL).
3. Provide a TLS certificate trusted by team devices with a matching hostname/IP. If you have PEM files, export a PKCS#12 keystore (restrict file permissions):

   ```sh
   umask 077
   openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out jingle.p12
   ```

4. Supply both secrets via environment variables or your host's secret manager (restart Jingle after rotating either):
   - `JINGLE_TLS_PASSWORD` — unlocks the PKCS#12 keystore
   - `JINGLE_SHARED_PASSWORD` — 24 to 256 printable ASCII characters with no spaces (generate with `openssl rand -hex 24`)

## 2. Initialize the database and start

Assuming `jingle.jar`, your project (for example `crm`), and `jingle.p12` are in place:

```sh
java --enable-native-access=ALL-UNNAMED -jar /opt/jingle/jingle.jar db-init /opt/jingle/crm \
  --database /var/lib/jingle/crm.sqlite

java --enable-native-access=ALL-UNNAMED -jar /opt/jingle/jingle.jar run /opt/jingle/crm \
  --host 0.0.0.0 --port 8443 \
  --tls-keystore /etc/jingle/jingle.p12 \
  --database /var/lib/jingle/crm.sqlite --log-format json
```

- Back up the SQLite file before changing your schema.
- Prefer binding a specific private interface address instead of `0.0.0.0` on multi-homed hosts.
- Non-loopback bindings **require** both `--tls-keystore` and `JINGLE_SHARED_PASSWORD`. Setting `JINGLE_SHARED_PASSWORD` also enables auth on loopback.

## 3. Verify from a client device

Open `https://<your-hostname>:8443/web` in a browser (matching the certificate's hostname). You'll be prompted for username `jingle` and the shared password.

Test both unauthenticated refusal and authenticated access with `curl`:

```sh
curl -i https://crm.example.test:8443/api/companies
curl --fail --user jingle https://crm.example.test:8443/api/companies
```

- The first call returns `401` with a `WWW-Authenticate` header.
- The second prompts for the password and returns JSON.
- API writes (including `DELETE` with an empty body) require `Content-Type: application/json`.
- For a private CA, pass `--cacert` to `curl` and install the CA cert on team devices ([Java 21 TLS guide](https://docs.oracle.com/en/java/javase/21/security/java-secure-socket-extension-jsse-reference-guide.html)).

## Operations & limitations

| Situation | Explanation / fix |
| --- | --- |
| `401` response | Missing or wrong deployment credential. Credentials are never logged. |
| `403` on browser write | Origin check rejected a cross-site request. Open `/web` on the same HTTPS origin as `/api`. |
| Refuses to bind on startup | Confirm the address belongs to the host, the port is free, and both `--tls-keystore` and `JINGLE_SHARED_PASSWORD` are set. |
| SQLite schema drift | Preserve the existing database and reconcile the schema difference before restarting ([persistence reference](reference.md#manage-the-database)). |

> **Scope of shared mode:** All authenticated callers share identical access to every declared route. Individual user identities, per-route roles, and bounded connection pools are not part of shared mode—keep instances on a private network or behind an authenticated reverse proxy that preserves the external `Host` header and avoids caching responses.
