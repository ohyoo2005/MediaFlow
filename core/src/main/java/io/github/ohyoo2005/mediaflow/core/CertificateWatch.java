package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Tells whether the served certificate is being renewed in time, whatever its lifetime. */
public final class CertificateWatch {

    public enum State { OK, RENEWAL_OVERDUE, EXPIRED, UNREADABLE }

    public record Status(State state, Instant expiresAt) {}

    private final Path certificate;
    private final Clock clock;

    public CertificateWatch(Path certificate, Clock clock) {
        this.certificate = certificate;
        this.clock = clock;
    }

    /** Reads the file again every time: a renewal replaces it behind our back. */
    public Status check() {
        try (InputStream in = Files.newInputStream(certificate)) {
            // the first certificate of a PEM chain is the server's own
            var leaf = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
            Instant from = leaf.getNotBefore().toInstant();
            Instant until = leaf.getNotAfter().toInstant();
            Instant now = clock.instant();
            if (!now.isBefore(until)) return new Status(State.EXPIRED, until);
            // ACME clients renew with about a third left; under a quarter means that failed
            boolean overdue = Duration.between(now, until).compareTo(Duration.between(from, until).dividedBy(4)) < 0;
            return new Status(overdue ? State.RENEWAL_OVERDUE : State.OK, until);
        } catch (IOException | CertificateException e) {
            return new Status(State.UNREADABLE, null);
        }
    }
}
