package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CertificateRenewerTest {

    @TempDir Path dir;

    private static final class Mutable extends Clock {
        Instant now = Instant.now();
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void pass(Duration time) { now = now.plus(time); }
    }

    private final Mutable clock = new Mutable();

    /** Issues a real 90-day certificate, or fails when told to. */
    private final class Fake implements CertificateRenewer.Issuer {
        int orders;
        boolean broken;
        Instant suggested;

        @Override
        public CertificateRenewer.Issued issue(String domain) throws IOException {
            orders++;
            if (broken) throw new IOException("challenge failed");
            return new CertificateRenewer.Issued(pem(orders), "KEY " + orders);
        }

        @Override
        public Optional<Instant> suggestedRenewal(Path certificate) {
            return Optional.ofNullable(suggested);
        }
    }

    private String pem(int serial) throws IOException {
        try {
            Path store = dir.resolve("k" + serial + ".p12");
            String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
            var process = new ProcessBuilder(keytool, "-genkeypair", "-keystore", store.toString(),
                    "-storetype", "PKCS12", "-storepass", "changeit", "-keyalg", "EC", "-alias", "a",
                    "-dname", "CN=tv.example.org", "-validity", "90").inheritIO().start();
            assertEquals(0, process.waitFor());
            var keys = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(store)) {
                keys.load(in, "changeit".toCharArray());
            }
            Certificate certificate = keys.getCertificate("a");
            return "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder().encodeToString(certificate.getEncoded())
                    + "\n-----END CERTIFICATE-----\n";
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Test
    void c1_c2_c3_ordersOnlyWhenMissingOrDue() throws Exception {
        var issuer = new Fake();
        int[] installed = {0};
        var renewer = new CertificateRenewer(dir.resolve("tls"), issuer, clock, () -> installed[0]++);
        renewer.tick("tv.example.org");
        assertEquals(1, issuer.orders);
        assertEquals(1, installed[0]);
        assertTrue(Files.readString(renewer.key()).contains("KEY 1"));
        clock.pass(Duration.ofDays(55));
        renewer.tick("tv.example.org");
        assertEquals(1, issuer.orders, "not yet two thirds");
        clock.pass(Duration.ofDays(6));
        renewer.tick("tv.example.org");
        assertEquals(2, issuer.orders);
    }

    @Test
    void c3_theIssuersSuggestionWins() throws Exception {
        var issuer = new Fake();
        var renewer = new CertificateRenewer(dir.resolve("tls"), issuer, clock, () -> {});
        renewer.tick("tv.example.org");
        issuer.suggested = clock.instant().plus(Duration.ofDays(1));
        renewer.tick("tv.example.org");
        assertEquals(1, issuer.orders);
        clock.pass(Duration.ofDays(2));
        renewer.tick("tv.example.org");
        assertEquals(2, issuer.orders);
    }

    @Test
    void c4_failuresKeepTheOldCertificateAndBackOff() throws Exception {
        var issuer = new Fake();
        var renewer = new CertificateRenewer(dir.resolve("tls"), issuer, clock, () -> {});
        renewer.tick("tv.example.org");
        String first = Files.readString(renewer.certificate());
        clock.pass(Duration.ofDays(61));
        issuer.broken = true;
        renewer.tick("tv.example.org");
        renewer.tick("tv.example.org");
        assertEquals(2, issuer.orders, "no immediate retry");
        assertNotNull(renewer.lastError());
        assertEquals(first, Files.readString(renewer.certificate()));
        clock.pass(Duration.ofMinutes(61));
        renewer.tick("tv.example.org");
        assertEquals(3, issuer.orders);
        clock.pass(Duration.ofMinutes(61));
        renewer.tick("tv.example.org");
        assertEquals(3, issuer.orders, "the pause doubles");
        clock.pass(Duration.ofHours(1));
        issuer.broken = false;
        renewer.tick("tv.example.org");
        assertEquals(4, issuer.orders);
        assertNull(renewer.lastError());
    }
}
