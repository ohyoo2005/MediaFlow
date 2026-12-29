package io.github.ohyoo2005.mediaflow.server;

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
        origin.start();
        Path dir = Files.createTempDirectory("mediaflow-test");
        Path list = dir.resolve("list.txt");
        Files.writeString(list, "Demo,http://127.0.0.1:" + origin.getAddress().getPort() + "/live.ts\n"
                + "Demo,http://ungranted.invalid/live.ts\n");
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
}
