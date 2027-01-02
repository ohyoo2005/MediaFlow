package app.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/** One refresh: load sources, filter by authorization, probe, rank, publish. */
public final class IptvEngine {

    /**
     * @param location an http(s) URL (itself authorized) or a local file path
     * @param follow   working channels the source offers are taken over without being asked for one by one
     */
    public record Source(String id, String location, String userAgent, boolean follow) {
        public Source(String id, String location) {
            this(id, location, "");
        }

        public Source(String id, String location, String userAgent) {
            this(id, location, userAgent, false);
        }
    }

    /** A working channel of a followed source that nobody has claimed yet. */
    public record Discovered(String sourceId, String group, String name) {}

    /** Adds discovered channels to the catalog; what it declines is simply not published. */
    public interface Adopter {
        void adopt(List<Discovered> found) throws IOException;
    }

    public record Settings(int streamsPerChannel, int concurrency, int perHost, double minKilobytesPerSecond,
                           Path dataDirectory, Selection selection) {
        public Settings(int streamsPerChannel, int concurrency, int perHost, double minKilobytesPerSecond,
                        Path dataDirectory) {
            this(streamsPerChannel, concurrency, perHost, minKilobytesPerSecond, dataDirectory, Selection.defaults());
        }
    }

    public record Stream(String channelId, String group, String name, String url) {}

    public record Report(Instant finishedAt, int candidates, int published, Map<String, Integer> rejected,
                         List<String> sourceErrors, boolean keptPrevious, List<String> blockedHosts) {}

    public record Progress(int done, int total) {}

    private static final java.util.Set<String> TRANSIENT =
            java.util.Set.of("unreachable", "timeout", "too_little_data", "ok");

    private final AuthorizationPolicy policy;
    private volatile SafeFetcher sourceFetcher;
    private final Prober prober;
    private final ChannelCatalog catalog;
    private volatile List<Source> sources;
    private final Settings settings;
    private final Clock clock;
    private final HealthStore health;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile List<Stream> snapshot = List.of();
    private volatile Report lastReport;
    private volatile boolean relaxSpeed;
    private volatile Adopter adopter = found -> {};
    private volatile List<String> guides = List.of();
    private final AtomicInteger done = new AtomicInteger();
    private volatile int total;

    public IptvEngine(AuthorizationPolicy policy, SafeFetcher fetcher, Prober prober, ChannelCatalog catalog,
                      List<Source> sources, Settings settings, Clock clock) throws IOException {
        this.policy = policy;
        this.sourceFetcher = fetcher;
        this.prober = prober;
        this.catalog = catalog;
        this.sources = List.copyOf(sources);
        this.settings = settings;
        this.clock = clock;
        this.health = new HealthStore(settings.dataDirectory().resolve("health.tsv"), clock);
        loadSnapshot();
        loadSourceHealth();
    }

    /** Sources may need another route (a proxy) than the streams themselves. */
    public IptvEngine sourcesVia(SafeFetcher other) {
        sourceFetcher = other;
        return this;
    }

    public void adoptWith(Adopter next) {
        adopter = next;
    }

    /** A channel with nothing fast enough then shows its slow streams instead of nothing. */
    public IptvEngine relaxSpeedWhenEmpty(boolean relax) {
        relaxSpeed = relax;
        return this;
    }

    /** Guide addresses that the sources themselves declare, limited to authorized ones. */
    public List<String> sourceGuides() {
        return guides.stream().filter(u -> policy.check(u).allowed()).toList();
    }

    public record Unmatched(String name, int count) {}

    /** @param lastSuccess null if it never worked */
    public record SourceStatus(String id, int failures, Instant lastSuccess, String lastError) {}

    /** In source order. Sources are only reported, never switched off. */
    public List<SourceStatus> sourceStatus() {
        return sources.stream()
                .map(s -> sourceStates.getOrDefault(s.id(), new SourceStatus(s.id(), 0, null, null)))
                .toList();
    }

    /** Wanted channels that have nothing to play. */
    public List<ChannelCatalog.Channel> missing() {
        var present = streams().stream().map(Stream::channelId).collect(Collectors.toSet());
        return catalog.all().stream().filter(c -> !present.contains(c.id())).toList();
    }

    private final Map<String, SourceStatus> sourceStates = new java.util.concurrent.ConcurrentHashMap<>();

