package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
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

    // a certificate authority limits failed attempts, so never hammer it
    private static final Duration FIRST_PAUSE = Duration.ofHours(1);
    private static final Duration LONGEST_PAUSE = Duration.ofHours(12);

    private final Path directory;
    private final Issuer issuer;
    private final Clock clock;
    private final Runnable installed;
    private int failures;
    private Instant notBefore = Instant.MIN;
    private String attemptedDomain = "";
    private volatile String lastError;

    public CertificateRenewer(Path directory, Issuer issuer, Clock clock, Runnable installed) {
        this.directory = directory;
        this.issuer = issuer;
        this.clock = clock;
        this.installed = installed;
    }

    public Path certificate() {
        return directory.resolve("fullchain.pem");
    }

    public Path key() {
        return directory.resolve("privkey.pem");
    }

    private Path domainFile() {
        return directory.resolve("domain");
    }

    /** Why the last attempt failed, or null. */
    public String lastError() {
        return lastError;
    }

    /** Call often; it orders only when the certificate is missing, for another name, or due. */
    public synchronized void tick(String domain) throws InterruptedException {
        if (!domain.equals(attemptedDomain)) {
            attemptedDomain = domain;
            failures = 0;
            notBefore = Instant.MIN;
        }
        if (clock.instant().isBefore(notBefore) || !due(domain)) return;
        try {
            var issued = issuer.issue(domain);
            writePrivate(key(), issued.keyPem());
            AtomicFiles.write(certificate(), issued.chainPem());
            AtomicFiles.write(domainFile(), domain);
            failures = 0;
            lastError = null;
            // whatever the authority suggests, one order per hour is enough
            notBefore = clock.instant().plus(FIRST_PAUSE);
            installed.run();
        } catch (IOException | RuntimeException e) {
            failures++;
            var pause = FIRST_PAUSE.multipliedBy(1L << Math.min(failures - 1, 4));
            notBefore = clock.instant().plus(pause.compareTo(LONGEST_PAUSE) > 0 ? LONGEST_PAUSE : pause);
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    private boolean due(String domain) {
        try {
            if (!Files.exists(key()) || !Files.readString(domainFile(), StandardCharsets.UTF_8).equals(domain)) {
                return true;
            }
            try (InputStream in = Files.newInputStream(certificate())) {
                var leaf = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
                Instant from = leaf.getNotBefore().toInstant();
                var lifetime = Duration.between(from, leaf.getNotAfter().toInstant());
                Instant at = issuer.suggestedRenewal(certificate())
                        .orElse(from.plus(lifetime.multipliedBy(2).dividedBy(3)));
                return !clock.instant().isBefore(at);
            }
        } catch (IOException | CertificateException e) {
            return true;
        }
    }

    /** Readable by the owner only, from the moment the file exists. */
    private static void writePrivate(Path file, String content) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(temp);
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(temp,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
}
