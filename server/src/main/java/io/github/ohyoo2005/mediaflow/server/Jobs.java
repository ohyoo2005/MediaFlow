package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.ChannelCatalog;
import io.github.ohyoo2005.mediaflow.core.EpgMerger;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import java.time.Duration;
import java.util.ArrayList;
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
    private volatile String epg;

    Jobs(IptvEngine engine, Restreamer restreamer, SafeFetcher fetcher, ChannelCatalog catalog, MediaFlowProperties properties,
         MeterRegistry meters) {
        this.engine = engine;
        this.restreamer = restreamer;
        this.fetcher = fetcher;
        this.catalog = catalog;
        this.properties = properties;
        this.meters = meters;
        Gauge.builder("mediaflow.streams.published", engine, e -> e.streams().size()).register(meters);
    }

    String epg() {
        return epg;
    }

    /** Runs on its own thread so a long refresh never delays other scheduled work. */
    @Scheduled(initialDelayString = "${mediaflow.refresh-initial-delay:PT5S}",
            fixedDelayString = "${mediaflow.refresh-interval:PT6H}")
    public void scheduledRefresh() {
        Thread.ofVirtual().name("refresh").start(this::refresh);
    }

    void refresh() {
        long started = System.nanoTime();
        String outcome = "failure";
        try {
            var report = engine.refresh();
            if (report == null) return;
            log.info("refresh finished: {}", report);
            report.rejected().forEach((reason, count) ->
                    meters.counter("mediaflow.candidates.rejected", "reason", reason).increment(count));
            outcome = report.keptPrevious() || !report.sourceErrors().isEmpty() ? "degraded" : "success";
            refreshEpg();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("refresh failed", e);
        }
        meters.timer("mediaflow.refresh", "outcome", outcome)
                .record(Duration.ofNanos(System.nanoTime() - started));
    }

    private void refreshEpg() throws InterruptedException {
        var documents = new ArrayList<byte[]>();
        for (String url : properties.epgSources()) {
            try {
                var result = fetcher.fetch(url, 16 * 1024 * 1024, Duration.ofSeconds(60));
                if (!result.truncated()) documents.add(result.body());
                else log.warn("guide incomplete or too large: {}", url);
            } catch (java.io.IOException e) {
                log.warn("guide unavailable: {} ({})", url, e.getMessage());
            }
        }
        if (documents.isEmpty()) return;
        try {
            epg = EpgMerger.merge(documents, catalog);
        } catch (Exception e) {
            log.warn("guide could not be parsed: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 15000)
    public void stopIdleRestreams() {
        restreamer.stopIdle(Duration.ofSeconds(60));
    }
}
