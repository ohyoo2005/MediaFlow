package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.CertificateWatch;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Makes a renewal that stopped working visible before the certificate runs out. */
@Component
class CertificateMonitor {

    private static final Logger log = LoggerFactory.getLogger(CertificateMonitor.class);

    private final CertificateWatch watch;
    private final HttpsService builtIn;
    private final Clock clock;

    CertificateMonitor(MediaFlowProperties properties, HttpsService builtIn, Clock clock, MeterRegistry meters) {
        this.builtIn = builtIn;
        this.clock = clock;
        String file = properties.tlsCertificate().replaceFirst("^file:", "");
        this.watch = file.isEmpty() ? null : new CertificateWatch(Path.of(file), clock);
        Gauge.builder("mediaflow.tls.certificate.expiry.seconds", this, CertificateMonitor::secondsLeft)
                .register(meters);
    }

    /** @return null when this server holds no certificate (plain HTTP, or TLS ends at a proxy) */
    CertificateWatch.Status status() {
        return watch != null ? watch.check() : builtIn.status().certificate();
    }

    private double secondsLeft() {
        var status = status();
        return status == null || status.expiresAt() == null
                ? Double.NaN : Duration.between(clock.instant(), status.expiresAt()).toSeconds();
    }

    @Scheduled(fixedDelay = 12 * 60 * 60 * 1000L)
    void warn() {
        var status = status();
        if (status != null && status.state() != CertificateWatch.State.OK) {
            log.warn("TLS certificate: {} (expires {})", status.state(), status.expiresAt());
        }
    }
}
