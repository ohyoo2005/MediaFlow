package app.mediaflow.server;

import app.mediaflow.core.ChannelCatalog;
import app.mediaflow.core.ConfigService;
import app.mediaflow.core.Ids;
import app.mediaflow.core.IptvEngine;
import app.mediaflow.core.LivePlayback;
import app.mediaflow.core.LogoLibrary;
import app.mediaflow.core.Playlists;
import app.mediaflow.core.Restreamer;
import app.mediaflow.core.RunStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.GZIPOutputStream;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
public class IptvController {

    private static final String STAMP = "update-time";

    private final IptvEngine engine;
    private final Restreamer restreamer;
    private final StreamKeys keys;
    private final Jobs jobs;

    private final MediaFlowProperties properties;

    private final RunStore store;

    private final LogoLibrary logos;

    private final ChannelCatalog catalog;

    private final ConfigService config;

    private final CertificateMonitor certificate;

    IptvController(IptvEngine engine, Restreamer restreamer, Jobs jobs, MediaFlowProperties properties,
                   RunStore store, LogoLibrary logos, ChannelCatalog catalog,
                   ConfigService config, CertificateMonitor certificate, StreamKeys keys) {
        this.keys = keys;
        this.certificate = certificate;
        this.config = config;
        this.logos = logos;
        this.catalog = catalog;
        this.store = store;
        this.properties = properties;
        this.engine = engine;
        this.restreamer = restreamer;
        this.jobs = jobs;
    }

    /** True until a source exists: the first start then opens the set-up page instead of the player. */
    boolean empty() {
        return properties.sources().isEmpty() && config.current().sources().isEmpty();
    }

    /** {@code mode=auto}: one entry per channel, switched between lines by the server. */
    @GetMapping(value = "/playlist.m3u", produces = "audio/x-mpegurl;charset=UTF-8")
    ResponseEntity<String> m3u(@RequestParam(required = false) String ip,
                               @RequestParam(required = false) String mode,
                               @RequestParam(required = false) String q) {
        var streams = streams(ip);
        if (streams == null || !(mode == null || mode.equals("auto"))) return ResponseEntity.badRequest().build();
        String guide = jobs.epg() == null ? null : base() + "/epg.xml" + keys.tokenQuery();
        // a linked device gets addresses on this server only, so sources stay private and revoking works
        if (mode == null && !DeviceLink.current()) {
            return tagged(Playlists.m3u(streams, guide, playUrl(), logoUrl()));
        }
        return tagged(Playlists.m3u(perChannel(streams), guide, channelUrl("smooth".equals(q)), logoUrl()));
    }

    /** With a version, so a player that already has this list is told so instead of being sent it again. */
    private static ResponseEntity<String> tagged(String body) {
        return ResponseEntity.ok().eTag("\"" + Ids.of(body) + "\"").cacheControl(CacheControl.noCache()).body(body);
    }

    private static List<IptvEngine.Stream> perChannel(List<IptvEngine.Stream> streams) {
        var first = new LinkedHashMap<String, IptvEngine.Stream>();
        // the time-stamp entry is not a channel the server can switch between
        streams.stream().filter(s -> !s.channelId().equals(STAMP))
                .forEach(s -> first.putIfAbsent(s.channelId(), s));
        return List.copyOf(first.values());
    }

    private Function<IptvEngine.Stream, String> channelUrl(boolean smooth) {
        String base = base();
        String token = keys.tokenQuery();
        String query = smooth ? token + (token.isEmpty() ? "?" : "&") + "q=smooth" : token;
        return s -> base + "/live/" + s.channelId() + "/index.m3u8" + query;
    }

    @GetMapping(value = "/playlist.txt", produces = "text/plain;charset=UTF-8")
    ResponseEntity<String> txt(@RequestParam(required = false) String ip) {
        var streams = streams(ip);
        if (streams == null) return ResponseEntity.badRequest().build();
        if (!DeviceLink.current()) return tagged(Playlists.txt(streams, playUrl()));
        return tagged(Playlists.txt(perChannel(streams), channelUrl(false)));
    }

    /** @return null for an unknown address family */
    private List<IptvEngine.Stream> streams(String ip) {
        if (ip == null) return stamped(allowed(engine.streams()));
        if (ip.equals("4")) return allowed(engine.streams(4));
        return ip.equals("6") ? allowed(engine.streams(6)) : null;
    }

    private static List<IptvEngine.Stream> allowed(List<IptvEngine.Stream> streams) {
        return streams.stream().filter(s -> DeviceLink.allows(s.group())).toList();
    }