    private Path sourceHealthFile() {
        return settings.dataDirectory().resolve("source-health.tsv");
    }

    private void record(String id, String error) {
        var old = sourceStates.get(id);
        var last = old == null ? null : old.lastSuccess();
        sourceStates.put(id, error == null ? new SourceStatus(id, 0, clock.instant(), null)
                : new SourceStatus(id, old == null ? 1 : old.failures() + 1, last,
                        error.replaceAll("[\\t\\r\\n]", " ")));
    }

    private void saveSourceHealth() throws IOException {
        var text = new StringBuilder();
        for (var s : sourceStatus()) {
            text.append(s.id().replaceAll("[\\t\\r\\n]", " ")).append('\t').append(s.failures()).append('\t')
                    .append(s.lastSuccess() == null ? 0 : s.lastSuccess().toEpochMilli()).append('\t')
                    .append(s.lastError() == null ? "" : s.lastError()).append('\n');
        }
        AtomicFiles.write(sourceHealthFile(), text.toString());
    }

    private void loadSourceHealth() throws IOException {
        if (!Files.exists(sourceHealthFile())) return;
        for (String line : AtomicFiles.readLenient(sourceHealthFile())) {
            var parts = line.split("\t", 4);
            if (parts.length != 4) continue;
            try {
                long success = Long.parseLong(parts[2]);
                sourceStates.put(parts[0], new SourceStatus(parts[0], Integer.parseInt(parts[1]),
                        success == 0 ? null : Instant.ofEpochMilli(success), parts[3].isEmpty() ? null : parts[3]));
            } catch (NumberFormatException damaged) {
                // that source starts over
            }
        }
    }

    /** Makes one finished channel playable while the others are still being measured. */
    private synchronized void publishEarly(ChannelCatalog.Channel channel,
                                           Map<String, ChannelCatalog.Channel> candidates,
                                           Map<String, HealthStore.Health> results) {
        var own = new LinkedHashMap<String, HealthStore.Health>();
        results.forEach((url, h) -> {
            if (candidates.get(url).id().equals(channel.id())) own.put(url, h);
        });
        if (own.isEmpty()) return; // the previous entries stay until the refresh has a verdict
        var ranked = rank(candidates, own);
        var current = snapshot.stream().collect(Collectors.groupingBy(Stream::channelId));
        var merged = new ArrayList<Stream>();
        for (var wanted : catalog.all()) {
            merged.addAll(wanted.id().equals(channel.id()) ? ranked : current.getOrDefault(wanted.id(), List.of()));
        }
        snapshot = List.copyOf(merged);
    }

    private static final int UNMATCHED_LIMIT = 500;
    private static final int UNMATCHED_NAME_LIMIT = 128;
    private volatile List<Unmatched> unmatched = List.of();
    private volatile Map<String, String> sourceLogos = Map.of();
    private final Map<String, Integer> families = new java.util.concurrent.ConcurrentHashMap<>();

    /** Names from the last refresh that no channel claimed, most frequent first. */
    public List<Unmatched> unmatched() {
        return unmatched;
    }

    /** Logo announced by a source, if its address is still authorized. */
    public java.util.Optional<String> sourceLogo(String channelId) {
        return java.util.Optional.ofNullable(sourceLogos.get(channelId)).filter(u -> policy.check(u).allowed());
    }

    /** @param family 4 or 6; streams whose host cannot be resolved are in neither */
    public List<Stream> streams(int family) {
        return streams().stream()
                .filter(s -> families.computeIfAbsent(s.url(), IptvEngine::addressFamily) == family)
                .toList();
    }

    /**
     * The catalog channels a source offers, from what is already on disk: nothing is fetched. Empty when
     * the source has never been read.
     */
    Set<String> provided(Source source) {
        try {
            Path file = isRemote(source) ? cacheFile(source) : localFile(source);
            if (!Files.exists(file)) return Set.of();
            return SourceParser.parse(String.join("\n", AtomicFiles.readLenient(file)), source.id()).stream()
                    .flatMap(e -> catalog.match(e.name()).stream()).map(ChannelCatalog.Channel::id)
                    .collect(Collectors.toSet());
        } catch (IOException e) {
            return Set.of();
        }
    }

