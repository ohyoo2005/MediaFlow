package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AuditLog;
import io.github.ohyoo2005.mediaflow.core.AuthorizationPolicy;
import io.github.ohyoo2005.mediaflow.core.Autostart;
import io.github.ohyoo2005.mediaflow.core.BundledTools;
import io.github.ohyoo2005.mediaflow.core.ChannelCatalog;
import io.github.ohyoo2005.mediaflow.core.ChannelFiles;
import io.github.ohyoo2005.mediaflow.core.ConfigService;
import io.github.ohyoo2005.mediaflow.core.DataDirectoryLock;
import io.github.ohyoo2005.mediaflow.core.Desktop;
import io.github.ohyoo2005.mediaflow.core.GuideStore;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.LogCipher;
import io.github.ohyoo2005.mediaflow.core.LivePlayback;
import io.github.ohyoo2005.mediaflow.core.LineHealth;
import io.github.ohyoo2005.mediaflow.core.LogoLibrary;
import io.github.ohyoo2005.mediaflow.core.ManagedConfigStore;
import io.github.ohyoo2005.mediaflow.core.PlaybackProxy;
import io.github.ohyoo2005.mediaflow.core.Prober;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.RunStore;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(MediaFlowProperties.class)
public class MediaFlowApplication {

    public static void main(String[] args) {
        if (List.of(args).contains("--export-log") || Launcher.desktop(args)) Launcher.run(args);
        else SpringApplication.run(MediaFlowApplication.class, args);
    }

    /** The application packages carry FFmpeg next to the jar. */
    private static String tool(String configured) {
        return BundledTools.locate(configured,
                Desktop.jarDirectory(System.getProperty("java.class.path")).orElse(null));
    }

    @Bean
    PlaybackProxy playbackProxy(SafeFetcher fetcher, LineHealth health) {
        return new PlaybackProxy(fetcher, "/play/r/", 20_000, health);
    }

    @Bean
    LineHealth lineHealth(Clock clock) {
        return new LineHealth(clock);
    }

    @Bean
    LivePlayback livePlayback(PlaybackProxy proxy, Restreamer restreamer, LineHealth health, StreamKeys keys,
                              PrimaryConnector primary) {
        return new LivePlayback(proxy, restreamer, health, keys::of,
                key -> "http://127.0.0.1:" + primary.get().getLocalPort() + "/relay/" + key);
    }

    @Bean
    @DependsOn("dataDirectoryLock")
    LogCipher logCipher(MediaFlowProperties p) throws IOException {
        return new LogCipher(p.dataDirectory().resolve("log.key"));
    }

