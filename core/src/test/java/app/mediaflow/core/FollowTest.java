package app.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FollowTest {

    @TempDir
    Path data;

    private static final AuthorizationPolicy.Grant HERE =
            new AuthorizationPolicy.Grant("here", "127.0.0.1", null, "test", null, true);

    private ConfigService service;
    private IptvEngine engine;

    private void start(TestOrigin origin) throws IOException {
        var policy = new AuthorizationPolicy(List.of(HERE), List.of(), Clock.systemUTC());
        var catalog = new ChannelCatalog(Map.of(), Map.of());
        var audit = new AuditLog(data.resolve("audit.log"), Clock.systemUTC(), new LogCipher(data.resolve("log.key")));
        service = new ConfigService(new ConfigService.Base(List.of(HERE), Map.of(), Map.of(), List.of()),
                new ManagedConfigStore(data.resolve("managed.tsv")), audit, policy, catalog);
        var fetcher = new SafeFetcher(policy);
        engine = new IptvEngine(policy, fetcher,
                new Prober(fetcher, java.time.Duration.ofSeconds(3), "ffprobe"), catalog, List.of(),
                new IptvEngine.Settings(5, 4, 4, 1, data), Clock.systemUTC());
        service.attach(engine, () -> {});
        origin.pages.put("/one.ts", new byte[100_000]);
        origin.pages.put("/two.ts", new byte[100_000]);
    }

    private static void publish(TestOrigin origin, String path, String body) {
        origin.pages.put(path, body.replace("URL", origin.url("")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void configure(List<IptvEngine.Source> sources, List<ManagedConfig.Channel> channels) throws IOException {
        var now = service.current();
        service.update(new ManagedConfig(now.revision(), List.of(), sources, channels), "test");
    }

    private IptvEngine.Source followed(TestOrigin origin, String id, String path) {
        return new IptvEngine.Source(id, origin.url(path), "", true);
    }

    private List<String> names() {
        return service.current().channels().stream().map(ManagedConfig.Channel::name).toList();
    }

    @Test
    void onlyWorkingChannelsOfAFollowedSourceAreTakenOverWithTheirGroup() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            publish(origin, "/list", "#EXTM3U\n#EXTINF:-1 group-title=\"News\",One\nURL/one.ts\n"
                    + "#EXTINF:-1,Gone\nURL/missing.ts\n#EXTINF:-1,Elsewhere\nhttps://other.example.org/x.m3u8\n");
            configure(List.of(followed(origin, "a", "/list")), List.of());

            var report = engine.refresh();

            assertEquals(List.of("One"), names());
            assertEquals("News", service.current().channels().getFirst().group());
            assertEquals(1, report.published());
            assertEquals(List.of("other.example.org"), report.blockedHosts());
            assertEquals(List.of("Gone", "Elsewhere").stream().sorted().toList(),
                    engine.unmatched().stream().map(IptvEngine.Unmatched::name).sorted().toList());
        }
    }

    @Test
    void whatTheOwnerRemovedOrRegroupedStaysThatWay() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            publish(origin, "/list", "One,URL/one.ts\nTwo,URL/two.ts\n");
            var source = followed(origin, "a", "/list");
            configure(List.of(source), List.of());
            engine.refresh();
            configure(List.of(source), List.of(new ManagedConfig.Channel("Mine", "One", List.of())));

            // without waiting for a refresh: restrictions go by group
            assertEquals("Mine", engine.streams().getFirst().group());

            engine.refresh();

            assertEquals(List.of("One"), names());
            var reloaded = new ManagedConfigStore(data.resolve("managed.tsv")).load().config();
            assertEquals(List.of("two"), reloaded.ignored());
            assertTrue(reloaded.sources().getFirst().follow());
            configure(List.of(source), List.of(new ManagedConfig.Channel("Mine", "One", List.of()),
                    new ManagedConfig.Channel("Back", "Two", List.of())));
            assertEquals(List.of(), service.current().ignored());
        }
    }

    @Test
    void aSourceThatIsNotFollowedAddsNothing() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            publish(origin, "/list", "One,URL/one.ts\n");
            configure(List.of(new IptvEngine.Source("a", origin.url("/list"))), List.of());
            engine.refresh();
            assertEquals(List.of(), names());
        }
    }

    @Test
    void removingASourceTakesTheChannelsOnlyItOffered() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            publish(origin, "/a", "One,URL/one.ts\nTwo,URL/two.ts\n");
            publish(origin, "/b", "Two,URL/two.ts\n");
            var a = followed(origin, "a", "/a");
            var b = followed(origin, "b", "/b");
            configure(List.of(a, b), List.of());
            engine.refresh();
            assertEquals(List.of("One"), service.exclusiveTo("a"));

            configure(List.of(b), service.current().channels());

            assertEquals(List.of("Two"), names());
            assertEquals(List.of(), service.current().ignored());
            configure(List.of(b, a), service.current().channels());
            engine.refresh();
            assertEquals(2, names().size());
        }
    }

    @Test
    void aSourceThatWasNeverReadOrOnlyRenamedRemovesNothing() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            var channel = new ManagedConfig.Channel("g", "One", List.of());
            configure(List.of(followed(origin, "never", "/nothing")), List.of(channel));
            configure(List.of(), service.current().channels());
            assertEquals(List.of("One"), names());

            publish(origin, "/a", "One,URL/one.ts\n");
            configure(List.of(followed(origin, "a", "/a")), List.of(channel));
            engine.refresh();
            configure(List.of(followed(origin, "renamed", "/a")), service.current().channels());
            assertEquals(List.of("One"), names());
        }
    }

    @Test
    void findingsOfASourceRemovedMeanwhileAreDropped() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            service.adopt(List.of(new IptvEngine.Discovered("removed", "g", "One")));
            assertEquals(List.of(), names());
        }
    }

    @Test
    void aWorkingChannelIsStillPublishedWhenItCannotBeStored() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            publish(origin, "/list", "One,URL/one.ts\n");
            configure(List.of(followed(origin, "a", "/list")), List.of());
            Files.delete(data.resolve("managed.tsv"));
            Files.createDirectories(data.resolve("managed.tsv").resolve("in-the-way"));

            var report = engine.refresh();

            assertTrue(report.sourceErrors().stream().anyMatch(e -> e.startsWith("new channels not saved")),
                    report.toString());
            assertEquals(List.of(), names());
        }
    }

    @Test
    void aGroupCanBeRenamedAsAWhole() throws Exception {
        try (var origin = new TestOrigin()) {
            start(origin);
            configure(List.of(), List.of(new ManagedConfig.Channel("old", "One", List.of()),
                    new ManagedConfig.Channel("other", "Two", List.of())));
            service.renameGroup("old", "new", "test");
            assertEquals(List.of("new", "other"),
                    service.current().channels().stream().map(ManagedConfig.Channel::group).toList());
            assertThrows(IllegalArgumentException.class, () -> service.renameGroup("absent", "x", "test"));
            assertThrows(IllegalArgumentException.class, () -> service.renameGroup("new", " ", "test"));
        }
    }

    @Test
    void aDeviceRestrictionSurvivesRestartAndRenameAndNeverWidensWhenDamaged() throws Exception {
        var devices = new DeviceRegistry(data, Clock.systemUTC());
        var issued = devices.create("tv", DeviceRegistry.Scope.PLAY, DeviceRegistry.Validity.WEEK, List.of("News"));
        devices.renameGroup("News", "新闻");
        var reloaded = new DeviceRegistry(data, Clock.systemUTC());
        var device = reloaded.verify(issued.ticket()).orElseThrow();
        assertTrue(device.allows("新闻"));
        assertFalse(device.allows("Movies"));
        assertTrue(reloaded.restrict(device.id(), List.of()));
        assertTrue(reloaded.verify(issued.ticket()).orElseThrow().allows("Movies"));
        assertFalse(reloaded.restrict("nobody", List.of()));

        reloaded.restrict(device.id(), List.of("News"));
        Path file = data.resolve("devices-restricted.txt");
        Files.writeString(file, Files.readString(file).replace("\tNews", ""));
        var damaged = new DeviceRegistry(data, Clock.systemUTC());
        assertTrue(damaged.damaged());
        assertTrue(damaged.verify(issued.ticket()).isEmpty());
        assertTrue(damaged.requirePairing());
    }
}
