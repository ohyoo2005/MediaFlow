package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/** Decides when to order a certificate and installs it. The protocol itself is the issuer's job. */
public final class CertificateRenewer {

    public record Issued(String chainPem, String keyPem) {}

    public interface Issuer {
        Issued issue(String domain) throws IOException, InterruptedException;

        /** The time the authority would like us to renew at (ARI), if it says. */
        default Optional<Instant> suggestedRenewal(Path certificate) {
            return Optional.empty();
        }
    }

    private final Path directory;

    public CertificateRenewer(Path directory, Issuer issuer, Clock clock, Runnable installed) {
        this.directory = directory;
    }

    public Path certificate() {
        return directory.resolve("fullchain.pem");
    }

    public Path key() {
        return directory.resolve("privkey.pem");
    }

    public String lastError() {
        return null;
    }

    public void tick(String domain) throws InterruptedException {}
}
