package io.github.ohyoo2005.mediaflow.core;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** A local stream origin that can be made to fail or stall, plus an engine wired to it. */
final class TestOrigin implements AutoCloseable {

    final Map<String, byte[]> pages = new ConcurrentHashMap<>();
    volatile boolean stall;
    final java.util.Set<String> slow = ConcurrentHashMap.newKeySet(); // paths that hang
    final Map<String, String> agents = new ConcurrentHashMap<>(); // path -> last User-Agent
    private final HttpServer server;
    private final SafeFetcher fetcher;
    private final AuthorizationPolicy policy = new AuthorizationPolicy(
            List.of(new AuthorizationPolicy.Grant("t", "127.0.0.1", null, "test", null, true)),
            List.of(), Clock.systemDefaultZone());

    TestOrigin() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try {
                if (stall || slow.contains(exchange.getRequestURI().getPath())) Thread.sleep(60_000);
                agents.put(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("User-Agent"));
                byte[] body = pages.get(exchange.getRequestURI().getPath());
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        fetcher = new SafeFetcher(policy);
        pages.put("/a.ts", new byte[100_000]);
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    void list(String path, String... streamPaths) {
        var text = new StringBuilder();
        for (String p : streamPaths) text.append("Demo,").append(url(p)).append('\n');
        pages.put(path, text.toString().getBytes(StandardCharsets.UTF_8));
    }

    IptvEngine engine(Path data, String... sourcePaths) throws IOException {
        var sources = java.util.Arrays.stream(sourcePaths).map(p -> new IptvEngine.Source(p, url(p))).toList();
        return new IptvEngine(policy, fetcher, new Prober(fetcher, Duration.ofSeconds(20), "ffprobe"),
                new ChannelCatalog(Map.of("g", List.of("Demo")), Map.of()), sources,
                new IptvEngine.Settings(5, 4, 4, 1, data), Clock.systemDefaultZone());
    }

    IptvEngine engine(Path data, String ffprobe, Selection selection, IptvEngine.Source... sources) throws IOException {
        return new IptvEngine(policy, fetcher, new Prober(fetcher, Duration.ofSeconds(3), ffprobe),
                new ChannelCatalog(Map.of("g", List.of("Demo")), Map.of()), List.of(sources),
                new IptvEngine.Settings(selection.mode() == Selection.Mode.QUICK ? 1 : 5, 1, 1, 1, data, selection),
                Clock.systemDefaultZone());
    }

    /** One channel per name, each with the stream at "/name.ts". */
    IptvEngine channels(Path data, String... names) throws IOException {
        var text = new StringBuilder();
        for (String name : names) {
            text.append(name).append(',').append(url("/" + name + ".ts")).append('\n');
            pages.put("/" + name + ".ts", new byte[100_000]);
        }
        pages.put("/channels", text.toString().getBytes(StandardCharsets.UTF_8));
        return new IptvEngine(policy, fetcher, new Prober(fetcher, Duration.ofSeconds(20), "ffprobe"),
                new ChannelCatalog(Map.of("g", List.of(names)), Map.of()),
                List.of(new IptvEngine.Source("list", url("/channels"))),
                new IptvEngine.Settings(5, 4, 4, 1, data), Clock.systemDefaultZone());
    }

    @Override
    public void close() {
        fetcher.close();
        server.stop(0);
    }
}
