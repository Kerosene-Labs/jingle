package com.kerosenelabs.jingle;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * TLS identity for a caller-owned listener. The PEM path is present for the generated development
 * certificate and {@code null} when loaded from a user-supplied PKCS#12 keystore.
 *
 * @param context     initialized TLS {@link SSLContext}
 * @param certificate temporary PEM certificate path for loopback dev mode, or {@code null}
 */
record LocalTls(SSLContext context, Path certificate) {
    /**
     * Loads a TLS identity from a PKCS#12 keystore containing a single private key and valid X.509 chain.
     *
     * @param keys   path to the {@code .p12} keystore file
     * @param secret keystore and key password
     * @return initialized {@link LocalTls} without a generated development PEM path
     * @throws IOException if the keystore cannot be read, contains zero or multiple keys, or has an invalid chain
     */
    static LocalTls fromPkcs12(Path keys, String secret) throws IOException {
        char[] password = secret.toCharArray();
        try {
            var store = KeyStore.getInstance("PKCS12");
            try (var bytes = Files.newInputStream(keys)) {
                store.load(bytes, password);
            }
            String identity = null;
            for (var aliases = store.aliases(); aliases.hasMoreElements();) {
                String alias = aliases.nextElement();
                if (!store.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) continue;
                if (identity != null) throw new IOException("Expected one private key in the TLS keystore.");
                identity = alias;
            }
            if (identity == null) throw new IOException("Expected one private key in the TLS keystore.");
            for (var certificate : store.getCertificateChain(identity)) {
                if (certificate instanceof X509Certificate x509) x509.checkValidity();
            }
            return new LocalTls(context(store, password), null);
        } catch (IOException | GeneralSecurityException failure) {
            throw new IOException("Cannot load the PKCS#12 TLS keystore. Check its password, private key and certificate chain.",
                    failure);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    /**
     * Generates a short-lived self-signed EC development certificate and temporary PEM file for {@code loopback}.
     *
     * @param loopback loopback bind address for SAN generation
     * @return initialized {@link LocalTls} including the temporary PEM certificate path
     * @throws IOException              if {@code loopback} is non-loopback or {@code keytool} fails
     * @throws GeneralSecurityException if keystore or SSL context initialization fails
     * @throws InterruptedException     if waiting for {@code keytool} is interrupted
     */
    static LocalTls create(InetAddress loopback) throws IOException, GeneralSecurityException, InterruptedException {
        if (!loopback.isLoopbackAddress()) throw new IOException("The development certificate requires loopback.");
        Path directory = Files.createTempDirectory("jingle-");
        Path keys = directory.resolve("local.p12");
        Path certificate = directory.resolve("localhost.pem");
        directory.toFile().deleteOnExit();
        keys.toFile().deleteOnExit();
        certificate.toFile().deleteOnExit();
        String password = UUID.randomUUID().toString();
        var tool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var generate = new ProcessBuilder(tool.toString(), "-genkeypair", "-alias", "jingle",
                "-storetype", "PKCS12", "-keystore", keys.toString(), "-storepass:env", "JINGLE_TLS_PASSWORD",
                "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=ip:" + loopback.getHostAddress() + ",dns:localhost",
                "-validity", "1", "-noprompt");
        generate.environment().put("JINGLE_TLS_PASSWORD", password);
        var process = generate.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("Cannot create a local TLS certificate. Check your JDK 21 keytool.");
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        var store = KeyStore.getInstance(keys.toFile(), password.toCharArray());
        Files.delete(keys);
        SSLContext context = context(store, password.toCharArray());
        var encoded = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(store.getCertificate("jingle").getEncoded());
        Files.writeString(certificate, "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----\n");
        return new LocalTls(context, certificate);
    }
    /**
     * Builds a server {@link SSLContext} initialized from the key material in {@code store}.
     *
     * @param store    loaded PKCS#12 keystore
     * @param password keystore/key password chars
     * @return initialized TLS {@link SSLContext}
     * @throws GeneralSecurityException if key manager or SSL context initialization fails
     */
    private static SSLContext context(KeyStore store, char[] password) throws GeneralSecurityException {
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, password);
        var context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, null);
        return context;
    }
}
