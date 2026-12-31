package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.LogoLibrary;
import io.github.ohyoo2005.mediaflow.core.PlaybackProxy;
import io.github.ohyoo2005.mediaflow.core.Playlists;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Playback: the built-in player's list, the same-origin proxy and the restreams. */
@RestController
class PlayController {

    private static final Pattern SEGMENT = Pattern.compile("index(\\d{1,12})\\.ts");
    private static final String HLS = "application/vnd.apple.mpegurl";

    private final IptvEngine engine;
    private final StreamKeys keys;
    private final Restreamer restreamer;
    private final PlaybackProxy proxy;
    private final SafeFetcher fetcher;
    private final LogoLibrary logos;
    private final Jobs jobs;
    private final PrimaryConnector primary;
    private final Map<String, InputStream> relays = new ConcurrentHashMap<>();

    PlayController(IptvEngine engine, StreamKeys keys, Restreamer restreamer, PlaybackProxy proxy,
                   SafeFetcher fetcher, LogoLibrary logos, Jobs jobs, PrimaryConnector primary) {
        this.engine = engine;
        this.keys = keys;
        this.restreamer = restreamer;
        this.proxy = proxy;
        this.fetcher = fetcher;
        this.logos = logos;
        this.jobs = jobs;
        this.primary = primary;
    }

    /** Every address is on this server, so the page needs no permission to reach anywhere else. */
    @GetMapping(value = "/player/playlist.m3u", produces = "audio/x-mpegurl;charset=UTF-8")
    String playlist() {
        String guide = jobs.epg() == null ? null : "/epg.xml" + keys.tokenQuery();
        return Playlists.m3u(engine.streams(), guide, s -> "/play/" + keys.of(s) + "/index.m3u8",
                s -> logos.find(s.name()).isPresent() ? "/logos/" + s.channelId() + keys.tokenQuery()
                        : engine.sourceLogo(s.channelId()).orElse(null));
    }

    @GetMapping("/play/{key}/index.m3u8")
    ResponseEntity<byte[]> play(@PathVariable String key) throws IOException, InterruptedException {
        var stream = keys.find(key);
        if (stream.isEmpty()) return ResponseEntity.notFound().build();
        if (!Restreamer.handles(stream.get().url())) {
            var hls = proxy.open(stream.get().url());
            if (hls.isPresent()) return media(hls.get());
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/hls/" + key + "/index.m3u8")).build();
    }

    @GetMapping("/play/r/{token}")
    ResponseEntity<byte[]> resource(@PathVariable String token) throws IOException, InterruptedException {
        return proxy.resource(token).map(PlayController::media).orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static ResponseEntity<byte[]> media(PlaybackProxy.Media media) {
        return ResponseEntity.ok().header("Content-Type", media.type()).header("Cache-Control", "no-cache")
                .header("X-Content-Type-Options", "nosniff").body(media.body());
    }

    /** RTSP, RTMP and non-HLS streams; the key selects a published stream, never an arbitrary URL. */
    @GetMapping("/hls/{key}/{file}")
    ResponseEntity<FileSystemResource> hls(@PathVariable String key, @PathVariable String file)
            throws IOException, InterruptedException {
        var stream = keys.find(key);
        var segment = SEGMENT.matcher(file);
        boolean playlist = file.equals("index.m3u8");
        if (stream.isEmpty() || !(playlist || segment.matches())) {
            return ResponseEntity.notFound().build();
        }
        // nothing from the request reaches the file system: both names are rebuilt on the server
        var directory = restream(stream.get());
        if (directory == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        var path = directory.resolve(playlist ? "index.m3u8" : "index" + Long.parseLong(segment.group(1)) + ".ts");
        for (int i = 0; i < 100 && !Files.exists(path); i++) Thread.sleep(100);
        if (!Files.exists(path)) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        return ResponseEntity.ok().header("Content-Type", playlist ? HLS : "video/mp2t")
                .header("Cache-Control", "no-cache").body(new FileSystemResource(path));
    }

    private Path restream(IptvEngine.Stream stream) throws IOException {
        String key = keys.of(stream);
        return Restreamer.handles(stream.url()) ? restreamer.open(key, stream.url())
                : restreamer.openRelay(key, stream.url(),
                        "http://127.0.0.1:" + primary.get().getLocalPort() + "/relay/" + key);
    }

    /** What FFmpeg reads an HTTP stream from. Only this machine may ask. */
    @GetMapping("/relay/{key}")
    void relay(@PathVariable String key, HttpServletRequest request, HttpServletResponse response)
            throws IOException, InterruptedException {
        var stream = keys.find(key);
        if (stream.isEmpty() || !InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        var upstream = fetcher.open(stream.get().url());
        var previous = relays.put(key, upstream);
        // one connection per channel: a stalled one must not stay behind its replacement
        if (previous != null) previous.close();
        try (upstream) {
            response.setContentType("application/octet-stream");
            upstream.transferTo(response.getOutputStream());
        } finally {
            relays.remove(key, upstream);
        }
    }

    @ExceptionHandler(SafeFetcher.Denied.class)
    ResponseEntity<Void> denied() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
    }
}
