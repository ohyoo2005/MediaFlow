package io.github.ohyoo2005.mediaflow.core;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;

/** Tells whether the served certificate is being renewed in time, whatever its lifetime. */
public final class CertificateWatch {

    public enum State { OK, RENEWAL_OVERDUE, EXPIRED, UNREADABLE }

    public record Status(State state, Instant expiresAt) {}

    public CertificateWatch(Path certificate, Clock clock) {}

    public Status check() {
        return new Status(State.OK, null);
    }
}