    @Bean
    Autostart autostart() {
        return new Autostart(System.getProperty("os.name"), System.getenv(),
                Path.of(System.getProperty("user.home")));
    }

    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }

    @Bean
    AuthorizationPolicy policy(ConfigService.Base base, MediaFlowProperties p, Clock clock) {
        return new AuthorizationPolicy(base.grants(), p.blockedKeywords(), clock).requireHttps(p.requireHttps());
    }

    @Bean(destroyMethod = "close")
    SafeFetcher fetcher(AuthorizationPolicy policy) {
        return new SafeFetcher(policy);
    }

    /** Sources and guides may go through the proxy set in the web page; streams never do. */
    @Bean(destroyMethod = "close")
    SourceFetcher sourceFetcher(AuthorizationPolicy policy, RuntimeSettings settings) {
        return new SourceFetcher(new SafeFetcher(policy, () -> settings.current().proxyAddress()));
    }

    @Bean
    @DependsOn("dataDirectoryLock")
    RuntimeSettings runtimeSettings(MediaFlowProperties p) {
        return new RuntimeSettings(p.dataDirectory().resolve("settings.properties"));
    }

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> rememberConnector(PrimaryConnector primary) {
        return factory -> factory.addConnectorCustomizers(primary);
    }

    @Bean
    ConfigService.Base baseConfig(MediaFlowProperties p) throws IOException {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        if (!p.templateFile().isEmpty()) {
            ChannelFiles.template(Path.of(p.templateFile()))
                    .forEach((group, names) -> groups.put(group, new ArrayList<>(names)));
        }
        if (!p.aliasFile().isEmpty()) {
            ChannelFiles.aliases(Path.of(p.aliasFile()))
                    .forEach((name, others) -> aliases.put(name, new ArrayList<>(others)));
        }
        for (var group : p.channels()) {
            for (var channel : group.items()) {
                groups.computeIfAbsent(group.group(), k -> new ArrayList<>()).add(channel.name());
                if (channel.aliases() != null) {
                    aliases.computeIfAbsent(channel.name(), k -> new ArrayList<>()).addAll(channel.aliases());
                }
            }
        }
        var grants = p.grants().stream().map(g -> new AuthorizationPolicy.Grant(
                g.id(), g.host(), g.pathPrefix(), g.basis(), g.validUntil(), g.lan())).toList();
        var sources = p.sources().stream()
                .map(s -> new IptvEngine.Source(s.id(), s.location(), s.userAgent())).toList();
        return new ConfigService.Base(grants, groups, aliases, sources);
    }

    @Bean
    ChannelCatalog catalog(ConfigService.Base base) {
        return new ChannelCatalog(base.groups(), base.aliases());
    }

    @Bean
    @DependsOn("dataDirectoryLock")
    AuditLog auditLog(MediaFlowProperties p, Clock clock, LogCipher cipher) {
        return new AuditLog(p.dataDirectory().resolve("audit.log"), clock, cipher);
    }

    /** Applies what was added through the API before the engine reads its snapshot. */
    @Bean
    @DependsOn("dataDirectoryLock")
    ConfigService configService(MediaFlowProperties p, ConfigService.Base base,
                                AuditLog audit, AuthorizationPolicy policy, ChannelCatalog catalog) {
        return new ConfigService(base, new ManagedConfigStore(p.dataDirectory().resolve("managed.tsv")),
                audit, policy, catalog);
    }

    @Bean(destroyMethod = "close")
    DataDirectoryLock dataDirectoryLock(MediaFlowProperties p) throws IOException {
        return DataDirectoryLock.acquire(p.dataDirectory());
    }

    @Bean
    @DependsOn("dataDirectoryLock")
    IptvEngine engine(AuthorizationPolicy policy, SafeFetcher fetcher, ChannelCatalog catalog,
                      MediaFlowProperties p, Clock clock, ConfigService config, ConfigService.Base base,
                      Restreamer restreamer, SourceFetcher sources) throws IOException {
        var settings = new IptvEngine.Settings(p.streamsPerChannel(), p.concurrency(), p.perHost(),
                p.minKilobytesPerSecond(), p.dataDirectory(), p.selection());
        var engine = new IptvEngine(policy, fetcher, new Prober(fetcher, p.probeTimeout(), tool(p.ffprobe())),
                catalog, base.sources(), settings, clock).sourcesVia(sources.fetcher())
                .relaxSpeedWhenEmpty(p.relaxSpeed());
        // running restreams may belong to what was just revoked; they restart on demand if still allowed
        config.attach(engine, () -> restreamer.stopIdle(Duration.ofMillis(-1)));
        return engine;
    }

    @Bean
    LogoLibrary logos(MediaFlowProperties p) {
        return new LogoLibrary(p.logoDirectory().isEmpty() ? null : Path.of(p.logoDirectory()));
    }

    @Bean
    @DependsOn("dataDirectoryLock")
    GuideStore guideStore(MediaFlowProperties p) {
        return new GuideStore(p.dataDirectory().resolve("epg.xml"));
    }

    @Bean
    @DependsOn("dataDirectoryLock")
    RunStore runStore(MediaFlowProperties p, Clock clock) {
        return new RunStore(p.dataDirectory().resolve("history.db"), clock);
    }

    @Bean(destroyMethod = "close")
    @DependsOn("dataDirectoryLock")
    Restreamer restreamer(SafeFetcher fetcher, MediaFlowProperties p, Clock clock) {
        // the lock comes first: starting removes left-over segments, which must not be a running instance's
        var options = new Restreamer.Options(p.restreamVideo(), p.restreamMaxHeight(),
                Restreamer.Options.defaults().stallTimeout());
        return new Restreamer(fetcher, tool(p.ffmpeg()), p.dataDirectory().resolve("hls"), p.maxRestreams(), clock, options);
    }
}
