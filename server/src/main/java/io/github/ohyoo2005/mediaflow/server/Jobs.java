package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.ChannelCatalog;
import io.github.ohyoo2005.mediaflow.core.EpgMerger;
import io.github.ohyoo2005.mediaflow.core.GuideStore;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.RefreshService;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.RunStore;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import java.time.Duration;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Locale;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class Jobs {

    private static final Logger log = LoggerFactory.getLogger(Jobs.class);

    private final IptvEngine engine;
    private final Restreamer restreamer;
    private final SafeFetcher fetcher;
    private final ChannelCatalog catalog;
    private final MediaFlowProperties properties;
    private final MeterRegistry meters;
    private final RefreshService refreshes;
    private final GuideStore guides;
    private volatile String epg;

    private final RuntimeSettings settings;
    private final java.time.Clock clock;
    private final Duration configuredInterval;
    private volatile java.time.Instant lastInterval;

    Jobs(IptvEngine engine, Restreamer restreamer, SourceFetcher fetcher, ChannelCatalog catalog, MediaFlowProperties properties,
         MeterRegistry meters, RunStore store, GuideStore guides, RuntimeSettings settings,
         java.time.Clock clock,
         @org.springframework.beans.factory.annotation.Value("${mediaflow.refresh-interval:PT6H}")
         Duration configuredInterval) {
        this.settings = settings;
        this.clock = clock;
        this.configuredInterval = configuredInterval;
        this.lastInterval = clock.instant();
        this.guides = guides;
        this.epg = guides.load().orElse(null);
        this.engine = engine;
        this.restreamer = restreamer;
        this.fetcher = fetcher.fetcher();
        this.catalog = catalog;
        this.properties = properties;
        this.meters = meters;
        this.refreshes = new RefreshService(engine, store, properties.refreshTimeout(), this::completed);
        Gauge.builder("mediaflow.streams.published", engine, e -> e.streams().size()).register(meters);
    }

    String epg() {
        return epg;
    }

    RefreshService refreshes() {
        return refreshes;
    }

    @Scheduled(initialDelayString = "${mediaflow.refresh-initial-delay:PT5S}")
    public void startupRefresh() {
        refreshes.start("startup");
    }

    /** Checked every minute so a changed period applies at once. Disabled when a cron expression is set. */
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    public void intervalRefresh() {
        var now = clock.instant();
        if ("-".equals(properties.refreshCron())
                && !now.isBefore(lastInterval.plus(settings.refreshInterval(configuredInterval)))) {
            lastInterval = now;
            refreshes.start("interval");
        }
    }

    @Scheduled(cron = "${mediaflow.refresh-cron:-}")
    public void cronRefresh() {
        refreshes.start("cron");
    }

    private void completed(RefreshService.Outcome outcome) {
        meters.timer("mediaflow.refresh", "outcome", outcome.status().name().toLowerCase(Locale.ROOT))
                .record(outcome.duration());
        var report = outcome.report();
        if (report == null) return;
        log.info("refresh finished: {}", report);
        report.rejected().forEach((reason, count) ->
                meters.counter("mediaflow.candidates.rejected", "reason", reason).increment(count));
        try {
            refreshEpg();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    void close() {
        refreshes.close();
    }

    private void refreshEpg() throws InterruptedException {
        var documents = new ArrayList<byte[]>();
        var urls = new java.util.LinkedHashSet<>(properties.epgSources());
        if (properties.sourceGuides()) urls.addAll(engine.sourceGuides());
        for (String url : urls) {
            try {
                var result = fetcher.fetch(url, 16 * 1024 * 1024, Duration.ofSeconds(60));
                if (!result.truncated()) documents.add(result.body());
                else log.warn("guide incomplete or too large: {}", url);
            } catch (java.io.IOException e) {
                log.warn("guide unavailable: {} ({})", url, e.getMessage());
            }
        }
        if (documents.isEmpty()) return;
        var merged = EpgMerger.merge(documents, catalog, properties.epgTimeShift());
        if (merged.brokenDocuments() > 0) log.warn("{} guide(s) could not be parsed", merged.brokenDocuments());
        if (merged.xml() == null) return; // keep the previous guide
        epg = merged.xml();
        try {
            guides.save(epg);
        } catch (java.io.IOException e) {
            log.warn("guide not saved: {}", e.getMessage());
        }
    }

    /** Also restarts, on the next request, processes that stalled. */
    @Scheduled(fixedDelay = 5000)
    public void stopIdleRestreams() {
        restreamer.stopIdle(Duration.ofSeconds(60));
    }
}
