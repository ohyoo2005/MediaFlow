package io.github.ohyoo2005.mediaflow.core;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * Tries the channels of a list before it is added, so the owner can choose among those that work.
 * Only hosts the owner has just authorized are contacted; nothing is configured or published.
 */
public final class ListCheck implements AutoCloseable {

    public record Allowed(String host, boolean lan) {}

    /** What the owner has decided so far: the rules the check has to follow. */
    public record Rules(Supplier<List<AuthorizationPolicy.Grant>> grants, List<String> blockedKeywords,
                        boolean requireHttps, Clock clock) {}

    /**
     * @param reason  "ok", or why the last line tried did not work
     * @param refused hosts that would have to be authorized for this channel to be tried fully
     */
    public record Result(String name, String group, boolean ok, String reason, int kilobytesPerSecond, int height,
                         List<String> refused) {}

    /** @param results those from the requested position on */
    public record Progress(boolean running, int total, int done, List<Result> results) {}

    private static final int AT_ONCE = 24;
    private static final int PER_HOST = 2;
    private static final int LINES_PER_CHANNEL = 3;

    private final Rules rules;
    private final Duration timeout;
    private final String ffprobe;
    private final List<Result> results = new ArrayList<>();
    private Thread job;
    private int total;

    public ListCheck(Rules rules, Duration timeout, String ffprobe) {
        this.rules = rules;
        this.timeout = timeout;
        this.ffprobe = ffprobe;
    }

    /**
     * @param channels names as the preview gave them; empty for every channel of the list
     * @param hosts    the hosts the owner allows for this list, with {@code basis} as the reason
     * @return false when a check is already running
     * @throws IllegalArgumentException when there is nothing that may be checked
     */
    public synchronized boolean start(String content, Set<String> channels, List<Allowed> hosts, String basis) {
        if (running()) return false;
        if (hosts.isEmpty() || hosts.size() > ManagedConfig.LIMIT) {
            throw new IllegalArgumentException("choose between 1 and " + ManagedConfig.LIMIT + " hosts");
        }
        var grants = new ArrayList<>(rules.grants().get());
        for (int i = 0; i < hosts.size(); i++) {
            var host = hosts.get(i);
            grants.add(new AuthorizationPolicy.Grant("check-" + i, host.host(), null, basis, null, host.lan()));
        }
        var policy = new AuthorizationPolicy(grants, rules.blockedKeywords(), rules.clock())
                .requireHttps(rules.requireHttps());
        var wanted = Importer.preview(content).channels().stream()
                .filter(c -> channels.isEmpty() || channels.contains(c.name())).toList();
        if (wanted.isEmpty()) throw new IllegalArgumentException("none of the chosen channels is in the list");
        var lines = lines(content);
        synchronized (results) {
            results.clear();
        }
        total = wanted.size();
        job = Thread.ofVirtual().name("list-check").start(() -> run(policy, wanted, lines));
        return true;
    }

    private static Map<String, List<String>> lines(String content) {
        var lines = new LinkedHashMap<String, List<String>>();
        for (var entry : SourceParser.parse(content, "check")) {
            String name = entry.name().replaceAll("\\p{Cntrl}", " ").strip();
            lines.computeIfAbsent(ChannelCatalog.normalize(name), k -> new ArrayList<>()).add(entry.url());
        }
        return lines;
    }

    private void run(AuthorizationPolicy policy, List<Importer.Channel> channels, Map<String, List<String>> lines) {
        var global = new Semaphore(AT_ONCE);
        var hosts = new ConcurrentHashMap<String, Semaphore>();
        try (var fetcher = new SafeFetcher(policy);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var prober = new Prober(fetcher, timeout, ffprobe);
            var tasks = channels.stream().map(channel -> executor.submit(() -> {
                var result = check(policy, prober, channel,
                        lines.getOrDefault(ChannelCatalog.normalize(channel.name()), List.of()), global, hosts);
                synchronized (results) {
                    results.add(result);
                }
                return null;
            })).toList();
            try {
                for (var task : tasks) task.get();
            } catch (InterruptedException e) {
                executor.shutdownNow();
            } catch (java.util.concurrent.ExecutionException e) {
                executor.shutdownNow();
                throw new IllegalStateException("the list check failed", e);
            }
        }
    }

    private static Result check(AuthorizationPolicy policy, Prober prober, Importer.Channel channel, List<String> urls,
                                Semaphore global, Map<String, Semaphore> hosts) throws InterruptedException {
        var refused = new ArrayList<String>();
        String reason = "no_grant";
        int tried = 0;
        for (String url : urls) {
            var decision = policy.check(url);
            if (!decision.allowed()) {
                reason = decision.reason();
                continue;
            }
            if (tried++ == LINES_PER_CHANNEL) break;
            var host = hosts.computeIfAbsent(java.net.URI.create(url).getHost().toLowerCase(Locale.ROOT),
                    h -> new Semaphore(PER_HOST));
            host.acquire();
            try {
                global.acquire();
                try {
                    var measured = prober.probe(url);
                    if (measured.ok()) {
                        return new Result(channel.name(), channel.group(), true, "ok",
                                (int) measured.kilobytesPerSecond(), measured.height(), List.of());
                    }
                    reason = measured.reason();
                    if (measured.refused() != null) refused.add(measured.refused().toLowerCase(Locale.ROOT));
                } finally {
                    global.release();
                }
            } finally {
                host.release();
            }
        }
        return new Result(channel.name(), channel.group(), false, reason, 0, 0, refused.stream().distinct().toList());
    }

    public synchronized Progress progress(int from) {
        synchronized (results) {
            int start = Math.max(0, Math.min(from, results.size()));
            return new Progress(running(), total, results.size(), List.copyOf(results.subList(start, results.size())));
        }
    }

    private boolean running() {
        return job != null && job.isAlive();
    }

    /** Keeps what has been found so far. */
    public void cancel() {
        Thread running;
        synchronized (this) {
            running = job;
        }
        if (running == null) return;
        running.interrupt();
        try {
            running.join(Duration.ofSeconds(10));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        cancel();
    }
}