    private Path cacheFile(Source source) {
        return settings.dataDirectory().resolve("source-cache").resolve(Ids.of(source.id() + "\n" + source.location()));
    }

    private Path localFile(Source source) throws IOException {
        return Importer.isStored(source.location())
                ? Importer.resolve(settings.dataDirectory(), source.location()) : Path.of(source.location());
    }

    /** Takes effect at the next refresh. */
    void updateSources(List<Source> next) {
        sources = List.copyOf(next);
    }

    public boolean isRunning() { return running.get(); }

    public Report lastReport() { return lastReport; }

    public Progress progress() { return new Progress(done.get(), total); }

    public boolean mediaInspectionAvailable() { return prober.inspectionAvailable(); }

    /** Re-checked on every read, so an expired or removed grant takes effect immediately. */
    public List<Stream> streams() {
        return snapshot.stream()
                .filter(s -> catalog.contains(s.channelId()) && policy.check(s.url()).allowed())
                // a channel moved to another group is there at once: devices are restricted by group
                .map(s -> new Stream(s.channelId(), catalog.group(s.channelId()), s.name(), s.url()))
                .toList();
    }

    /** @return null when a refresh is already running */
    public Report refresh() throws IOException, InterruptedException {
        if (!running.compareAndSet(false, true)) return null;
        var previous = snapshot;
        boolean completed = false;
        try {
            done.set(0);
            total = 0;
            boolean incomplete = false;
            var rejected = new TreeMap<String, Integer>();
            var errors = new ArrayList<String>();
            var candidates = new LinkedHashMap<String, ChannelCatalog.Channel>();
            var strangers = new java.util.HashMap<String, Integer>();
            var logos = new java.util.HashMap<String, String>();
            var declared = new java.util.LinkedHashSet<String>();
            var wanted = sources;
            var offered = new LinkedHashMap<String, Discovered>();
            var blocked = new java.util.concurrent.ConcurrentSkipListSet<String>();
            var contents = loadAll(wanted);
            for (int i = 0; i < wanted.size(); i++) {
                Source source = wanted.get(i);
                Loaded loaded = contents.get(i);
                record(source.id(), loaded.error());
                if (loaded.error() != null) errors.add(source.id() + ": " + loaded.error());
                if (loaded.entries() == null) {
                    incomplete = true;
                    continue;
                }
                declared.addAll(loaded.guides());
                for (Entry entry : loaded.entries()) {
                    var channel = catalog.match(entry.name());
                    if (channel.isEmpty()) {
                        String name = entry.name().length() > UNMATCHED_NAME_LIMIT
                                ? entry.name().substring(0, UNMATCHED_NAME_LIMIT) : entry.name();
                        strangers.merge(name, 1, Integer::sum);
                        if (!source.follow()) continue;
                        channel = offer(source, entry, loaded.groups(), offered);
                        if (channel.isEmpty()) continue;
                    }
                    var decision = policy.check(entry.url());
                    if (!decision.allowed()) {
                        rejected.merge(decision.reason(), 1, Integer::sum);
                        if (decision.reason().equals("no_grant")) block(blocked, hostOf(entry.url()));
                    } else {
                        candidates.putIfAbsent(entry.url(), channel.get());
                        if (!entry.logo().isEmpty() && policy.check(entry.logo()).allowed()) {
                            logos.putIfAbsent(channel.get().id(), entry.logo());
                        }
                    }
                }
            }
            guides = List.copyOf(declared);
            var outcomes = new java.util.concurrent.ConcurrentHashMap<String, String>();
            var measured = probeAll(candidates, rejected, outcomes, blocked);
            adopt(offered, candidates, measured.keySet(), errors);
            unmatched = strangers.entrySet().stream()
                    .filter(e -> catalog.match(e.getKey()).isEmpty())
                    .map(e -> new Unmatched(e.getKey(), e.getValue()))
                    .sorted(Comparator.comparingInt((Unmatched u) -> -u.count()).thenComparing(Unmatched::name))
                    .limit(UNMATCHED_LIMIT)
                    .toList();
            var next = rank(candidates, measured);
            // an outage must not wipe a working list; authorization is still enforced by streams()
            // Only transient failures qualify: anything that failed an authorization check is dropped.
            var survivors = previous.stream()
                    .filter(s -> TRANSIENT.contains(outcomes.getOrDefault(s.url(), "unreachable")))
                    .toList();
            boolean outage = next.isEmpty() && (!errors.isEmpty() || !candidates.isEmpty());
            boolean keep = outage && !survivors.isEmpty();
            if (Thread.interrupted()) throw new InterruptedException();
            var published = keep ? survivors : next;
            snapshot = published;
            sourceLogos = Map.copyOf(logos);
            families.clear();
            saveSnapshot();
            health.save(incomplete ? null : candidates.keySet());
            saveSourceHealth();
            lastReport = new Report(clock.instant(), candidates.size(), streams().size(), rejected, errors, keep,
                    List.copyOf(blocked));
            completed = true;
            return lastReport;
        } finally {
            if (!completed) snapshot = previous; // a cancelled or failed refresh leaves no trace
            running.set(false);
        }
    }

