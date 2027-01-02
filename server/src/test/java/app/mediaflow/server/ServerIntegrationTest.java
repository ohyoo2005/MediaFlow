package app.mediaflow.server;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ServerIntegrationTest {

    private static final String ADMIN = "test-admin-token-0001";
    private static final String PLAYLIST = "test-playlist-token-1";
    private static HttpServer origin;

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin.createContext("/live.ts", exchange -> {
            byte[] body = new byte[200_000];
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        origin.createContext("/guide.xml", exchange -> {
            byte[] body = ("<tv><channel id=\"1\"><display-name>Demo</display-name></channel>"
                    + "<programme channel=\"1\" start=\"20261229080000 +0800\"><title>News</title></programme></tv>")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        origin.start();
        Path dir = Files.createTempDirectory("mediaflow-test");
        Path logos = Files.createDirectory(dir.resolve("logos"));
        Files.writeString(logos.resolve("Demo.png"), "png");
        registry.add("mediaflow.logo-directory", logos::toString);
        registry.add("mediaflow.epg-sources[0]",
                () -> "http://127.0.0.1:" + origin.getAddress().getPort() + "/guide.xml");
        Path list = dir.resolve("list.txt");
        Files.writeString(list, "Demo,http://127.0.0.1:" + origin.getAddress().getPort() + "/live.ts\n"
                + "Demo,http://ungranted.invalid/live.ts\nStranger,http://ungranted.invalid/s.ts\n");
        registry.add("mediaflow.data-directory", () -> dir.resolve("data").toString());
        registry.add("mediaflow.refresh-initial-delay", () -> "PT1H");
        registry.add("mediaflow.min-kilobytes-per-second", () -> "1");
        registry.add("mediaflow.admin-token", () -> ADMIN);
        registry.add("mediaflow.playlist-token", () -> PLAYLIST);
        registry.add("mediaflow.grants[0].id", () -> "test");
        registry.add("mediaflow.grants[0].host", () -> "127.0.0.1");
        registry.add("mediaflow.grants[0].basis", () -> "test origin");
        registry.add("mediaflow.grants[0].lan", () -> "true");
        registry.add("mediaflow.sources[0].id", () -> "list");
        registry.add("mediaflow.sources[0].location", list::toString);
        registry.add("mediaflow.channels[0].group", () -> "g");
        registry.add("mediaflow.channels[0].items[0].name", () -> "Demo");
    }

    @AfterAll
    static void stopOrigin() {
        origin.stop(0);
    }

    private HttpResponse<String> send(String method, String path, String bearer) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void protectsEndpoints() throws Exception {
        assertEquals(200, send("GET", "/actuator/health", null).statusCode());
        assertEquals(401, send("GET", "/actuator/prometheus", null).statusCode());
        assertEquals(401, send("GET", "/api/v1/status", null).statusCode());
        assertEquals(401, send("POST", "/api/v1/refresh", "wrong-token-000000").statusCode());
        assertEquals(401, send("GET", "/playlist.m3u", null).statusCode());
        assertEquals(401, send("GET", "/playlist.txt?token=nope", null).statusCode());
    }

    @Test
    void refreshPublishesAuthorizedStreamsOnly() throws Exception {
        assertEquals(202, send("POST", "/api/v1/refresh", ADMIN).statusCode());
        String playlist = "";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!playlist.contains("/live.ts") && System.nanoTime() < deadline) {
            Thread.sleep(200);
            playlist = send("GET", "/playlist.m3u?token=" + PLAYLIST, null).body();
        }
        assertTrue(playlist.contains("http://127.0.0.1:"), playlist);
        assertTrue(!playlist.contains("ungranted"), playlist);
        String metrics = send("GET", "/actuator/prometheus", ADMIN).body();
        assertTrue(metrics.contains("mediaflow_streams_published"), "published gauge missing");
    }

    @Test
    void exposesRunHistoryAndRefreshControl() throws Exception {
        assertEquals(401, send("GET", "/api/v1/runs", null).statusCode());
        assertEquals(401, send("DELETE", "/api/v1/refresh", null).statusCode());

        send("POST", "/api/v1/refresh", ADMIN);
        String runs = "";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!runs.contains("\"SUCCESS\"") && System.nanoTime() < deadline) {
            Thread.sleep(200);
            runs = send("GET", "/api/v1/runs?limit=5", ADMIN).body();
        }
        assertTrue(runs.contains("\"SUCCESS\""), runs);

        assertEquals(400, send("GET", "/api/v1/runs?limit=0", ADMIN).statusCode());
        assertEquals(400, send("GET", "/api/v1/runs?limit=201", ADMIN).statusCode());
        assertEquals(404, send("GET", "/api/v1/runs/999999", ADMIN).statusCode());
        String status = send("GET", "/api/v1/status", ADMIN).body();
        assertTrue(status.contains("\"historyAvailable\":true"), status);
        assertTrue(status.contains("\"progress\""), status);
        assertTrue(status.contains("\"mediaInspection\""), status);
    }

    @Test
    void servesGuideLogosAndReports() throws Exception {
        String token = "?token=" + PLAYLIST;
        send("POST", "/api/v1/refresh", ADMIN);
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (send("GET", "/epg.xml" + token, null).statusCode() != 200 && System.nanoTime() < deadline) {
            Thread.sleep(200);
        }
        assertTrue(send("GET", "/epg.xml" + token, null).body().contains("News"));
        assertEquals(200, send("GET", "/epg.xml.gz" + token, null).statusCode());
        assertEquals(401, send("GET", "/epg.xml.gz", null).statusCode());

        String playlist = send("GET", "/playlist.m3u" + token, null).body();
        assertTrue(playlist.contains("/logos/"), playlist);
        String logo = playlist.replaceAll("(?s).*tvg-logo=\"[^\"]*(/logos/[^\"]*)\".*", "$1");
        assertEquals(200, send("GET", logo, null).statusCode());
        assertEquals(401, send("GET", logo.replaceAll("\\?.*", ""), null).statusCode());
        assertEquals(404, send("GET", "/logos/unknown" + token, null).statusCode());

        assertEquals(400, send("GET", "/playlist.m3u" + token + "&ip=5", null).statusCode());
        assertEquals(401, send("GET", "/api/v1/unmatched", null).statusCode());
        assertTrue(send("GET", "/api/v1/unmatched", ADMIN).body().contains("Stranger"));
    }

    private HttpResponse<String> put(String path, String json) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + ADMIN)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Only rejected changes, so the other tests keep their configuration. */
    @Test
    void managementApiRejectsUnsafeChanges() throws Exception {
        assertEquals(401, send("GET", "/api/v1/config", null).statusCode());
        assertTrue(send("GET", "/api/v1/config", ADMIN).body().contains("\"revision\":0"));

        String empty = "\"grants\":[],\"sources\":[],\"channels\":[]";
        assertEquals(409, put("/api/v1/config", "{\"revision\":7," + empty + "}").statusCode());
        assertEquals(400, put("/api/v1/config", "{\"revision\":0}").statusCode());
        assertEquals(400, put("/api/v1/config", "{\"revision\":0,\"extra\":1," + empty + "}").statusCode());
        var localFile = put("/api/v1/config", "{\"revision\":0,\"grants\":[],\"channels\":[],"
                + "\"sources\":[{\"id\":\"x\",\"location\":\"/etc/passwd\"}]}");
        assertEquals(400, localFile.statusCode());
        assertTrue(localFile.body().contains("sources.location"), localFile.body());

        var page = send("GET", "/admin/index.html", null);
        assertEquals(200, page.statusCode());
        assertTrue(page.headers().firstValue("Content-Security-Policy").orElse("").contains("script-src 'self'"));
    }

    @Test
    void reportsRestreamsAndCertificateState() throws Exception {
        assertEquals(401, send("GET", "/api/v1/restreams", null).statusCode());
        var restreams = send("GET", "/api/v1/restreams", ADMIN);
        assertEquals(200, restreams.statusCode());
        assertEquals("[]", restreams.body());
        // no certificate is configured here, and HSTS must not be sent over plain HTTP
        var status = send("GET", "/api/v1/status", ADMIN);
        assertTrue(status.body().contains("\"tls\":null"), status.body());
        assertTrue(status.headers().firstValue("Strict-Transport-Security").isEmpty());
    }

    @Test
    void m8_settingsAreValidatedAndSecretsNeverReturned() throws Exception {
        assertEquals(401, send("GET", "/api/v1/settings", null).statusCode());
        var bad = put("/api/v1/settings", "{\"refreshHours\":0,\"fetchProxy\":\"\",\"https\":false,"
                + "\"domain\":\"\",\"email\":\"\",\"challenge\":\"http-01\",\"dnsProvider\":\"\","
                + "\"dnsKeyId\":\"\",\"dnsSecret\":\"\",\"acceptTerms\":false}");
        assertEquals(400, bad.statusCode());
        assertTrue(bad.body().contains("refreshHours"), bad.body());
        var saved = put("/api/v1/settings", "{\"refreshHours\":12,\"fetchProxy\":\"\",\"https\":false,"
                + "\"domain\":\"\",\"email\":\"\",\"challenge\":\"dns-01\",\"dnsProvider\":\"cloudflare\","
                + "\"dnsKeyId\":\"\",\"dnsSecret\":\"do-not-echo\",\"acceptTerms\":false}");
        assertEquals(200, saved.statusCode());
        var read = send("GET", "/api/v1/settings", ADMIN).body();
        assertTrue(read.contains("\"refreshHours\":12") && read.contains("\"hasDnsSecret\":true"), read);
        assertTrue(!read.contains("do-not-echo"), read);
        assertEquals(200, send("GET", "/api/v1/missing", ADMIN).statusCode());
        assertEquals(200, send("GET", "/api/v1/sources/status", ADMIN).statusCode());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + ADMIN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void m9_thePlayerOnlyEverTalksToThisServer() throws Exception {
        send("POST", "/api/v1/refresh", ADMIN);
        String token = "?token=" + PLAYLIST;
        String list = "";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!list.contains("/play/") && System.nanoTime() < deadline) {
            Thread.sleep(200);
            list = send("GET", "/player/playlist.m3u" + token, null).body();
        }
        assertEquals(401, send("GET", "/player/playlist.m3u", null).statusCode());
        assertTrue(!list.contains("http://127.0.0.1"), list);
        String play = list.lines().filter(l -> l.startsWith("/play/")).findFirst().orElseThrow();
        // a plain transport stream is repackaged: the browser is sent to the restream
        var answer = send("GET", play, null);
        assertEquals(302, answer.statusCode());
        assertTrue(answer.headers().firstValue("Location").orElse("").startsWith("/hls/"));
        assertEquals(200_000, send("GET", play.replace("/play/", "/relay/").replace("/index.m3u8", ""), null)
                .body().length());
        assertEquals(404, send("GET", "/play/0000/index.m3u8", null).statusCode());
        assertEquals(404, send("GET", "/play/r/0000", null).statusCode());
        var page = send("GET", "/player/index.html", null);
        assertEquals(200, page.statusCode());
        assertTrue(page.headers().firstValue("Content-Security-Policy").orElse("").contains("connect-src 'self'"));
        // the icon is an image on this server: without img-src the management page may not show it
        assertTrue(send("GET", "/admin/index.html", null).headers().firstValue("Content-Security-Policy")
                .orElse("").contains("img-src 'self'"));
    }

    @Test
    void m9_listsArePreviewedWithoutChangingAnything() throws Exception {
        assertEquals(401, send("POST", "/api/v1/import/preview", null).statusCode());
        var preview = post("/api/v1/import/preview", "{\"content\":\"One,https://live.example.org/1\",\"lan\":false}");
        assertEquals(200, preview.statusCode(), preview.body());
        assertTrue(preview.body().contains("\"import:") && preview.body().contains("live.example.org"), preview.body());
        assertEquals(400, post("/api/v1/import/preview", "{\"content\":\"nothing here\",\"lan\":false}").statusCode());
        // an address in the home is recognised as such and tried; the metadata service of a cloud never is
        assertEquals(502, post("/api/v1/import/preview",
                "{\"url\":\"http://127.0.0.1:1/x\",\"lan\":false}").statusCode());
        assertEquals(400, post("/api/v1/import/preview",
                "{\"url\":\"http://169.254.169.254/latest\",\"lan\":true}").statusCode());
        assertTrue(send("GET", "/api/v1/system", ADMIN).body().contains("\"needsSetup\":false"));
        var autostart = put("/api/v1/system/autostart", "{\"enabled\":true}");
        assertEquals(409, autostart.statusCode());
    }

    @Test
    void m13_aRestrictedDeviceSeesOnlyItsGroupsAndGroupsCanBeListed() throws Exception {
        assertTrue(send("GET", "/api/v1/groups", ADMIN).body().contains("\"g\""));
        assertEquals(401, send("GET", "/api/v1/groups", null).statusCode());
        assertEquals(400, post("/api/v1/groups/rename", "{\"from\":\"absent\",\"to\":\"x\"}").statusCode());
        var created = post("/api/v1/devices",
                "{\"name\":\"kids\",\"scope\":\"PLAY\",\"validity\":\"DAY\",\"groups\":[\"cartoons\"]}");
        assertEquals(200, created.statusCode(), created.body());
        String id = created.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String ticket = created.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        String playlist = "/sub/" + ticket + "/playlist.m3u";
        send("POST", "/api/v1/refresh", ADMIN); // 409 when another test's run is still going, which serves too
        String open = "";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!open.contains("/live/") && System.nanoTime() < deadline) {
            Thread.sleep(200);
            open = send("GET", "/playlist.m3u?mode=auto&token=" + PLAYLIST, null).body();
        }
        String live = open.lines().filter(l -> l.contains("/live/")).findFirst().orElseThrow();
        String channel = live.substring(live.indexOf("/live/"), live.indexOf('?') < 0 ? live.length()
                : live.indexOf('?'));
        assertFalse(send("GET", playlist, null).body().contains("#EXTINF"));
        assertEquals(404, send("GET", "/sub/" + ticket + channel, null).statusCode());
        assertEquals(200, put("/api/v1/devices/" + id, "{\"groups\":[\"g\"]}").statusCode());
        assertTrue(send("GET", playlist, null).body().contains(",Demo"));
        assertTrue(send("GET", "/sub/" + ticket + channel, null).statusCode() != 404);
        assertEquals(200, put("/api/v1/devices/" + id, "{\"groups\":[]}").statusCode());
        assertEquals(400, put("/api/v1/devices/" + id, "{}").statusCode());
        assertEquals(404, put("/api/v1/devices/nobody", "{\"groups\":[]}").statusCode());
        assertEquals(204, send("DELETE", "/api/v1/devices/" + id, ADMIN).statusCode());
    }

    @Test
    void openApiDocumentListsEveryManagementPath(
            @org.springframework.beans.factory.annotation.Autowired
            @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
            org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping mappings)
            throws Exception {
        String document = send("GET", "/openapi.yaml", null).body();
        mappings.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .filter(path -> path.startsWith("/api/"))
                .forEach(path -> assertTrue(document.contains("  " + path + ":"), "undocumented: " + path));
    }

    @Test
    void m10_aTelevisionGetsOneAddressPerChannel() throws Exception {
        send("POST", "/api/v1/refresh", ADMIN);
        String token = "?token=" + PLAYLIST;
        String list = "";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!list.contains("/live/") && System.nanoTime() < deadline) {
            Thread.sleep(200);
            list = send("GET", "/playlist.m3u" + token + "&mode=auto&q=smooth", null).body();
        }
        String channel = list.lines().filter(l -> l.contains("/live/")).findFirst().orElseThrow();
        assertTrue(channel.endsWith(token + "&q=smooth"), channel);
        String path = URI.create(channel).getPath();
        assertEquals(401, send("GET", path, null).statusCode());
        assertEquals(404, send("GET", "/live/unknown/index.m3u8" + token, null).statusCode());
        assertEquals(400, send("GET", "/playlist.m3u" + token + "&mode=other", null).statusCode());
    }

    @Test
    void m10_theAuditTrailIsSealedAndAConfiguredTokenCannotBeReplaced() throws Exception {
        assertEquals(401, send("POST", "/api/v1/system/password", null).statusCode());
        assertEquals(409, post("/api/v1/system/password",
                "{\"current\":\"" + ADMIN + "\",\"password\":\"another-password-1\"}").statusCode());
        assertEquals(401, send("GET", "/api/v1/logs", null).statusCode());
        assertEquals(200, send("GET", "/api/v1/logs", ADMIN).statusCode());
    }

    private HttpResponse<String> pair(String code) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/pair"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"" + code + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String json, String name) {
        return json.replaceAll("(?s).*?\"" + name + "\":\"([^\"]+)\".*", "$1");
    }

    @Test
    void m12_aDeviceLinkGivesPlaybackAndNothingElse() throws Exception {
        send("POST", "/api/v1/refresh", ADMIN);
        var created = post("/api/v1/devices", "{\"name\":\"phone\",\"scope\":\"PLAY\",\"validity\":\"WEEK\"}");
        assertEquals(200, created.statusCode(), created.body());
        String ticket = field(created.body(), "token");
        String link = "/sub/" + ticket;

        String list = "";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!list.contains("/live/") && System.nanoTime() < deadline) {
            Thread.sleep(200);
            list = send("GET", link + "/playlist.m3u", null).body();
        }
        // behind the link, on this server, and without the shared token or the source address
        assertTrue(list.contains(link + "/live/"), list);
        assertTrue(!list.contains(PLAYLIST) && !list.contains(":" + origin.getAddress().getPort()), list);
        assertTrue(send("GET", link + "/player/playlist.m3u", null).body().contains(link + "/play/"));
        var sync = send("GET", link + "/device.json", null);
        assertEquals(200, sync.statusCode());
        assertTrue(sync.body().contains("\"playlistVersion\""), sync.body());
        assertEquals(404, send("GET", link + "/api/v1/config", null).statusCode());
        assertEquals(401, send("GET", "/api/v1/status", ticket).statusCode());
        assertEquals(401, send("GET", "/sub/0000.forged/playlist.m3u", null).statusCode());

        String id = field(created.body(), "id");
        assertEquals(204, send("DELETE", "/api/v1/devices/" + id, ADMIN).statusCode());
        assertEquals(401, send("GET", link + "/playlist.m3u", null).statusCode());
    }

    @Test
    void m12_aCodePairsOnceAndAMonitorOnlyReads() throws Exception {
        var offer = post("/api/v1/devices/pairing",
                "{\"name\":\"agent\",\"scope\":\"MONITOR\",\"validity\":\"DAY\"}");
        assertEquals(200, offer.statusCode(), offer.body());
        var paired = pair(field(offer.body(), "code"));
        assertEquals(200, paired.statusCode(), paired.body());
        assertEquals(400, pair(field(offer.body(), "code")).statusCode());
        String token = field(paired.body(), "token");
        assertEquals(200, send("GET", "/api/v1/status", token).statusCode());
        assertEquals(200, send("GET", "/api/v1/health/report", token).statusCode());
        assertEquals(401, send("GET", "/api/v1/config", token).statusCode());
        // a monitor asking for too much, however often, never locks the owner out
        for (int i = 0; i < 11; i++) send("GET", "/api/v1/system", token);
        assertEquals(200, send("GET", "/api/v1/status", ADMIN).statusCode());
        assertTrue(send("GET", "/.well-known/mediaflow.json", null).body().contains("\"pairing\""));
    }
}
