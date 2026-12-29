package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuthorizationTest {

    private final Map<String, byte[]> pages = new ConcurrentHashMap<>();
    private final Map<String, String> redirects = new ConcurrentHashMap<>();
    private final List<String> hits = new java.util.concurrent.CopyOnWriteArrayList<>();
    private HttpServer server;
    private String base;
    private String other;

    @TempDir Path dir;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            hits.add(exchange.getRequestHeaders().getFirst("Host") + path);
            if (redirects.containsKey(path)) {
                exchange.getResponseHeaders().add("Location", redirects.get(path));
                exchange.sendResponseHeaders(302, -1);
            } else if (pages.containsKey(path)) {
                exchange.sendResponseHeaders(200, pages.get(path).length);
                exchange.getResponseBody().write(pages.get(path));
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        other = "http://localhost:" + server.getAddress().getPort();   // same server, no grant
        pages.put("/ok.ts", new byte[200_000]);
        page("/media.m3u8", "#EXTM3U\n#EXTINF:2,\n/ok.ts\n");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void page(String path, String text) {
        pages.put(path, text.getBytes(StandardCharsets.UTF_8));
    }

    private static AuthorizationPolicy policy(AuthorizationPolicy.Grant... grants) {
        return new AuthorizationPolicy(List.of(grants), List.of("blockedword"), Clock.systemDefaultZone());
    }

    private static AuthorizationPolicy.Grant local() {
        return new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "test server", null, true);
    }

    private Prober.Measurement probe(String path) throws Exception {
        try (var fetcher = new SafeFetcher(policy(local()))) {
            return new Prober(fetcher, Duration.ofSeconds(5), "ffprobe").probe(base + path);
        }
    }

    @Test
    void policyDeniesByDefault() {
        var p = policy(new AuthorizationPolicy.Grant("a", "*.example.org", "/public", "terms", null, false),
                new AuthorizationPolicy.Grant("b", "old.test", null, "terms", LocalDate.of(2000, 1, 1), false));
        assertTrue(p.check("https://tv.example.org/public/a.m3u8").allowed());
        assertEquals("no_grant", p.check("https://example.org/public/a").reason());
        assertEquals("no_grant", p.check("https://evilexample.org/public/a").reason());
        assertEquals("no_grant", p.check("https://tv.example.org/publicity/a").reason());
        assertEquals("ambiguous_path", p.check("https://tv.example.org/public/%2e%2e/paid").reason());
        assertEquals("credentials_in_url", p.check("https://u:p@tv.example.org/public/a").reason());
        assertEquals("scheme_not_allowed", p.check("file:///etc/passwd").reason());
        assertEquals("grant_expired", p.check("http://old.test/x").reason());
        assertEquals("blocked_keyword", p.check("https://tv.example.org/public/BlockedWord").reason());
        assertThrows(IllegalArgumentException.class,
                () -> new AuthorizationPolicy.Grant("x", "h.test", null, " ", null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new AuthorizationPolicy.Grant("x", "*.com", null, "b", null, false));
    }

    @Test
    void lanAddressNeedsLanGrant() throws Exception {
        try (var fetcher = new SafeFetcher(policy(
                new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "x", null, false)))) {
            assertThrows(SafeFetcher.Denied.class, () -> fetcher.authorize(base + "/ok.ts"));
        }
    }

    @Test
    void acceptsPlainAuthorizedStreams() throws Exception {
        assertTrue(probe("/ok.ts").ok());
        assertTrue(probe("/media.m3u8").ok());
        page("/clear.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:2,\n/ok.ts\n");
        assertTrue(probe("/clear.m3u8").ok());
    }

    @Test
    void rejectsRedirectToUngrantedHostWithoutContactingIt() throws Exception {
        redirects.put("/moved", other + "/ok.ts");
        assertEquals("no_grant", probe("/moved").reason());
        assertTrue(hits.stream().noneMatch(h -> h.startsWith("localhost")));
    }

    @Test
    void rejectsUngrantedSegmentsVariantsAndEncryption() throws Exception {
        page("/seg.m3u8", "#EXTM3U\n#EXTINF:2,\n" + other + "/ok.ts\n#EXTINF:2,\n/ok.ts\n");
        assertEquals("no_grant", probe("/seg.m3u8").reason());

        page("/drm.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"/k\"\n#EXTINF:2,\n/ok.ts\n");
        assertEquals("encrypted", probe("/drm.m3u8").reason());

        page("/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n/media.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2\n/drm.m3u8\n");
        assertEquals("encrypted", probe("/master.m3u8").reason());

        page("/session.m3u8", "#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"/k\"\n"
                + "#EXT-X-KEY:METHOD=NONE\n#EXT-X-STREAM-INF:BANDWIDTH=1\n/media.m3u8\n");
        assertEquals("encrypted", probe("/session.m3u8").reason());

        page("/audio.m3u8", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"" + other + "/a.m3u8\"\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1\n/media.m3u8\n");
        assertEquals("no_grant", probe("/audio.m3u8").reason());

        page("/dash.mpd", "<?xml version=\"1.0\"?><MPD>" + " ".repeat(5000) + "</MPD>");
        assertEquals("unsupported_format", probe("/dash.mpd").reason());
    }

    @Test
    void parserDropsEntriesThatNeedKeysOrHeaders() {
        var entries = SourceParser.parse("""
                #EXTM3U
                #EXTINF:-1 group-title="a,b",One
                http://a.test/1
                #EXTINF:-1,Drm
                #KODIPROP:inputstream.adaptive.license_type=widevine
                http://a.test/2
                #EXTINF:-1,Token
                http://a.test/3|Cookie=x
                Two,http://a.test/4$label
                """, "s");
        assertEquals(List.of("One", "Two"), entries.stream().map(Entry::name).toList());
        assertEquals("http://a.test/4", entries.get(1).url());
    }

    @Test
    void refreshPublishesOnlyAuthorizedAndRevocationIsImmediate() throws Exception {
        Path list = dir.resolve("list.m3u");
        Files.writeString(list, "#EXTM3U\n#EXTINF:-1,demo one\n" + base + "/ok.ts\n#EXTINF:-1,Demo-One\n"
                + other + "/ok.ts\n#EXTINF:-1,Unwanted\n" + base + "/media.m3u8\n");
        var catalog = new ChannelCatalog(Map.of("家庭", List.of("DemoOne")), Map.of());
        var settings = new IptvEngine.Settings(5, 4, 2, 1, dir.resolve("data"));
        var sources = List.of(new IptvEngine.Source("l", list.toString()));
        var clock = Clock.systemDefaultZone();

        try (var fetcher = new SafeFetcher(policy(local()))) {
            var engine = new IptvEngine(policy(local()), fetcher,
                    new Prober(fetcher, Duration.ofSeconds(5), "ffprobe"), catalog, sources, settings, clock);
            var report = engine.refresh();
            assertEquals(1, report.published());
            assertEquals(1, report.rejected().get("no_grant"));
            assertTrue(Playlists.m3u(engine.streams(), null, IptvEngine.Stream::url).contains(base + "/ok.ts"));

            // restart with the grant removed: the saved list must not leak through
            var revoked = new IptvEngine(policy(), fetcher,
                    new Prober(fetcher, Duration.ofSeconds(5), "ffprobe"), catalog, sources, settings, clock);
            assertEquals(List.of(), revoked.streams());

            pages.remove("/ok.ts");                         // outage: keep the old list
            assertTrue(engine.refresh().keptPrevious());
            assertEquals(1, engine.streams().size());

            page("/ok.ts", "<html>login required</html>");  // now gated: drop it
            assertEquals(0, engine.refresh().published());
        }
    }

    @Test
    void guideKeepsOnlyCatalogChannels() throws Exception {
        var catalog = new ChannelCatalog(Map.of("g", List.of("One")), Map.of());
        var xml = """
                <tv><channel id="1"><display-name>One</display-name></channel>
                <channel id="2"><display-name>Two</display-name></channel>
                <programme channel="1" start="20260101000000 +0800"><title>A&amp;B</title></programme>
                <programme channel="2" start="20260101000000 +0800"><title>Hidden</title></programme></tv>
                """;
        var merged = EpgMerger.merge(List.of(xml.getBytes(StandardCharsets.UTF_8)), catalog);
        assertTrue(merged.contains("A&amp;B"));
        assertTrue(!merged.contains("Hidden"));
    }
}
