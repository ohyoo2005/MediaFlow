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
    private final Clock clock;

    CertificateMonitor(MediaFlowProperties properties, Clock clock, MeterRegistry meters) {
        this.clock = clock;
        String file = properties.tlsCertificate().replaceFirst("^file:", "");
        this.watch = file.isEmpty() ? null : new CertificateWatch(Path.of(file), clock);
        if (watch != null) {
            Gauge.builder("mediaflow.tls.certificate.expiry.seconds", this, CertificateMonitor::secondsLeft)
                    .register(meters);
        }
    }

    /** @return null when this server holds no certificate (plain HTTP, or TLS ends at a proxy) */
    CertificateWatch.Status status() {
        return watch == null ? null : watch.check();
    }

    private double secondsLeft() {
        var expires = watch.check().expiresAt();
        return expires == null ? Double.NaN : Duration.between(clock.instant(), expires).toSeconds();
    }

    @Scheduled(fixedDelay = 12 * 60 * 60 * 1000L)
    void warn() {
        var status = status();
        if (status != null && status.state() != CertificateWatch.State.OK) {
            log.warn("TLS certificate: {} (expires {})", status.state(), status.expiresAt());
        }
    }
}
