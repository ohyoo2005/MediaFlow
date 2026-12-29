package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AuthorizationPolicy;
import io.github.ohyoo2005.mediaflow.core.ChannelCatalog;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.Prober;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.RunStore;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(MediaFlowProperties.class)
public class MediaFlowApplication {

    public static void main(String[] args) {
        SpringApplication.run(MediaFlowApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }

    @Bean
    AuthorizationPolicy policy(MediaFlowProperties p, Clock clock) {
        var grants = p.grants().stream().map(g -> new AuthorizationPolicy.Grant(
                g.id(), g.host(), g.pathPrefix(), g.basis(), g.validUntil(), g.lan())).toList();
        return new AuthorizationPolicy(grants, p.blockedKeywords(), clock);
    }

    @Bean(destroyMethod = "close")
    SafeFetcher fetcher(AuthorizationPolicy policy) {
        return new SafeFetcher(policy);
    }

    @Bean
    ChannelCatalog catalog(MediaFlowProperties p) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        for (var group : p.channels()) {
            for (var channel : group.items()) {
                groups.computeIfAbsent(group.group(), k -> new ArrayList<>()).add(channel.name());
                if (channel.aliases() != null) aliases.put(channel.name(), channel.aliases());
            }
        }
        return new ChannelCatalog(groups, aliases);
    }

    @Bean
    IptvEngine engine(AuthorizationPolicy policy, SafeFetcher fetcher, ChannelCatalog catalog,
                      MediaFlowProperties p, Clock clock) throws IOException {
        var sources = p.sources().stream().map(s -> new IptvEngine.Source(s.id(), s.location())).toList();
        var settings = new IptvEngine.Settings(p.streamsPerChannel(), p.concurrency(), p.perHost(),
                p.minKilobytesPerSecond(), p.dataDirectory());
        return new IptvEngine(policy, fetcher, new Prober(fetcher, p.probeTimeout(), p.ffprobe()),
                catalog, sources, settings, clock);
    }

    @Bean
    RunStore runStore(MediaFlowProperties p, Clock clock) {
        return new RunStore(p.dataDirectory().resolve("history.db"), clock);
    }

    @Bean(destroyMethod = "close")
    Restreamer restreamer(SafeFetcher fetcher, MediaFlowProperties p, Clock clock) {
        return new Restreamer(fetcher, p.ffmpeg(), p.dataDirectory().resolve("hls"), p.maxRestreams(), clock);
    }
}
