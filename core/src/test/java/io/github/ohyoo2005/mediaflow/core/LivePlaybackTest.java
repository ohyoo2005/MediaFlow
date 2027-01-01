package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LivePlaybackTest {

    @TempDir Path dir;

    private final SafeFetcher fetcher = new SafeFetcher(new AuthorizationPolicy(
            List.of(new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "test origin", null, true)),
            List.of(), Clock.systemUTC()));
    private final LineHealth health = new LineHealth(Clock.systemUTC());
    private final PlaybackProxy proxy = new PlaybackProxy(fetcher, "/play/r/", 100, health);

    private LivePlayback playback() {
        var restreamer = new Restreamer(fetcher, dir.resolve("no-ffmpeg").toString(), dir.resolve("hls"), 1,
                Clock.systemUTC());
        return new LivePlayback(proxy, restreamer, health, s -> s.name(), key -> "http://127.0.0.1:1/relay/" + key);
    }

    private static IptvEngine.Stream line(String name, String url) {
        return new IptvEngine.Stream("c", "g", name, url);
    }

    private static void page(TestOrigin origin, String path, String body) {
        origin.pages.put(path, body.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(LivePlayback.Answer answer) {
        return new String(answer.media().body(), StandardCharsets.UTF_8);
    }

    @Test
    void l1_aLineThatCannotBeOpenedIsReplacedInTheSameRequest() throws Exception {
        try (var origin = new TestOrigin()) {
            page(origin, "/good.m3u8", "#EXTM3U\n#EXTINF:2,\nsegment.ts\n");
            var dead = line("dead", origin.url("/gone.m3u8"));
            var good = line("good", origin.url("/good.m3u8"));
            var answer = playback().channel(List.of(dead, good), false);
            assertTrue(text(answer).contains("/play/r/"));
            assertEquals(List.of(good, dead), health.order(List.of(dead, good), IptvEngine.Stream::url));
        }
    }

    @Test
    void l1_aFailingSegmentCountsAgainstItsLine() throws Exception {
        try (var origin = new TestOrigin()) {
            page(origin, "/a.m3u8", "#EXTM3U\n#EXTINF:2,\nlost.ts\n");
            var a = line("a", origin.url("/a.m3u8"));
            var b = line("b", origin.url("/b.m3u8"));
            var m = Pattern.compile("/play/r/([0-9a-f]+)").matcher(text(playback().channel(List.of(a), false)));
            assertTrue(m.find());
            assertThrows(IOException.class, () -> proxy.resource(m.group(1)));
            assertEquals(List.of(b, a), health.order(List.of(a, b), IptvEngine.Stream::url));
        }
    }

    @Test
    void s1_withoutATranscoderSmoothPlaybackGivesTheOriginal() throws Exception {
        try (var origin = new TestOrigin()) {
            page(origin, "/good.m3u8", "#EXTM3U\n#EXTINF:2,\nsegment.ts\n");
            var answer = playback().channel(List.of(line("good", origin.url("/good.m3u8"))), true);
            assertTrue(text(answer).startsWith("#EXTM3U"));
        }
    }

    @Test
    void l3_nothingLeftIsAnError() throws Exception {
        try (var origin = new TestOrigin()) {
            var lines = List.of(line("x", origin.url("/x.m3u8")));
            assertThrows(IOException.class, () -> playback().channel(lines, false));
        }
    }
}
