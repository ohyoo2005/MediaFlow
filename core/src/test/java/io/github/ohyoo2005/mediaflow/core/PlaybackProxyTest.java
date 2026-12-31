package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PlaybackProxyTest {

    private final AuthorizationPolicy policy = new AuthorizationPolicy(
            List.of(new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "test", null, true)),
            List.of(), Clock.systemDefaultZone());

    private static void page(TestOrigin origin, String path, String body) {
        origin.pages.put(path, body.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(PlaybackProxy.Media media) {
        return new String(media.body(), StandardCharsets.UTF_8);
    }

    private static String token(String playlist) {
        var m = Pattern.compile("/play/r/([0-9a-f]+)").matcher(playlist);
        assertTrue(m.find(), playlist);
        return m.group(1);
    }

    @Test
    void everyReferenceInAPlaylistGoesThroughTheService() throws Exception {
        try (var origin = new TestOrigin(); var fetcher = new SafeFetcher(policy)) {
            page(origin, "/master.m3u8", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"audio.m3u8\"\n"
                    + "#EXT-X-STREAM-INF:BANDWIDTH=1\nmedia.m3u8\n");
            page(origin, "/media.m3u8", "#EXTM3U\n#EXTINF:2,\n" + origin.url("/a.ts") + "\n");
            var proxy = new PlaybackProxy(fetcher, "/play/r/", 100);

            String master = text(proxy.open(origin.url("/master.m3u8")).orElseThrow());
            assertFalse(master.contains("127.0.0.1"), master);
            assertFalse(master.contains("media.m3u8\n"), master);
            assertTrue(master.contains("URI=\"/play/r/"), master);

            String variant = master.lines().filter(l -> l.startsWith("/play/r/")).findFirst().orElseThrow();
            var media = proxy.resource(token(variant)).orElseThrow();
            assertEquals("application/vnd.apple.mpegurl", media.type());
            var segment = proxy.resource(token(text(media))).orElseThrow();
            assertEquals(100_000, segment.body().length);
            assertEquals("video/mp2t", segment.type());
        }
    }

    @Test
    void somethingThatIsNotHlsIsLeftToTheRestreamer() throws Exception {
        try (var origin = new TestOrigin(); var fetcher = new SafeFetcher(policy)) {
            var proxy = new PlaybackProxy(fetcher, "/play/r/", 100);
            assertTrue(proxy.open(origin.url("/a.ts")).isEmpty());
            try (var in = fetcher.open(origin.url("/a.ts"))) {
                assertArrayEquals(new byte[100_000], in.readAllBytes());
            }
        }
    }

    @Test
    void p1_onlyAddressesTheServiceHandedOutCanBeRequested() throws Exception {
        try (var fetcher = new SafeFetcher(policy)) {
            assertTrue(new PlaybackProxy(fetcher, "/play/r/", 100).resource("0".repeat(32)).isEmpty());
        }
    }

    @Test
    void p2_p3_authorizationIsCheckedOnEveryRequest() throws Exception {
        try (var origin = new TestOrigin(); var fetcher = new SafeFetcher(policy)) {
            var proxy = new PlaybackProxy(fetcher, "/play/r/", 100);
            page(origin, "/ok.m3u8", "#EXTM3U\n#EXTINF:2,\na.ts\n");
            String segment = token(text(proxy.open(origin.url("/ok.m3u8")).orElseThrow()));
            policy.replaceGrants(List.of());
            assertThrows(SafeFetcher.Denied.class, () -> proxy.resource(segment));
            policy.replaceGrants(List.of(new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "test", null, true)));

            page(origin, "/away.m3u8", "#EXTM3U\n#EXTINF:2,\nhttps://elsewhere.example/a.ts\n");
            assertThrows(SafeFetcher.Denied.class, () -> proxy.open(origin.url("/away.m3u8")));
            page(origin, "/key.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:2,\na.ts\n");
            assertThrows(SafeFetcher.Denied.class, () -> proxy.open(origin.url("/key.m3u8")));
        }
    }

    @Test
    void p4_theAddressTableStaysBounded() throws Exception {
        try (var origin = new TestOrigin(); var fetcher = new SafeFetcher(policy)) {
            var proxy = new PlaybackProxy(fetcher, "/play/r/", 3);
            page(origin, "/1.m3u8", "#EXTM3U\n#EXTINF:2,\ns1.ts\n");
            String first = token(text(proxy.open(origin.url("/1.m3u8")).orElseThrow()));
            for (int i = 2; i <= 5; i++) {
                page(origin, "/" + i + ".m3u8", "#EXTM3U\n#EXTINF:2,\ns" + i + ".ts\n");
                proxy.open(origin.url("/" + i + ".m3u8"));
            }
            assertTrue(proxy.resource(first).isEmpty());
        }
    }

    @Test
    void anUnreachableOriginIsAnErrorNotAnEmptyPage() throws Exception {
        try (var origin = new TestOrigin(); var fetcher = new SafeFetcher(policy)) {
            assertThrows(IOException.class,
                    () -> new PlaybackProxy(fetcher, "/play/r/", 3).open(origin.url("/nope.m3u8")));
        }
    }
}