    /** @return the channel this entry would become, if its name can be one */
    private static java.util.Optional<ChannelCatalog.Channel> offer(Source source, Entry entry,
                                                                   Map<String, String> groups,
                                                                   Map<String, Discovered> offered) {
        String name = entry.name().replaceAll("\\p{Cntrl}", " ").strip();
        if (!Importer.fits(name)) return java.util.Optional.empty();
        String id = Ids.of(ChannelCatalog.normalize(name));
        String group = groups.getOrDefault(entry.name(), "");
        var found = offered.computeIfAbsent(id, k -> new Discovered(source.id(),
                Importer.fits(group) ? group : "未分组", name));
        return java.util.Optional.of(new ChannelCatalog.Channel(id, found.group(), found.name()));
    }

    private void adopt(Map<String, Discovered> offered, Map<String, ChannelCatalog.Channel> candidates,
                       Set<String> working, List<String> errors) {
        var usable = working.stream().map(url -> candidates.get(url).id()).collect(Collectors.toSet());
        var found = offered.entrySet().stream().filter(e -> usable.contains(e.getKey())).map(Map.Entry::getValue)
                .toList();
        if (found.isEmpty()) return;
        try {
            adopter.adopt(found);
        } catch (IOException e) {
            errors.add("new channels not saved: " + e.getClass().getSimpleName());
        }
    }

    private static final int BLOCKED_LIMIT = 50;

    private static void block(Set<String> blocked, String host) {
        if (host != null && blocked.size() < BLOCKED_LIMIT) blocked.add(host.toLowerCase(java.util.Locale.ROOT));
    }

