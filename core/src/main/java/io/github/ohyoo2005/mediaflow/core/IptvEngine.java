package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/** One refresh: load sources, filter by authorization, probe, rank, publish. */
public final class IptvEngine {

    /** @param location an http(s) URL (itself authorized) or a local file path */
    public record Source(String id, String location) {}

    public record Settings(int streamsPerChannel, int concurrency, int perHost, double minKilobytesPerSecond,
                           Path dataDirectory) {}

    public record Stream(String channelId, String group, String name, String url) {}

    public record Report(Instant finishedAt, int candidates, int published, Map<String, Integer> rejected,
                         List<String> sourceErrors, boolean keptPrevious) {}

    private static final java.util.Set<String> TRANSIENT =
            java.util.Set.of("unreachable", "timeout", "too_little_data", "ok");

    private final AuthorizationPolicy policy;
    private final SafeFetcher fetcher;
    private final Prober prober;
    private final ChannelCatalog catalog;
    private final List<Source> sources;
    private final Settings settings;
    private final Clock clock;
    private final HealthStore health;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile List<Stream> snapshot = List.of();
    private volatile Report lastReport;

    public IptvEngine(AuthorizationPolicy policy, SafeFetcher fetcher, Prober prober, ChannelCatalog catalog,
                      List<Source> sources, Settings settings, Clock clock) throws IOException {
        this.policy = policy;
        this.fetcher = fetcher;
        this.prober = prober;
        this.catalog = catalog;
        this.sources = List.copyOf(sources);
        this.settings = settings;
        this.clock = clock;
        this.health = new HealthStore(settings.dataDirectory().resolve("health.tsv"), clock);
        loadSnapshot();
    }

    public boolean isRunning() { return running.get(); }

    public Report lastReport() { return lastReport; }

    /** Re-checked on every read, so an expired or removed grant takes effect immediately. */
    public List<Stream> streams() {
        return snapshot.stream().filter(s -> policy.check(s.url()).allowed()).toList();
    }

    /** @return null when a refresh is already running */
    public Report refresh() throws IOException, InterruptedException {
        if (!running.compareAndSet(false, true)) return null;
        try {
            var rejected = new TreeMap<String, Integer>();
            var errors = new ArrayList<String>();
            var candidates = new LinkedHashMap<String, ChannelCatalog.Channel>();
            for (Source source : sources) {
                try {
                    for (Entry entry : SourceParser.parse(load(source), source.id())) {
                        var channel = catalog.match(entry.name());
                        if (channel.isEmpty()) continue;
                        var decision = policy.check(entry.url());
                        if (!decision.allowed()) rejected.merge(decision.reason(), 1, Integer::sum);
                        else candidates.putIfAbsent(entry.url(), channel.get());
                    }
                } catch (IOException e) {
                    errors.add(source.id() + ": " + e.getClass().getSimpleName() + " " + e.getMessage());
                }
            }
            var outcomes = new java.util.concurrent.ConcurrentHashMap<String, String>();
            var measured = probeAll(candidates, rejected, outcomes);
            var next = rank(candidates, measured);
            // an outage must not wipe a working list; authorization is still enforced by streams()
            // Only transient failures qualify: anything that failed an authorization check is dropped.
            var survivors = snapshot.stream()
                    .filter(s -> TRANSIENT.contains(outcomes.getOrDefault(s.url(), "unreachable")))
                    .toList();
            boolean outage = next.isEmpty() && (!errors.isEmpty() || !candidates.isEmpty());
            boolean keep = outage && !survivors.isEmpty();
            snapshot = keep ? survivors : next;
            saveSnapshot();
            health.save(candidates.keySet());
            lastReport = new Report(clock.instant(), candidates.size(), streams().size(), rejected, errors, keep);
            return lastReport;
        } finally {
            running.set(false);
        }
    }

