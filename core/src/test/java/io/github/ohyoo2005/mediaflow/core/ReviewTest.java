package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Failures found by the independent review before release. */
class ReviewTest {

    @TempDir Path dir;

    private final SafeFetcher fetcher = new SafeFetcher(new AuthorizationPolicy(
            List.of(new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "test origin", null, true)),
            List.of(), Clock.systemUTC()));
    private final LineHealth health = new LineHealth(Clock.systemUTC());

    private static void page(TestOrigin origin, String path, String body) {
        origin.pages.put(path, body.getBytes(StandardCharsets.UTF_8));
    }

    private String relayed(String url) throws Exception {
        var out = new ByteArrayOutputStream();
        new Relay(fetcher, Duration.ofSeconds(2)).copy(url, out);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void anHlsSourceReachesTheTranscoderAsOneMediaStream() throws Exception {
        try (var origin = new TestOrigin()) {
            page(origin, "/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900\nhigh.m3u8\n"
                    + "#EXT-X-STREAM-INF:BANDWIDTH=100\nlow.m3u8\n");
            page(origin, "/low.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"init\"\n"
                    + "#EXTINF:1,\none\n#EXTINF:1,\ntwo\n#EXT-X-ENDLIST\n");
            page(origin, "/init", "I");
            page(origin, "/one", "1");
            page(origin, "/two", "2");
            assertEquals("I12", relayed(origin.url("/master.m3u8")));
        }
    }

    @Test
    void theRelayNeverFollowsAPlaylistAnywhereUnauthorized() throws Exception {
        try (var origin = new TestOrigin()) {
            page(origin, "/a.m3u8", "#EXTM3U\n#EXTINF:1,\nhttp://elsewhere.invalid/s.ts\n#EXT-X-ENDLIST\n");
            page(origin, "/k.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:1,\ns\n");
            assertThrows(SafeFetcher.Denied.class, () -> relayed(origin.url("/a.m3u8")));
            assertThrows(SafeFetcher.Denied.class, () -> relayed(origin.url("/k.m3u8")));
        }
    }

    @Test
    void anUpstreamThatSendsOnlyHeadersDoesNotHangPlayback() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> exchange.sendResponseHeaders(200, 0));
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/x.m3u8";
        try {
            var proxy = new PlaybackProxy(fetcher, "/play/r/", 10, health);
            assertTimeoutPreemptively(Duration.ofSeconds(20),
                    () -> assertThrows(IOException.class, () -> proxy.open(url)));
            assertTimeoutPreemptively(Duration.ofSeconds(20),
                    () -> assertThrows(IOException.class, () -> relayed(url)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void successForgivesALine() {
        health.failed("a");
        health.succeeded("a");
        assertEquals(List.of("a", "b"), health.order(List.of("a", "b"), s -> s));
    }

    private Restreamer restreamer(String body, int slots) throws IOException {
        Path file = dir.resolve("ffmpeg.sh");
        Files.writeString(file, "#!/bin/sh\nfor last; do :; done\n" + body + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return new Restreamer(fetcher, file.toString(), dir.resolve("hls"), slots, Clock.systemUTC());
    }

    private LivePlayback playback(Restreamer restreamer) {
        return new LivePlayback(new PlaybackProxy(fetcher, "/play/r/", 10, health), restreamer, health,
                IptvEngine.Stream::name, key -> "http://127.0.0.1:1/relay/" + key);
    }

    private static IptvEngine.Stream camera(String name) {
        return new IptvEngine.Stream("c", "g", name, "rtsp://127.0.0.1/" + name);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aRestreamThatDiesAtOnceGivesWayToTheNextLine() throws Exception {
        var script = "case \"$*\" in *dead*) exit 1;; esac; echo x > \"$last\"; sleep 30";
        try (var restreamer = restreamer(script, 2)) {
            var answer = playback(restreamer).channel(List.of(camera("dead"), camera("good")), false);
            assertEquals("good", answer.restream());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aFullPoolIsNotHeldAgainstALine() throws Exception {
        try (var restreamer = restreamer("echo x > \"$last\"; sleep 30", 1)) {
            var playback = playback(restreamer);
            playback.channel(List.of(camera("busy")), false);
            assertThrows(IOException.class, () -> playback.channel(List.of(camera("waiting")), false));
            assertEquals(List.of("rtsp://127.0.0.1/waiting", "rtsp://127.0.0.1/z"),
                    health.order(List.of("rtsp://127.0.0.1/waiting", "rtsp://127.0.0.1/z"), s -> s));
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void smallTranscodesLeaveRoomForTheCameras() throws Exception {
        try (var restreamer = restreamer("sleep 30", 2)) {
            assertNotNull(restreamer.openSmooth("a-sd", "rtsp://127.0.0.1/a", ""));
            assertNull(restreamer.openSmooth("b-sd", "rtsp://127.0.0.1/b", ""));
            assertNotNull(restreamer.open("c", "rtsp://127.0.0.1/c"));
        }
    }

    @Test
    void stalePlaylistsStillServeWhenNothingElseWorks() throws Exception {
        var now = new java.time.Instant[] {java.time.Instant.parse("2027-01-01T00:00:00Z")};
        var clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public java.time.Instant instant() { return now[0]; }
        };
        var stale = new LineHealth(clock);
        try (var origin = new TestOrigin(); var restreamer = restreamer("exit 1", 1)) {
            page(origin, "/a.m3u8", "#EXTM3U\n#EXTINF:2,\ns.ts\n");
            var lines = List.of(new IptvEngine.Stream("c", "g", "a", origin.url("/a.m3u8")),
                    new IptvEngine.Stream("c", "g", "b", origin.url("/gone.m3u8")));
            var playback = new LivePlayback(new PlaybackProxy(fetcher, "/play/r/", 10, stale), restreamer, stale,
                    IptvEngine.Stream::name, key -> "http://127.0.0.1:1/" + key);
            playback.channel(lines, false);
            now[0] = now[0].plusSeconds(31);
            assertNotNull(playback.channel(lines, false).media());
        }
    }
}
