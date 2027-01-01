package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdminTest {

    @TempDir Path dir;

    private static final AuthorizationPolicy.Grant GRANT =
            new AuthorizationPolicy.Grant("ui", "127.0.0.1", "/", "mine", LocalDate.of(2999, 1, 1), true);

    private static ManagedConfig config(long revision, List<AuthorizationPolicy.Grant> grants,
                                        List<IptvEngine.Source> sources, List<ManagedConfig.Channel> channels) {
        return new ManagedConfig(revision, grants, sources, channels);
    }

    private static ManagedConfig.Channel channel(String name) {
        return new ManagedConfig.Channel("g", name, List.of("alias of " + name));
    }

    private static IptvEngine.Source source(String location) {
        return new IptvEngine.Source("s", location, "ua");
    }

    private static final class Mutable extends Clock {
        Instant now = Instant.parse("2026-12-29T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    /** A running service with nothing in the configuration file. */
    private final class Service {
        final AuthorizationPolicy policy = new AuthorizationPolicy(List.of(), List.of(), Clock.systemUTC());
        final ChannelCatalog catalog = new ChannelCatalog(Map.of(), Map.of());
        final SafeFetcher fetcher = new SafeFetcher(policy);
        final AuditLog audit;
        final ConfigService config;
        final IptvEngine engine;

        Service(Path data, ConfigService.Base base, Path auditFile) throws IOException {
            audit = new AuditLog(auditFile, Clock.systemUTC(), new LogCipher(auditFile.resolveSibling("log.key")));
            config = new ConfigService(base, new ManagedConfigStore(data.resolve("managed.tsv")), audit,
                    policy, catalog);
            engine = new IptvEngine(policy, fetcher, new Prober(fetcher, java.time.Duration.ofSeconds(5), "true"),
                    catalog, List.of(), new IptvEngine.Settings(5, 2, 2, 1, data), Clock.systemUTC());
            config.attach(engine, () -> {});
        }

        Service(Path data) throws IOException {
            this(data, new ConfigService.Base(List.of(), Map.of(), Map.of(), List.of()), data.resolve("audit.log"));
        }
    }

    @Test
    void a2_sourcesMustBeWebAddresses() {
        for (String location : List.of("/etc/passwd", "file:///etc/passwd", "config/list.txt", "ftp://h/x")) {
            var bad = config(0, List.of(), List.of(source(location)), List.of());
            assertThrows(IllegalArgumentException.class, bad::validate, location);
        }
        config(0, List.of(), List.of(source("https://example.org/list")), List.of()).validate();
    }

    @Test
    void a9_rejectsOversizedDuplicateAndControlCharacterEntries() {
        var tooLong = config(0, List.of(), List.of(), List.of(channel("x".repeat(129))));
        var newline = config(0, List.of(), List.of(), List.of(channel("a\nb")));
        var twice = config(0, List.of(), List.of(), List.of(channel("Door"), channel("door ")));
        var regex = config(0, List.of(), List.of(),
                List.of(new ManagedConfig.Channel("g", "A", List.of("re:(a+)+$"))));
        var sameId = config(0, List.of(GRANT, GRANT), List.of(), List.of());
        for (var bad : List.of(tooLong, newline, twice, regex, sameId)) {
            assertThrows(IllegalArgumentException.class, bad::validate);
        }
    }

    @Test
    void a5_damagedFileIsSetAsideAndGrantsNothing() throws Exception {
        Path file = dir.resolve("managed.tsv");
        var store = new ManagedConfigStore(file);
        var saved = config(3, List.of(GRANT), List.of(source("http://h/l")), List.of(channel("Door")));
        store.save(saved);
        assertEquals(saved, store.load().config());
        var lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Files.write(file, lines.subList(0, lines.size() - 1)); // truncated
        var loaded = store.load();
        assertEquals(ManagedConfigStore.Status.DAMAGED, loaded.status());
        assertTrue(loaded.config().grants().isEmpty());
        assertTrue(Files.exists(dir.resolve("managed.tsv.damaged")));
    }

    @Test
    void a6_a7_changesApplyAtOnceAndSurviveARestart() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            var data = dir.resolve("data");
            var first = new Service(data);
            var saved = first.config.update(config(0, List.of(GRANT), List.of(source(origin.url("/list"))),
                    List.of(channel("Demo"))), "test");
            assertEquals(1, saved.revision());
            assertEquals(1, first.engine.refresh().published());

            var restarted = new Service(data);
            assertEquals(1, restarted.engine.streams().size());

            restarted.config.update(config(1, List.of(GRANT), saved.sources(), List.of()), "test");
            assertTrue(restarted.engine.streams().isEmpty(), "removed channel");
            restarted.config.update(config(2, List.of(), saved.sources(), saved.channels()), "test");
            assertTrue(restarted.engine.streams().isEmpty(), "revoked grant");
            assertEquals(3, restarted.audit.recent(10).size());
        }
    }

    @Test
    void a3_staleRevisionDoesNotOverwrite() throws Exception {
        var service = new Service(dir);
        service.config.update(config(0, List.of(GRANT), List.of(), List.of()), "a");
        assertThrows(ConfigService.Stale.class,
                () -> service.config.update(config(0, List.of(), List.of(), List.of()), "b"));
        assertEquals(1, service.config.current().grants().size());
    }

    @Test
    void a4_nothingChangesWhenTheAuditCannotBeWritten() throws Exception {
        Path blocked = Files.createDirectory(dir.resolve("audit-is-a-directory"));
        var service = new Service(dir, new ConfigService.Base(List.of(), Map.of(), Map.of(), List.of()), blocked);
        assertThrows(IOException.class,
                () -> service.config.update(config(0, List.of(GRANT), List.of(), List.of()), "a"));
        assertTrue(service.config.current().grants().isEmpty());
        assertFalse(service.policy.check("http://127.0.0.1/x").allowed());
    }

    @Test
    void a9_managedEntriesCannotOverrideTheConfigurationFile() throws Exception {
        var base = new ConfigService.Base(List.of(GRANT), Map.of("g", List.of("Door")), Map.of(), List.of());
        var service = new Service(dir, base, dir.resolve("audit.log"));
        assertThrows(IllegalArgumentException.class,
                () -> service.config.update(config(0, List.of(GRANT), List.of(), List.of()), "a"));
        assertThrows(IllegalArgumentException.class,
                () -> service.config.update(config(0, List.of(), List.of(), List.of(channel("door"))), "a"));
        assertTrue(service.policy.check("http://127.0.0.1/x").allowed());
    }

    @Test
    void auditIsNewestFirstWithoutLineInjection() throws Exception {
        var audit = new AuditLog(dir.resolve("audit.log"), Clock.systemUTC(), new LogCipher(dir.resolve("log.key")));
        audit.record("a", "first", "x");
        audit.record("b", "second", "y\nfake\tline");
        var records = audit.recent(5);
        assertEquals(List.of("second", "first"), records.stream().map(AuditLog.Change::action).toList());
    }

    @Test
    void a8_blocksAfterTenFailuresForOneMinute() {
        var clock = new Mutable();
        var throttle = new AuthThrottle(clock);
        for (int i = 0; i < 9; i++) throttle.failed("x");
        assertFalse(throttle.blocked("x"));
        throttle.failed("x");
        assertTrue(throttle.blocked("x"));
        assertFalse(throttle.blocked("y"));
        clock.now = clock.now.plusSeconds(61);
        assertFalse(throttle.blocked("x"));
    }
}
