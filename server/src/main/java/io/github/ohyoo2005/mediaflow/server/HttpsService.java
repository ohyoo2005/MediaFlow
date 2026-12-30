package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.CertificateRenewer;
import io.github.ohyoo2005.mediaflow.core.CertificateWatch;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Built-in HTTPS: orders and renews the certificate and opens the ports it needs, all without a restart. */
@Component
class HttpsService {

    record Status(boolean active, int port, CertificateWatch.Status certificate, String lastError) {}

    private static final Logger log = LoggerFactory.getLogger(HttpsService.class);

    private final RuntimeSettings settings;
    private final MediaFlowProperties properties;
    private final PrimaryConnector primary;
    private final Map<String, String> challenges = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
    private final CertificateRenewer renewer;
    private final CertificateWatch watch;
    private volatile Connector https;
    private volatile Connector challenge;
    private volatile String portError;

    HttpsService(RuntimeSettings settings, MediaFlowProperties properties, PrimaryConnector primary, Clock clock) {
        this.settings = settings;
        this.properties = properties;
        this.primary = primary;
        var directory = properties.dataDirectory().resolve("acme");
        var issuer = new AcmeIssuer(directory, properties, settings, challenges);
        this.renewer = new CertificateRenewer(directory, issuer, clock, this::install);
        this.watch = new CertificateWatch(renewer.certificate(), clock);
    }

    /** The answer to an HTTP-01 challenge, or null. */
    String challengeAnswer(String token) {
        return challenges.get(token);
    }

    boolean active() {
        return https != null;
    }

    boolean isChallengePort(int port) {
        return challenge != null && port == properties.challengePort();
    }

    Status status() {
        String error = portError != null ? portError : renewer.lastError();
        boolean wanted = settings.current().https();
        return new Status(active(), properties.httpsPort(), wanted ? watch.check() : null, wanted ? error : null);
    }

    /** Also called after settings change. Ordering takes a while, so it happens in the background. */
    @Scheduled(initialDelay = 5_000, fixedDelay = 3_600_000)
    void maintain() {
        worker.execute(() -> {
            try {
                apply();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                log.warn("HTTPS not set up: {}", e.toString());
            }
        });
    }

    private void apply() throws InterruptedException {
        var wanted = settings.current();
        portError = null;
        if (!wanted.https()) {
            https = remove(https);
            challenge = remove(challenge);
            return;
        }
        if (wanted.challenge().equals("http-01")) {
            if (challenge == null) challenge = add(plain(properties.challengePort()));
        } else {
            challenge = remove(challenge);
        }
        // a certificate from an earlier run serves at once, even if renewing fails
        if (https == null && Files.exists(renewer.certificate()) && Files.exists(renewer.key())) install();
        renewer.tick(wanted.domain());
        if (renewer.lastError() != null) log.warn("certificate not issued: {}", renewer.lastError());
    }

    private synchronized void install() {
        if (https == null) {
            https = add(secure());
        } else {
            ((AbstractHttp11Protocol<?>) https.getProtocolHandler()).reloadSslHostConfigs();
        }
    }

    private static Connector plain(int port) {
        var connector = new Connector("org.apache.coyote.http11.Http11NioProtocol");
        connector.setPort(port);
        return connector;
    }

    private Connector secure() {
        var connector = plain(properties.httpsPort());
        connector.setScheme("https");
        connector.setSecure(true);
        connector.setProperty("SSLEnabled", "true");
        var host = new SSLHostConfig();
        var certificate = new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.UNDEFINED);
        certificate.setCertificateKeyFile(renewer.key().toAbsolutePath().toString());
        certificate.setCertificateFile(renewer.certificate().toAbsolutePath().toString());
        host.addCertificate(certificate);
        connector.addSslHostConfig(host);
        return connector;
    }

    /** @return null if the port could not be opened; the reason is shown in the web page */
    private Connector add(Connector connector) {
        var service = primary.get().getService();
        try {
            service.addConnector(connector);
            if (connector.getState().isAvailable()) return connector;
        } catch (IllegalArgumentException e) {
            log.warn("connector failed: {}", e.getMessage());
        }
        remove(connector);
        portError = "cannot listen on port " + connector.getPort() + " (in use, or not permitted)";
        return null;
    }

    private Connector remove(Connector connector) {
        if (connector != null) {
            primary.get().getService().removeConnector(connector);
            try {
                connector.destroy();
            } catch (org.apache.catalina.LifecycleException e) {
                log.debug("connector not destroyed: {}", e.getMessage());
            }
        }
        return null;
    }

    @PreDestroy
    void close() {
        worker.shutdownNow();
    }
}
