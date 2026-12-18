package com.kerosenelabs.jingle;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Ephemeral development identity. No system trust store or JVM properties are modified. */
record LocalTls(SSLContext context, Path certificate) {
    static LocalTls create() throws IOException, GeneralSecurityException, InterruptedException {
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
                "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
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
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, password.toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, null);
        var encoded = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(store.getCertificate("jingle").getEncoded());
        Files.writeString(certificate, "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----\n");
        return new LocalTls(context, certificate);
    }
}