    private static String hostOf(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final int SOURCES_AT_ONCE = 8;

    /** Thousands of sources read one after another would never finish. Results keep the order given. */
    private List<Loaded> loadAll(List<Source> wanted) throws InterruptedException {
        var permits = new Semaphore(SOURCES_AT_ONCE);
        var tasks = wanted.stream().<Callable<Loaded>>map(source -> () -> {
            permits.acquire();
            try {
                return load(source);
            } finally {
                permits.release();
            }
        }).toList();
        var loaded = new ArrayList<Loaded>(wanted.size());
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var future : executor.invokeAll(tasks)) {
                try {
                    loaded.add(future.get());
                } catch (java.util.concurrent.ExecutionException e) {
                    loaded.add(new Loaded(null, "internal_error"));
                }
            }
        }
        return loaded;
    }

    /** @param entries null when neither the source nor a cached copy is usable */
    private record Loaded(List<Entry> entries, String error, List<String> guides, Map<String, String> groups) {
        Loaded(List<Entry> entries, String error) {
            this(entries, error, List.of(), Map.of());
        }

        static Loaded from(String content, Source source, List<Entry> entries, String error) {
            return new Loaded(entries, error, SourceParser.guides(content),
                    source.follow() ? Importer.groups(content) : Map.of());
        }
    }

    /** Falls back to the last content that had entries; every entry is still authorized and probed. */
    private Loaded load(Source source) throws InterruptedException {
        Path cache = cacheFile(source);
        String error;
        try {
            // a location that is no longer granted must not be served from cache either
            if (isRemote(source) && !policy.check(source.location()).allowed()) {
                return new Loaded(List.of(), policy.check(source.location()).reason());
            }
            String content = read(source);
            var entries = SourceParser.parse(content, source.id());
            if (!entries.isEmpty()) {
                try {
                    AtomicFiles.write(cache, content);
                } catch (IOException e) {
                    return Loaded.from(content, source, entries, "cache not written: " + e.getClass().getSimpleName());
                }
                return Loaded.from(content, source, entries, null);
            }
            error = "no entries";
        } catch (SafeFetcher.Denied e) {
            return new Loaded(List.of(), e.getMessage());
        } catch (IOException e) {
            error = e.getClass().getSimpleName() + " " + e.getMessage();
        }
        try {
            if (Files.exists(cache)) {
                String content = String.join("\n", AtomicFiles.readLenient(cache));
                return Loaded.from(content, source, SourceParser.parse(content, source.id()),
                        error + " (using cached copy)");
            }
        } catch (IOException e) {
            error = error + " (cache unreadable)";
        }
        return new Loaded(null, error);
    }

    private static boolean isRemote(Source source) {
        return source.location().matches("(?i)^https?://.*");
    }

    private String read(Source source) throws IOException, InterruptedException {
        if (!isRemote(source)) {
            return Files.readString(localFile(source), StandardCharsets.UTF_8);
        }
        var result = sourceFetcher.fetch(source.location(), 5 * 1024 * 1024, Duration.ofSeconds(30), source.userAgent());
        if (result.truncated()) throw new IOException("source incomplete or too large");
        return new String(result.body(), StandardCharsets.UTF_8);
    }

    private Map<String, HealthStore.Health> probeAll(Map<String, ChannelCatalog.Channel> candidates,
                                                     Map<String, Integer> rejected,
                                                     Map<String, String> outcomes,
                                                     Set<String> blocked)
            throws IOException, InterruptedException {
        var results = new java.util.concurrent.ConcurrentHashMap<String, HealthStore.Health>();
        var slow = new java.util.concurrent.ConcurrentHashMap<String, HealthStore.Health>();
        var failures = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
        var global = new Semaphore(Math.max(1, settings.concurrency()));
        var hosts = new java.util.concurrent.ConcurrentHashMap<String, Semaphore>();
        var tasks = new ArrayList<Callable<Void>>();
        total = candidates.size();
        var selection = settings.selection();
        boolean quick = selection.mode() == Selection.Mode.QUICK;
        // most promising first, so that quick mode can stop early
        var order = candidates.keySet().stream()
                .sorted(Comparator.<String, Boolean>comparing(u -> !selection.isPinned(u))
                        .thenComparingDouble(u -> -health.expectation(u)))
                .toList();
        // Thread scheduling gives no ordering, so quick mode probes each channel's candidates one
        // after another in a single task. Full mode probes everything independently.
        var queues = new LinkedHashMap<String, List<String>>();
        for (String url : order) {
            queues.computeIfAbsent(quick ? candidates.get(url).id() : url, k -> new ArrayList<>()).add(url);
        }
        var remaining = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        candidates.values().forEach(c -> remaining.computeIfAbsent(c.id(), k -> new AtomicInteger()).incrementAndGet());
        for (var queue : queues.values()) {
            tasks.add(() -> {
                int good = 0;
                for (String url : queue) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (quick && good >= settings.streamsPerChannel()) {
                        done.incrementAndGet();
                    } else if (health.isFrozen(url)) {
                        failures.merge("frozen", 1, Integer::sum);
                        done.incrementAndGet();
                    } else if (probeOne(url, hosts, global, results, slow, failures, outcomes, blocked)) {
                        good++;
                    }
                    var channel = candidates.get(url);
                    if (remaining.get(channel.id()).decrementAndGet() == 0) {
                        // a slow line is better than none for a wanted channel, not a reason to take one on
                        if (relaxSpeed && catalog.contains(channel.id())) fillFromSlow(channel, candidates, results, slow);
                        publishEarly(channel, candidates, results);
                    }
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

    private static void fillFromSlow(ChannelCatalog.Channel channel, Map<String, ChannelCatalog.Channel> candidates,
                                     Map<String, HealthStore.Health> results,
                                     Map<String, HealthStore.Health> slow) {
        if (results.keySet().stream().anyMatch(u -> candidates.get(u).equals(channel))) return;
        slow.forEach((url, health) -> {
            if (candidates.get(url).equals(channel)) results.put(url, health);
        });
    }

    /** @return true when the stream is usable */
    private boolean probeOne(String url, Map<String, Semaphore> hosts, Semaphore global,
                             Map<String, HealthStore.Health> results, Map<String, HealthStore.Health> slow,
                             Map<String, Integer> failures,
                             Map<String, String> outcomes, Set<String> blocked) throws InterruptedException {
        var host = hosts.computeIfAbsent(java.net.URI.create(url).getHost(),
                h -> new Semaphore(Math.max(1, settings.perHost())));
        host.acquire();
        try {
            global.acquire();
            try {
                var m = prober.probe(url);
                block(blocked, m.refused());
                var h = health.record(url, m);
                String unwanted = m.ok()
                        ? settings.selection().rejection(m, settings.minKilobytesPerSecond())
                        : m.reason();
                // an unwanted stream must not come back through the outage fallback
                outcomes.put(url, unwanted == null ? m.reason() : unwanted);
                if (unwanted != null) {
                    failures.merge(unwanted, 1, Integer::sum);
                    if (unwanted.equals("too_slow")) slow.put(url, h);
                    return false;
                }
                results.put(url, h);
                return true;
            } finally {
                global.release();
                done.incrementAndGet();
            }
        } finally {
            host.release();
        }
    }

    private List<Stream> rank(Map<String, ChannelCatalog.Channel> candidates, Map<String, HealthStore.Health> ok) {
        var selection = settings.selection();
        var families = new java.util.HashMap<String, Integer>();
        Comparator<Map.Entry<String, HealthStore.Health>> order =
                Comparator.comparing(e -> !selection.isPinned(e.getKey()));
        for (String key : selection.sortBy()) {
            Comparator<Map.Entry<String, HealthStore.Health>> next = switch (key) {
                case "success" -> Comparator.comparingDouble(e -> -e.getValue().successRate());
                case "resolution" -> Comparator.comparingInt(e -> -e.getValue().height());
                case "speed" -> Comparator.comparingDouble(e -> -e.getValue().kilobytesPerSecond());
                case "delay" -> Comparator.comparingLong(e -> e.getValue().delayMillis() < 0
                        ? Long.MAX_VALUE : e.getValue().delayMillis());
                default -> {
                    int wanted = key.equals("ipv6") ? 6 : 4;
                    yield Comparator.comparing(
                            e -> families.computeIfAbsent(e.getKey(), IptvEngine::addressFamily) != wanted);
                }
            };
            order = order.thenComparing(next);
        }
        order = order.thenComparing(Map.Entry::getKey);
        var streams = new ArrayList<Stream>();
        var byChannel = ok.entrySet().stream().collect(Collectors.groupingBy(e -> candidates.get(e.getKey()).id()));
        for (var channel : catalog.all()) {
            byChannel.getOrDefault(channel.id(), List.of()).stream()
                    .sorted(order)
                    .limit(settings.streamsPerChannel())
                    .forEach(e -> streams.add(new Stream(channel.id(), channel.group(), channel.name(), e.getKey())));
        }
        return List.copyOf(streams);
    }

    /** 4, 6 (IPv6 only) or 0 when the name cannot be resolved. */
    private static int addressFamily(String url) {
        try {
            var addresses = java.net.InetAddress.getAllByName(java.net.URI.create(url).getHost());
            return java.util.Arrays.stream(addresses).anyMatch(a -> a instanceof java.net.Inet4Address) ? 4 : 6;
        } catch (java.net.UnknownHostException e) {
            return 0;
        }
    }

    private Path snapshotFile() { return settings.dataDirectory().resolve("snapshot.tsv"); }

    private void saveSnapshot() throws IOException {
        var text = new StringBuilder();
        snapshot.forEach(stream -> text.append(stream.name()).append('\t').append(stream.url()).append('\n'));
        AtomicFiles.write(snapshotFile(), text.toString());
    }
    private void loadSnapshot() throws IOException {
        if (!Files.exists(snapshotFile())) return;
        var seen = new HashSet<String>();
        var loaded = new ArrayList<Stream>();
        for (String line : AtomicFiles.readLenient(snapshotFile())) {
            String[] p = line.split("\t");
            if (p.length != 2 || !seen.add(p[1])) continue;
            catalog.match(p[0]).ifPresent(c -> loaded.add(new Stream(c.id(), c.group(), c.name(), p[1])));
        }
        snapshot = List.copyOf(loaded);
    }
}
