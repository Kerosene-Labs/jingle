# Run a shared Jingle app

Use shared mode to run one Jingle instance for a team on a private network or VPN. All HTTP requests to the instance, including API calls, console pages, and health endpoints, require the same deployment credential. Use the username `jingle` and the value of `JINGLE_SHARED_PASSWORD`. [HTTP Basic authentication standard](https://www.rfc-editor.org/rfc/rfc7617.html)

## Prepare the host

1. Copy the packaged `jingle.jar` and the project directory to a host running Java 21. Put the SQLite file in a persistent directory writable by the service account. Give that account access to the TLS identity file.
2. Use a certificate trusted by team devices with a name that matches the URL they will open. If your certificate and key are in PEM files, export a password-protected PKCS#12 file. Keep the key and keystore private. [OpenSSL PKCS#12 reference](https://docs.openssl.org/3.5/man1/openssl-pkcs12/)

   ```sh
   umask 077
   openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out jingle.p12
   ```

3. Set `JINGLE_TLS_PASSWORD` to the keystore password and `JINGLE_SHARED_PASSWORD` to a generated secret. Provide them through the host's secret configuration. The shared password must have 24 to 256 printable ASCII characters without spaces. You can generate one with `openssl rand -hex 24`. Restrict access to stored secrets and restart Jingle after changing either value. [OpenSSL random-data command](https://docs.openssl.org/3.5/man1/openssl-rand/)

## Initialize and run

This example assumes the packaged JAR, the CRM project, and the keystore have already been copied to the specified paths. Create the data directory and grant the service account access before initializing the database. An existing database with a matching schema can be reopened. Keep a backup before changing the project schema.

```sh
java -jar /opt/jingle/jingle.jar db-init /opt/jingle/crm \
  --database /var/lib/jingle/crm.sqlite

java -jar /opt/jingle/jingle.jar run /opt/jingle/crm \
  --host 0.0.0.0 --port 8443 \
  --tls-keystore /etc/jingle/jingle.p12 \
  --database /var/lib/jingle/crm.sqlite --log-format json
```

Use a specific interface address instead of `0.0.0.0` if the host has separate private and public interfaces. Restrict the listener port to the intended network. In normal development, `run` defaults to `127.0.0.1` and creates a temporary certificate if you omit `--tls-keystore`. Setting `JINGLE_SHARED_PASSWORD` also enables authentication on loopback.

## Verify from a team device

Open `https://crm.example.test:8443/web`, substituting the hostname in the certificate. The browser prompts for the same deployment credential the API uses. The startup log prints the listener address, which may differ from the hostname in the certificate.

A request without credentials returns 401 and a Basic challenge. Then load the CRM companies list with credentials. Curl prompts for the password when only the username is supplied.

```sh
curl -i https://crm.example.test:8443/api/companies
curl --fail --user jingle https://crm.example.test:8443/api/companies
```

Use `Content-Type: application/json` for API writes, including deletes with no body. Console forms use same-origin browser requests.

For a private CA, use a trusted copy of the CA certificate with `curl --cacert` and install trust on browser devices through your normal process. A client should verify both the chain and the hostname. [Java 21 TLS reference](https://docs.oracle.com/en/java/javase/21/security/java-secure-socket-extension-jsse-reference-guide.html)

## Operate the instance

- A 401 means the deployment credential is missing or invalid. Verify the username and the server process's secret. The response and logs omit credentials.
- A 403 on a browser write means its origin was rejected. Open the console on the same HTTPS origin as the API.
- If startup refuses to bind, check that the address belongs to the host and the port is available. A non-loopback listener requires both the configured TLS identity and the shared credential.
- If startup reports SQLite schema drift, preserve the database and resolve the schema difference before restarting. See the [persistence reference](reference.md#manage-the-database).
- This mode gives every authenticated caller the same access to the routes declared in the project. Individual identities, per-route roles, and a bounded connection pool are separate work. Keep this deployment on a private network or behind an authenticated gateway. If a gateway proxies browser writes, preserve the external Host authority, forward the deployment credential over HTTPS to Jingle, and protect that credential as a secret. Avoid caching authenticated pages and API responses.