    /** On request, the first entry shows when the list was made; it plays the first channel. */
    private List<IptvEngine.Stream> stamped(List<IptvEngine.Stream> streams) {
        var report = engine.lastReport();
        if (!properties.showUpdateTime() || report == null || streams.isEmpty()) return streams;
        String time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault()).format(report.finishedAt());
        var all = new ArrayList<IptvEngine.Stream>();
        all.add(new IptvEngine.Stream(STAMP, "更新时间", time, streams.getFirst().url()));
        all.addAll(streams);
        return all;
    }

    /** Own directory first, then the configured template, then what an authorized source announced. */
    private Function<IptvEngine.Stream, String> logoUrl() {
        String base = base();
        boolean linked = DeviceLink.current();
        var cache = new HashMap<String, String>();
        return stream -> cache.computeIfAbsent(stream.channelId(), id -> {
            if (logos.find(stream.name()).isPresent()) return base + "/logos/" + id + keys.tokenQuery();
            // an outside address may carry the provider's credentials, and revoking cannot take it back
            if (linked) return null;
            if (!properties.logoUrlTemplate().isEmpty()) {
                return properties.logoUrlTemplate().replace("{name}",
                        URLEncoder.encode(stream.name(), StandardCharsets.UTF_8).replace("+", "%20"));
            }
            return engine.sourceLogo(id).orElse(null);
        });
    }

    /** The id only selects a catalog channel; the file is found by listing the logo directory. */
    @GetMapping("/logos/{id}")
    ResponseEntity<Resource> logo(@PathVariable String id) {
        var file = catalog.all().stream().filter(c -> c.id().equals(id) && DeviceLink.allows(c.group())).findFirst()
                .flatMap(c -> logos.find(c.name()));
        if (file.isEmpty()) return ResponseEntity.notFound().build();
        var resource = new FileSystemResource(file.get());
        return ResponseEntity.ok()
                .contentType(MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM))
                .header("X-Content-Type-Options", "nosniff")
                .body(resource);
    }

    @GetMapping(value = "/epg.xml", produces = "application/xml;charset=UTF-8")
    ResponseEntity<String> epg() {
        return jobs.epg() == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(jobs.epg());
    }

    @GetMapping(value = "/epg.xml.gz", produces = "application/gzip")
    ResponseEntity<byte[]> epgGzip() throws IOException {
        String guide = jobs.epg();
        if (guide == null) return ResponseEntity.notFound().build();
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(guide.getBytes(StandardCharsets.UTF_8));
        }
        return ResponseEntity.ok(bytes.toByteArray());
    }

    @GetMapping("/api/v1/unmatched")
    List<IptvEngine.Unmatched> unmatched() {
        return engine.unmatched();
    }

    @GetMapping("/api/v1/status")
    Object status() {
        var status = new LinkedHashMap<String, Object>();
        status.put("running", jobs.refreshes().isRunning());
        status.put("progress", engine.progress());
        status.put("streams", engine.streams().size());
        status.put("historyAvailable", store.available());
        status.put("mediaInspection", engine.mediaInspectionAvailable());
        status.put("lastReport", engine.lastReport());
        status.put("managedConfig", config.status());
        status.put("tls", certificate.status());
        // lets the management page notice channels that were taken over meanwhile
        status.put("configRevision", config.current().revision());
        return status;
    }

    public record Restream(String channel, boolean running, int failures, String lastError) {}

    @GetMapping("/api/v1/restreams")
    List<Restream> restreams() {
        var names = new HashMap<String, String>();
        engine.streams().forEach(s -> {
            names.put(keys.of(s), s.name());
            names.put(keys.of(s) + LivePlayback.SMOOTH, s.name() + "（流畅）");
        });
        return restreamer.status().stream().map(r -> new Restream(names.getOrDefault(r.key(), r.key()),
                r.running(), r.failures(), r.lastError())).toList();
    }

    @GetMapping("/api/v1/missing")
    List<ChannelCatalog.Channel> missing() {
        return engine.missing();
    }

    @GetMapping("/api/v1/sources/status")
    List<IptvEngine.SourceStatus> sourceStatus() {
        return engine.sourceStatus();
    }

    @PostMapping("/api/v1/refresh")
    ResponseEntity<Object> refresh() {
        var id = jobs.refreshes().start("manual");
        if (id.isEmpty()) return ResponseEntity.status(HttpStatus.CONFLICT).build();
        return ResponseEntity.accepted().body(Map.of("runId", id.getAsLong()));
    }

    @DeleteMapping("/api/v1/refresh")
    ResponseEntity<Void> cancel() {
        return jobs.refreshes().cancel()
                ? ResponseEntity.accepted().build()
                : ResponseEntity.notFound().build();
    }

    @GetMapping("/api/v1/runs")
    ResponseEntity<List<RunStore.Run>> runs(@RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > 200) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(store.recent(limit));
    }

    @GetMapping("/api/v1/runs/{id}")
    ResponseEntity<RunStore.Run> run(@PathVariable long id) {
        return ResponseEntity.of(store.find(id));
    }

    private String base() {
        String configured = properties.publicUrl();
        if (!configured.isBlank()) return configured.replaceAll("/+$", "") + DeviceLink.contextPath();
        return ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
    }

    private Function<IptvEngine.Stream, String> playUrl() {
        String base = base();
        return s -> Restreamer.handles(s.url()) ? base + "/hls/" + keys.of(s) + "/index.m3u8" : s.url();
    }
}
