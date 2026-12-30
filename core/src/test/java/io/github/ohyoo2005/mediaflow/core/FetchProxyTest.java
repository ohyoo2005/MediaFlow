package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class FetchProxyTest {

    private final AuthorizationPolicy policy = new AuthorizationPolicy(List.of(
            // a documentation address: nothing answers there, so only a proxy can
            new AuthorizationPolicy.Grant("p", "203.0.113.7", null, "licensed", null, false),
            new AuthorizationPolicy.Grant("h", "127.0.0.1", null, "mine", null, true)),
            List.of(), Clock.systemUTC());

    private static HttpServer answering(String text) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = text.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static String get(SafeFetcher fetcher, String url) throws Exception {
        return new String(fetcher.fetch(url, 100, Duration.ofSeconds(5)).body(), StandardCharsets.UTF_8);
    }

    @Test
    void x1_publicAddressesUseTheProxyAndHomeAddressesDoNot() throws Exception {
        var proxy = answering("proxy");
        var home = answering("home");
        var address = new InetSocketAddress("127.0.0.1", proxy.getAddress().getPort());
        try (var fetcher = new SafeFetcher(policy, () -> address)) {
            assertEquals("proxy", get(fetcher, "http://203.0.113.7/list"));
            assertEquals("home", get(fetcher, "http://127.0.0.1:" + home.getAddress().getPort() + "/list"));
        } finally {
            proxy.stop(0);
            home.stop(0);
        }
    }

    @Test
    void x2_anUnreachableProxyIsAnOrdinaryFailure() {
        try (var fetcher = new SafeFetcher(policy, () -> new InetSocketAddress("127.0.0.1", 1))) {
            assertThrows(IOException.class, () -> get(fetcher, "http://203.0.113.7/list"));
        }
    }
}
