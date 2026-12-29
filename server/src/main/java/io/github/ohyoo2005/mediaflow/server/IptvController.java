package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.Ids;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.Playlists;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.RunStore;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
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

    private static final Pattern SEGMENT = Pattern.compile("index(\\d{1,9})\\.ts");

    private final IptvEngine engine;
    private final Restreamer restreamer;
    private final Jobs jobs;

    private final MediaFlowProperties properties;

    private final RunStore store;

    IptvController(IptvEngine engine, Restreamer restreamer, Jobs jobs, MediaFlowProperties properties,
                   RunStore store) {
        this.store = store;
        this.properties = properties;
        this.engine = engine;
        this.restreamer = restreamer;
        this.jobs = jobs;
    }

    @GetMapping(value = "/playlist.m3u", produces = "audio/x-mpegurl;charset=UTF-8")
    String m3u() {
        String token = properties.playlistToken().isEmpty() ? "" : "?token=" + properties.playlistToken();
        String guide = jobs.epg() == null ? null : base() + "/epg.xml" + token;
        return Playlists.m3u(engine.streams(), guide, playUrl());
    }

    @GetMapping(value = "/playlist.txt", produces = "text/plain;charset=UTF-8")
    String txt() {
        return Playlists.txt(engine.streams(), playUrl());
    }

    @GetMapping(value = "/epg.xml", produces = "application/xml;charset=UTF-8")
    ResponseEntity<String> epg() {
        return jobs.epg() == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(jobs.epg());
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
        return status;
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

    /** RTSP channels only; the key selects a published stream, never an arbitrary URL. */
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
        var path = directory.resolve(playlist ? "index.m3u8" : "index" + Integer.parseInt(segment.group(1)) + ".ts");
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
        return s -> s.url().startsWith("rtsp:") ? base + "/hls/" + key(s) + "/index.m3u8" : s.url();
    }
}