    private String load(Source source) throws IOException, InterruptedException {
        if (!source.location().matches("(?i)^https?://.*")) {
            return Files.readString(Path.of(source.location()), StandardCharsets.UTF_8);
        }
        var result = fetcher.fetch(source.location(), 5 * 1024 * 1024, Duration.ofSeconds(30));
        if (result.truncated()) throw new IOException("source incomplete or too large");
        return new String(result.body(), StandardCharsets.UTF_8);
    }

    private Map<String, HealthStore.Health> probeAll(Map<String, ChannelCatalog.Channel> candidates,
                                                     Map<String, Integer> rejected,
                                                     Map<String, String> outcomes)
            throws IOException, InterruptedException {
        var results = new java.util.concurrent.ConcurrentHashMap<String, HealthStore.Health>();
        var failures = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
        var global = new Semaphore(Math.max(1, settings.concurrency()));
        var hosts = new java.util.concurrent.ConcurrentHashMap<String, Semaphore>();
        var tasks = new ArrayList<Callable<Void>>();
        for (String url : candidates.keySet()) {
            if (health.isFrozen(url)) {
                failures.merge("frozen", 1, Integer::sum);
                continue;
            }
            tasks.add(() -> {
                var host = hosts.computeIfAbsent(java.net.URI.create(url).getHost(),
                        h -> new Semaphore(Math.max(1, settings.perHost())));
                host.acquire();
                try {
                    global.acquire();
                    try {
                        var m = prober.probe(url);
                        var h = health.record(url, m);
                        outcomes.put(url, m.reason());
                        if (!m.ok()) failures.merge(m.reason(), 1, Integer::sum);
                        else if (m.kilobytesPerSecond() > 0 && m.kilobytesPerSecond() < settings.minKilobytesPerSecond())
                            failures.merge("too_slow", 1, Integer::sum);
                        else results.put(url, h);
                    } finally {
                        global.release();
                    }
                } finally {
                    host.release();
                }
                return null;
            });
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var future : executor.invokeAll(tasks)) {
                try {
                    future.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    failures.merge("internal_error", 1, Integer::sum);
                }
            }
        }
        failures.forEach((k, v) -> rejected.merge(k, v, Integer::sum));
        return results;
    }

    private List<Stream> rank(Map<String, ChannelCatalog.Channel> candidates, Map<String, HealthStore.Health> ok) {
        Comparator<Map.Entry<String, HealthStore.Health>> order = Comparator
                .<Map.Entry<String, HealthStore.Health>>comparingDouble(e -> -e.getValue().successRate())
                .thenComparingInt(e -> -e.getValue().height())
                .thenComparingDouble(e -> -e.getValue().kilobytesPerSecond())
                .thenComparing(Map.Entry::getKey);
        var streams = new ArrayList<Stream>();
        for (var channel : catalog.all()) {
            ok.entrySet().stream()
                    .filter(e -> channel.equals(candidates.get(e.getKey())))
                    .sorted(order)
                    .limit(settings.streamsPerChannel())
                    .forEach(e -> streams.add(new Stream(channel.id(), channel.group(), channel.name(), e.getKey())));
        }
        return List.copyOf(streams);
    }

    private Path snapshotFile() { return settings.dataDirectory().resolve("snapshot.tsv"); }

    private void saveSnapshot() throws IOException {
        Files.createDirectories(settings.dataDirectory());
        var lines = snapshot.stream().map(s -> s.name() + "\t" + s.url()).toList();
        Path temp = settings.dataDirectory().resolve("snapshot.tmp");
        Files.write(temp, lines, StandardCharsets.UTF_8);
        Files.move(temp, snapshotFile(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void loadSnapshot() throws IOException {
        if (!Files.exists(snapshotFile())) return;
        var seen = new HashSet<String>();
        var loaded = new ArrayList<Stream>();
        for (String line : Files.readAllLines(snapshotFile(), StandardCharsets.UTF_8)) {
            String[] p = line.split("\t");
            if (p.length != 2 || !seen.add(p[1])) continue;
            catalog.match(p[0]).ifPresent(c -> loaded.add(new Stream(c.id(), c.group(), c.name(), p[1])));
        }
        snapshot = List.copyOf(loaded);
    }
}
