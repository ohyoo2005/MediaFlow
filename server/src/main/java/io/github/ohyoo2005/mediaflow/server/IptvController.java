package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.ChannelCatalog;
import io.github.ohyoo2005.mediaflow.core.ConfigService;
import io.github.ohyoo2005.mediaflow.core.Ids;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.LogoLibrary;
import io.github.ohyoo2005.mediaflow.core.Playlists;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.RunStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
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

    private static final Pattern SEGMENT = Pattern.compile("index(\\d{1,12})\\.ts");

    private final IptvEngine engine;
    private final Restreamer restreamer;
    private final Jobs jobs;

    private final MediaFlowProperties properties;

    private final RunStore store;

    private final LogoLibrary logos;

    private final ChannelCatalog catalog;

    private final ConfigService config;

    private final CertificateMonitor certificate;

    IptvController(IptvEngine engine, Restreamer restreamer, Jobs jobs, MediaFlowProperties properties,
                   RunStore store, LogoLibrary logos, ChannelCatalog catalog,
                   ConfigService config, CertificateMonitor certificate) {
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

    @GetMapping(value = "/playlist.m3u", produces = "audio/x-mpegurl;charset=UTF-8")
    ResponseEntity<String> m3u(@RequestParam(required = false) String ip) {
        var streams = streams(ip);
        if (streams == null) return ResponseEntity.badRequest().build();
        String guide = jobs.epg() == null ? null : base() + "/epg.xml" + tokenQuery();
        return ResponseEntity.ok(Playlists.m3u(streams, guide, playUrl(), logoUrl()));
    }

    @GetMapping(value = "/playlist.txt", produces = "text/plain;charset=UTF-8")
    ResponseEntity<String> txt(@RequestParam(required = false) String ip) {
        var streams = streams(ip);
        if (streams == null) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(Playlists.txt(streams, playUrl()));
    }

    /** @return null for an unknown address family */
    private List<IptvEngine.Stream> streams(String ip) {
        if (ip == null) return engine.streams();
        if (ip.equals("4")) return engine.streams(4);
        return ip.equals("6") ? engine.streams(6) : null;
    }

    private String tokenQuery() {
        return properties.playlistToken().isEmpty() ? "" : "?token=" + properties.playlistToken();
    }

    /** Own directory first, then the configured template, then what an authorized source announced. */
    private Function<IptvEngine.Stream, String> logoUrl() {
        String base = base();
        var cache = new HashMap<String, String>();
        return stream -> cache.computeIfAbsent(stream.channelId(), id -> {
            if (logos.find(stream.name()).isPresent()) return base + "/logos/" + id + tokenQuery();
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
        var file = catalog.all().stream().filter(c -> c.id().equals(id)).findFirst()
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
        return status;
    }

    public record Restream(String channel, boolean running, int failures, String lastError) {}

    @GetMapping("/api/v1/restreams")
    List<Restream> restreams() {
        var names = new HashMap<String, String>();
        engine.streams().forEach(s -> names.put(key(s), s.name()));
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

    /** RTSP and RTMP channels only; the key selects a published stream, never an arbitrary URL. */
    @GetMapping("/hls/{key}/{file}")
    ResponseEntity<Resource> hls(@PathVariable String key, @PathVariable String file)
            throws IOException, InterruptedException {
        var stream = engine.streams().stream().filter(s -> key(s).equals(key)).findFirst();
        var segment = SEGMENT.matcher(file);
        boolean playlist = file.equals("index.m3u8");
        if (stream.isEmpty() || !(playlist || segment.matches())) {
            return ResponseEntity.notFound().build();
        }
        // nothing from the request reaches the file system: both names are rebuilt on the server
        var directory = restreamer.open(key(stream.get()), stream.get().url());
        if (directory == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        var path = directory.resolve(playlist ? "index.m3u8" : "index" + Long.parseLong(segment.group(1)) + ".ts");
        for (int i = 0; i < 100 && !Files.exists(path); i++) Thread.sleep(100);
        if (!Files.exists(path)) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        String type = !playlist ? "video/mp2t" : "application/vnd.apple.mpegurl";
        return ResponseEntity.ok().header("Content-Type", type).header("Cache-Control", "no-cache")
                .body(new FileSystemResource(path));
    }

    /** Unguessable when a playlist token is set, so segment requests need no query string. */
    private String key(IptvEngine.Stream stream) {
        return Ids.of(properties.playlistToken() + "\n" + stream.url());
    }

    private String base() {
        String configured = properties.publicUrl();
        if (!configured.isBlank()) return configured.replaceAll("/+$", "");
        return ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
    }

    private Function<IptvEngine.Stream, String> playUrl() {
        String base = base();
        return s -> Restreamer.handles(s.url()) ? base + "/hls/" + key(s) + "/index.m3u8" : s.url();
    }
}
