package io.github.ohyoo2005.mediaflow.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InitialPasswordTest {

    private static final String CHOSEN = "my-own-password-1";
    private static Path data;

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        data = Files.createTempDirectory("mediaflow-password");
        registry.add("mediaflow.data-directory", data::toString);
        registry.add("mediaflow.generate-admin-token", () -> "true");
        registry.add("mediaflow.refresh-initial-delay", () -> "PT1H");
    }

    private HttpResponse<String> send(String method, String path, String bearer, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Authorization", "Bearer " + bearer);
        if (body != null) request.header("Content-Type", "application/json");
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String change(String current, String password) {
        return "{\"current\":\"" + current + "\",\"password\":\"" + password + "\"}";
    }

    @Test
    void theInitialPasswordOnlyServesToReplaceIt() throws Exception {
        String initial = Files.readString(data.resolve("admin-token")).strip();
        assertTrue(send("GET", "/api/v1/system", initial, null).body().contains("\"passwordInitial\":true"));
        assertEquals(428, send("GET", "/api/v1/config", initial, null).statusCode());
        assertEquals(428, send("POST", "/api/v1/refresh", initial, null).statusCode());
        assertEquals(400, send("POST", "/api/v1/system/password", initial, change(initial, "short")).statusCode());

        assertEquals(200, send("POST", "/api/v1/system/password", initial, change(initial, CHOSEN)).statusCode());

        assertEquals(401, send("GET", "/api/v1/config", initial, null).statusCode());
        assertEquals(200, send("GET", "/api/v1/config", CHOSEN, null).statusCode());
        assertEquals(400, send("POST", "/api/v1/system/password", CHOSEN,
                change("not-the-current-one", "next-password-2")).statusCode());
    }
}
