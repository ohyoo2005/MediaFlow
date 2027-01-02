package app.mediaflow.server;

import app.mediaflow.core.AddressMemory;
import app.mediaflow.core.AdminCredential;
import app.mediaflow.core.Advisor;
import app.mediaflow.core.AuthorizationPolicy;
import app.mediaflow.core.ConfigService;
import app.mediaflow.core.DeviceRegistry;
import app.mediaflow.core.IptvEngine;
import app.mediaflow.core.UpgradeSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Looks over this installation every hour, so that the owner only has to when something needs them. */
@RestController
class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);
    private static final int FAILURES = 3;
    private static final Duration DEVICE_NOTICE = Duration.ofDays(14);

    private final IptvEngine engine;
    private final ConfigService config;
    private final MediaFlowProperties properties;
    private final AdminCredential credential;
    private final DeviceRegistry devices;
    private final Jobs jobs;
    private final CertificateMonitor certificate;
    private final ServiceAddresses addresses;
    private final AddressMemory memory;
    private final Clock clock;
    private final String build;
    private volatile Set<String> reported = Set.of();

    HealthController(IptvEngine engine, ConfigService config, MediaFlowProperties properties,
                     AdminCredential credential, DeviceRegistry devices, Jobs jobs, CertificateMonitor certificate,
                     ServiceAddresses addresses, AddressMemory memory, Clock clock,
                     ObjectProvider<BuildProperties> build) {
        this.build = MediaFlowApplication.buildId(build);
        this.engine = engine;
        this.config = config;
        this.properties = properties;
        this.credential = credential;
        this.devices = devices;
        this.jobs = jobs;
        this.certificate = certificate;
        this.addresses = addresses;
        this.memory = memory;
        this.clock = clock;
    }

    @GetMapping("/api/v1/health/report")
    Map<String, List<Advisor.Notice>> report() throws IOException {
        return Map.of("notices", review());
    }

    @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT1H")
    void check() {
        try {
            var notices = review();
            notices.stream().filter(n -> !reported.contains(n.code()))
                    .forEach(n -> log.warn("needs attention: {}", n.code()));
            reported = notices.stream().map(Advisor.Notice::code).collect(Collectors.toSet());
        } catch (IOException e) {
            log.warn("self-check incomplete: {}", e.getMessage());
        }
    }

    private List<Advisor.Notice> review() throws IOException {
        var managed = config.current();
        var validUntil = new ArrayList<LocalDate>();
        properties.grants().forEach(g -> validUntil.add(g.validUntil()));
        managed.grants().stream().map(AuthorizationPolicy.Grant::validUntil).forEach(validUntil::add);
        validUntil.removeIf(Objects::isNull);
        var last = engine.lastReport();
        var tls = certificate.status();
        var failing = engine.sourceStatus().stream().filter(s -> s.failures() >= FAILURES)
                .map(IptvEngine.SourceStatus::id).limit(5).toList();
        var previous = properties.publicUrl().isBlank() ? memory.observe(addresses.lan()).orElse(null) : null;
        // before the first refresh has finished there is nothing to complain about yet
        int streams = last == null ? 1 : engine.streams().size();
        var notices = new ArrayList<>(Advisor.review(new Advisor.Facts(LocalDate.now(clock), clock.instant(),
                properties.sources().size() + managed.sources().size(), validUntil,
                credential.initialPassword().isPresent(), streams, last == null ? null : last.finishedAt(),
                jobs.interval(), failing, Files.getFileStore(properties.dataDirectory()).getUsableSpace(),
                engine.mediaInspectionAvailable(), tls == null ? null : tls.state().name(),
                devices.expiringWithin(DEVICE_NOTICE), devices.damaged(), previous)));
        if (!UpgradeSnapshot.recorded(properties.dataDirectory(), build)) {
            notices.add(new Advisor.Notice("warn", "upgrade-backup",
                    "升级前的数据副本没有做成，请检查磁盘空间和目录权限，然后重启服务。"));
        }
        return List.copyOf(notices);
    }
}
