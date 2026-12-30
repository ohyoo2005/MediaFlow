package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransportTest {

    @TempDir Path dir;

    private static final AuthorizationPolicy.Grant PUBLIC =
            new AuthorizationPolicy.Grant("p", "example.org", null, "licensed", null, false);
    private static final AuthorizationPolicy.Grant HOME =
            new AuthorizationPolicy.Grant("h", "127.0.0.1", null, "mine", null, true);

    /** A self-signed certificate valid for 100 days from now. */
    private Path keystore() throws Exception {
        Path store = dir.resolve("k.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        var process = new ProcessBuilder(keytool, "-genkeypair", "-keystore", store.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-keyalg", "EC", "-alias", "a", "-dname", "CN=127.0.0.1",
                "-ext", "san=ip:127.0.0.1", "-validity", "100").inheritIO().start();
        assertEquals(0, process.waitFor());
        return store;
    }

    private static KeyStore load(Path store) throws Exception {
        var keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            keys.load(in, "changeit".toCharArray());
        }
        return keys;
    }

    private Path pem() throws Exception {
        var certificate = (X509Certificate) load(keystore()).getCertificate("a");
        return Files.writeString(dir.resolve("cert.pem"), "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder().encodeToString(certificate.getEncoded()) + "\n-----END CERTIFICATE-----\n");
    }

    @Test
    void s1_publicHostsNeedHttps() {
        var policy = new AuthorizationPolicy(List.of(PUBLIC, HOME), List.of(), Clock.systemUTC()).requireHttps(true);
        assertEquals("insecure_transport", policy.check("http://example.org/a").reason());
        assertTrue(policy.check("https://example.org/a").allowed());
        assertTrue(policy.check("http://127.0.0.1/a").allowed(), "home devices have no public certificate");
    }

    @Test
    void s2_untrustedCertificatesAreRefused() throws Exception {
        var keys = load(keystore());
        var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(keys, "changeit".toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(factory.getKeyManagers(), null, null);
        var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.start();
        try (var fetcher = new SafeFetcher(new AuthorizationPolicy(List.of(HOME), List.of(), Clock.systemUTC()))) {
            var failure = assertThrows(IOException.class, () -> fetcher.fetch(
                    "https://127.0.0.1:" + server.getAddress().getPort() + "/", 10, Duration.ofSeconds(10)));
            assertTrue(String.valueOf(failure).contains("SSL") || String.valueOf(failure.getCause()).contains("SSL"),
                    String.valueOf(failure));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void s3_judgesRenewalByShareOfLifetime() throws Exception {
        Path pem = pem();
        var now = Clock.systemUTC().instant();
        for (var expected : java.util.Map.of(1, CertificateWatch.State.OK, 70, CertificateWatch.State.OK,
                80, CertificateWatch.State.RENEWAL_OVERDUE, 101, CertificateWatch.State.EXPIRED).entrySet()) {
            var clock = Clock.fixed(now.plus(Duration.ofDays(expected.getKey())), ZoneOffset.UTC);
            assertEquals(expected.getValue(), new CertificateWatch(pem, clock).check().state(),
                    "after days " + expected.getKey());
        }
        var missing = new CertificateWatch(dir.resolve("none.pem"), Clock.systemUTC());
        assertEquals(CertificateWatch.State.UNREADABLE, missing.check().state());
        Files.writeString(pem, "-----BEGIN CERTIFICATE-----\nMIIB");
        assertEquals(CertificateWatch.State.UNREADABLE, new CertificateWatch(pem, Clock.systemUTC()).check().state());
    }
}
