package io.github.ohyoo2005.mediaflow.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The only way this service reads HTTP. Each redirect hop is re-authorized. */
public final class SafeFetcher implements AutoCloseable {

    public record Result(URI finalUri, byte[] body, boolean truncated, long millisToHeaders, long millisTotal) {}

    public static final class Denied extends IOException {
        private static final long serialVersionUID = 1L;

        private final String host;

        public Denied(String reason) { this(reason, null); }

        Denied(String reason, String host) {
            super(reason);
            this.host = host;
        }

        /** The host that was refused, or null when the reason is not about a host. */
        public String host() { return host; }
    }

    private final AuthorizationPolicy policy;
    private final HttpClient client;
    private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public SafeFetcher(AuthorizationPolicy policy) {
        this(policy, () -> null);
    }

    /** @param proxy asked on every request; null means direct */
    public SafeFetcher(AuthorizationPolicy policy, java.util.function.Supplier<java.net.InetSocketAddress> proxy) {
        this.policy = policy;
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .proxy(new Route(proxy))
                .build();
    }

    /** Home devices are always reached directly; everything else through the proxy, if one is set. */
    private final class Route extends java.net.ProxySelector {
        private final java.util.function.Supplier<java.net.InetSocketAddress> proxy;

        Route(java.util.function.Supplier<java.net.InetSocketAddress> proxy) {
            this.proxy = proxy;
        }

        @Override
        public java.util.List<java.net.Proxy> select(URI uri) {
            var decision = policy.check(uri.toString());
            if (decision.allowed() && decision.grant().lan()) return java.util.List.of(java.net.Proxy.NO_PROXY);
            var address = proxy.get();
            if (address != null) {
                if (address.isUnresolved()) address = new java.net.InetSocketAddress(address.getHostString(), address.getPort());
                return java.util.List.of(new java.net.Proxy(java.net.Proxy.Type.HTTP, address));
            }
            var system = java.net.ProxySelector.getDefault();
            return system == null ? java.util.List.of(java.net.Proxy.NO_PROXY) : system.select(uri);
        }

        @Override
        public void connectFailed(URI uri, java.net.SocketAddress address, IOException failure) {
            // the request itself reports the failure
        }
    }

    /** Reads at most maxBytes; the deadline covers connect, redirects and body. */
    public Result fetch(String url, int maxBytes, Duration deadline) throws IOException, InterruptedException {
        return fetch(url, maxBytes, deadline, "");
    }

    /** @param userAgent blank for the default */
    public Result fetch(String url, int maxBytes, Duration deadline, String userAgent)
            throws IOException, InterruptedException {
        String agent = userAgent == null || userAgent.isBlank() ? "mediaflow/0.1" : userAgent;
        var body = new ByteArrayOutputStream();
        var state = new State();
        Future<?> task = executor.submit(() -> {
            read(url, maxBytes, deadline, agent, body, state);
            return null;
        });
        try {
            task.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            // a live stream never ends: keep what arrived in time
            if (state.finalUri == null || body.size() == 0) throw new IOException("timeout");
            state.truncated = true;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) throw io;
            throw new IOException(e.getCause());
        } finally {
            task.cancel(true);
        }
        long total = (System.nanoTime() - state.started) / 1_000_000;
        return new Result(state.finalUri, body.toByteArray(), state.truncated, state.headerMillis, Math.max(1, total));
    }

    /** The body of an authorized address, for content that is passed on as it arrives. */
    public InputStream open(String url) throws IOException, InterruptedException {
        return follow(url, Duration.ofSeconds(15), "mediaflow/0.1").response().body();
    }

    private record Hop(URI uri, HttpResponse<InputStream> response) {}

    /** Every redirect is authorized before it is followed. */
    private Hop follow(String url, Duration headerDeadline, String agent) throws IOException, InterruptedException {
        String current = url;
        for (int hop = 0; hop <= 5; hop++) {
            URI uri = authorize(current);
            var request = HttpRequest.newBuilder(uri).timeout(headerDeadline)
                    .header("User-Agent", agent).GET().build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status == 200) return new Hop(uri, response);
            response.body().close();
            if (status < 300 || status >= 400) throw new IOException("http_" + status);
            current = uri.resolve(response.headers().firstValue("Location")
                    .orElseThrow(() -> new IOException("redirect without location"))).toString();
        }
        throw new IOException("too many redirects");
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url.strip()).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final class State {
        final long started = System.nanoTime();
        volatile URI finalUri;
        volatile long headerMillis;
        volatile boolean truncated;
    }

    private void read(String url, int maxBytes, Duration deadline, String agent, ByteArrayOutputStream body,
                      State state)
            throws IOException, InterruptedException {
        var hop = follow(url, deadline, agent);
        try (InputStream in = hop.response().body()) {
            state.headerMillis = (System.nanoTime() - state.started) / 1_000_000;
            state.finalUri = hop.uri();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer, 0, Math.min(buffer.length, maxBytes - body.size()))) > 0) {
                body.write(buffer, 0, n);
                if (body.size() >= maxBytes) {
                    state.truncated = true;
                    break;
                }
            }
        }
    }

    /** Authorization plus a network-address check, so public names cannot reach home devices. */
    public URI authorize(String url) throws IOException {
        var decision = policy.check(url);
        if (!decision.allowed()) throw new Denied(decision.reason(), hostOf(url));
        URI uri = URI.create(url.strip());
        for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
            if (address.isLinkLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress())
                throw new Denied("address_forbidden");
            if (isInternal(address) && !decision.grant().lan()) throw new Denied("lan_address_without_lan_grant");
        }
        return uri;
    }

    private static boolean isInternal(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress()) return true;
        byte[] b = address.getAddress();
        if (b.length == 16) return (b[0] & 0xfe) == 0xfc;             // IPv6 unique local
        return (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;           // 100.64.0.0/10
    }

    @Override
    public void close() {
        executor.shutdownNow();
        client.shutdownNow();
    }
}
