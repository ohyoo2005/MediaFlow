package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import io.github.ohyoo2005.mediaflow.core.LivePlayback;
import io.github.ohyoo2005.mediaflow.core.LogoLibrary;
import io.github.ohyoo2005.mediaflow.core.PlaybackProxy;
import io.github.ohyoo2005.mediaflow.core.Playlists;
import io.github.ohyoo2005.mediaflow.core.Relay;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.FilterOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Playback: the built-in player's list, the same-origin proxy and the restreams. */
@RestController
class PlayController {

    private static final Pattern SEGMENT = Pattern.compile("index(\\d{1,12})\\.ts");
    private static final String HLS = "application/vnd.apple.mpegurl";
    private static final String SMOOTH = "smooth";

    private final IptvEngine engine;
    private final StreamKeys keys;
    private final LivePlayback live;
    private final PlaybackProxy proxy;
    private final Relay reader;
    private final LogoLibrary logos;
    private final Jobs jobs;
    private final Map<String, OutputStream> relays = new ConcurrentHashMap<>();

    PlayController(IptvEngine engine, StreamKeys keys, LivePlayback live, PlaybackProxy proxy,
                   SafeFetcher fetcher, LogoLibrary logos, Jobs jobs) {
        this.engine = engine;
        this.keys = keys;
        this.live = live;
        this.proxy = proxy;
        this.reader = new Relay(fetcher, Duration.ofSeconds(20));
        this.logos = logos;
        this.jobs = jobs;
    }

    /** Every address is on this server, so the page needs no permission to reach anywhere else. */
    @GetMapping(value = "/player/playlist.m3u", produces = "audio/x-mpegurl;charset=UTF-8")
    String playlist() {
        String guide = jobs.epg() == null ? null : "/epg.xml" + keys.tokenQuery();
        return Playlists.m3u(engine.streams(), guide, s -> "/play/" + keys.of(s) + "/index.m3u8",
                s -> logos.find(s.name()).isPresent() ? "/logos/" + s.channelId() + keys.tokenQuery()
                        : engine.sourceLogo(s.channelId()).orElse(null));
    }

    /** One line of a channel; the built-in player does its own switching between them. */
    @GetMapping("/play/{key}/index.m3u8")
    ResponseEntity<byte[]> play(@PathVariable String key, @RequestParam(required = false) String q)
            throws IOException, InterruptedException {
        var stream = keys.find(key);
        if (stream.isEmpty()) return ResponseEntity.notFound().build();
        return answer(live.line(stream.get(), SMOOTH.equals(q)));
    }

    /** A whole channel for television apps: the server picks the line and switches when one fails. */
    @GetMapping("/live/{channel}/index.m3u8")
    ResponseEntity<byte[]> channel(@PathVariable String channel, @RequestParam(required = false) String q)
            throws IOException, InterruptedException {
        var lines = engine.streams().stream().filter(s -> s.channelId().equals(channel)).toList();
        if (lines.isEmpty()) return ResponseEntity.notFound().build();
        return answer(live.channel(lines, SMOOTH.equals(q)));
    }

    private ResponseEntity<byte[]> answer(LivePlayback.Answer answer) {
        if (answer.media() != null) return media(answer.media());
        // the key is one the server derived, never text taken from the request
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/hls/" + answer.restream() + "/index.m3u8")).build();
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
        var stream = keys.find(plain(key));
        var segment = SEGMENT.matcher(file);
        boolean playlist = file.equals("index.m3u8");
        if (stream.isEmpty() || !(playlist || segment.matches())) {
            return ResponseEntity.notFound().build();
        }
        // nothing from the request reaches the file system: both names are rebuilt on the server
        var directory = live.segments(stream.get(), key.endsWith(LivePlayback.SMOOTH));
        if (directory == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        var path = directory.resolve("index.m3u8");
        if (!playlist) {
            try {
                path = directory.resolve("index" + Long.parseLong(segment.group(1)) + ".ts");
            } catch (NumberFormatException e) {
                return ResponseEntity.notFound().build();
            }
        }
        for (int i = 0; i < 100 && Files.notExists(path); i++) Thread.sleep(100);
        if (!Files.exists(path)) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        return ResponseEntity.ok().header("Content-Type", playlist ? HLS : "video/mp2t")
                .header("Cache-Control", "no-cache").body(new FileSystemResource(path));
    }

    private static String plain(String key) {
        return key.endsWith(LivePlayback.SMOOTH)
                ? key.substring(0, key.length() - LivePlayback.SMOOTH.length()) : key;
    }

    /** What FFmpeg reads an HTTP stream from. Only this machine may ask. */
    @GetMapping("/relay/{key}")
    void relay(@PathVariable String key, HttpServletRequest request, HttpServletResponse response)
            throws IOException, InterruptedException {
        var stream = keys.find(plain(key));
        if (stream.isEmpty() || !InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        response.setContentType("application/octet-stream");
        // one connection per channel: a replaced one fails on its next write and ends
        var out = new FilterOutputStream(response.getOutputStream()) {
            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                if (relays.get(key) != this) throw new IOException("replaced");
                out.write(bytes, offset, length);
            }
        };
        relays.put(key, out);
        try {
            reader.copy(stream.get().url(), out);
        } finally {
            relays.remove(key, out);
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
