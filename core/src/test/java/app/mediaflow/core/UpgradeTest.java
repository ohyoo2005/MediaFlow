package app.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Going to a newer version and back again loses nothing and never opens anything up. */
class UpgradeTest {

    @TempDir
    Path data;

    private final Clock clock = Clock.fixed(Instant.parse("2027-01-02T08:00:00Z"), ZoneOffset.UTC);

    private static ManagedConfig config(boolean follow, List<String> ignored) {
        return new ManagedConfig(3, List.of(),
                List.of(new IptvEngine.Source("s1", "https://lists.example/a.m3u", "", follow)),
                List.of(new ManagedConfig.Channel("新闻", "一台", List.of())), ignored);
    }

    private Path file(String name) {
        return data.resolve(name);
    }

    private ManagedConfigStore store() {
        return new ManagedConfigStore(file("managed.tsv"));
    }

    private DeviceRegistry registry() throws IOException {
        return new DeviceRegistry(data, clock);
    }

    @Test
    void mainFilesKeepTheOldLayout() throws IOException {
        store().save(config(true, List.of("旧台")));

        assertEquals(List.of("mediaflow-config\t1\t3", "source\ts1\thttps://lists.example/a.m3u\t",
                "channel\t新闻\t一台", "end"), Files.readAllLines(file("managed.tsv")));
        assertEquals(config(true, List.of("旧台")), store().load().config());
    }

    @Test
    void theInlineLayoutIsReadAndConvertedAtOnce() throws IOException {
        Files.writeString(file("managed.tsv"), "mediaflow-config\t1\t3\n"
                + "source\ts1\thttps://lists.example/a.m3u\t\ttrue\nchannel\t新闻\t一台\nignored\t旧台\nend\n");

        assertEquals(config(true, List.of("旧台")), store().load().config());
        assertFalse(Files.readString(file("managed.tsv")).contains("ignored"));
        assertEquals(config(true, List.of("旧台")), store().load().config());
    }

    @Test
    void whatAnOlderVersionChangedIsRespected() throws IOException {
        store().save(config(true, List.of()));
        Files.writeString(file("managed.tsv"), "mediaflow-config\t1\t4\n"
                + "source\ts1\thttps://lists.example/other.m3u\t\nend\n");

        assertFalse(store().load().config().sources().getFirst().follow());
    }

    @Test
    void theInlineVersionSavingAfterARollbackErasesNothing() throws IOException {
        store().save(config(true, List.of("旧台")));
        Files.writeString(file("managed.tsv"), "mediaflow-config\t1\t4\n"
                + "source\ts1\thttps://lists.example/a.m3u\t\tfalse\nchannel\t新闻\t一台\nend\n");

        var loaded = store().load().config();
        assertTrue(loaded.sources().getFirst().follow());
        assertEquals(List.of("旧台"), loaded.ignored());
    }

    @Test
    void aDamagedSideFileComesBackFromItsBackup() throws IOException {
        store().save(config(true, List.of("旧台")));
        store().save(config(true, List.of("旧台")));
        Files.writeString(file("managed-extra.tsv"), "garbage");

        var loaded = store().load();
        assertAll(
                () -> assertEquals(ManagedConfigStore.Status.RESTORED, loaded.status()),
                () -> assertEquals(config(true, List.of("旧台")), loaded.config()),
                () -> assertTrue(Files.exists(file("managed-extra.tsv.damaged"))));
    }

    @Test
    void restrictedDevicesStayOutOfTheFileOlderVersionsRead() throws IOException {
        var registry = registry();
        var open = registry.create("客厅", DeviceRegistry.Scope.PLAY, DeviceRegistry.Validity.YEAR);
        var limited = registry.create("儿童房", DeviceRegistry.Scope.PLAY, DeviceRegistry.Validity.YEAR,
                List.of("少儿"));

        String old = Files.readString(file("devices.txt"));
        assertAll(
                () -> assertTrue(old.contains(open.device().id())),
                () -> assertFalse(old.contains(limited.device().id())),
                () -> assertEquals(List.of("少儿"),
                        registry().verify(limited.ticket()).orElseThrow().groups()));

        assertTrue(registry.restrict(limited.device().id(), List.of()));
        assertTrue(Files.readString(file("devices.txt")).contains(limited.device().id()));
        assertTrue(registry().verify(limited.ticket()).orElseThrow().groups().isEmpty());
    }

    @Test
    void anInterruptedRestrictionStaysRestricted() throws IOException {
        var issued = registry().create("儿童房", DeviceRegistry.Scope.PLAY, DeviceRegistry.Validity.YEAR);
        String before = Files.readString(file("devices.txt"));
        registry().restrict(issued.device().id(), List.of("少儿"));
        Files.writeString(file("devices.txt"), before);

        assertEquals(List.of("少儿"), registry().verify(issued.ticket()).orElseThrow().groups());
    }

    @Test
    void theInlineDeviceLayoutIsConverted() throws IOException {
        var issued = registry().create("儿童房", DeviceRegistry.Scope.PLAY, DeviceRegistry.Validity.YEAR,
                List.of("少儿"));
        Files.writeString(file("devices.txt"),
                Files.readString(file("devices.txt")) + Files.readString(file("devices-restricted.txt")));
        Files.delete(file("devices-restricted.txt"));

        var registry = registry();
        assertAll(
                () -> assertFalse(registry.damaged()),
                () -> assertEquals(List.of("少儿"), registry.verify(issued.ticket()).orElseThrow().groups()),
                () -> assertFalse(Files.readString(file("devices.txt")).contains(issued.device().id())));
    }

    @Test
    void aDamagedRestrictedFileClosesAnonymousAccess() throws IOException {
        registry().create("儿童房", DeviceRegistry.Scope.PLAY, DeviceRegistry.Validity.YEAR, List.of("少儿"));
        Files.writeString(file("devices-restricted.txt"), "garbage\n");

        var registry = registry();
        assertAll(
                () -> assertTrue(registry.damaged()),
                () -> assertTrue(registry.requirePairing()),
                () -> assertTrue(Files.exists(file("devices-restricted.txt.damaged"))));
    }

    @Test
    void aNewBuildCopiesTheDataFirst() throws IOException {
        assertNull(UpgradeSnapshot.take(data, "1", clock), "nothing to keep on a new installation");
        Files.writeString(file("managed.tsv"), "one");
        Files.createDirectories(file("imports"));
        Files.writeString(file("imports/a.m3u"), "list");
        Files.createDirectories(file("source-cache"));
        Files.writeString(file("source-cache/x"), "cache");
        Files.writeString(file("mediaflow.log"), "log");

        assertNull(UpgradeSnapshot.take(data, "1", clock), "the same build again");
        Path kept = UpgradeSnapshot.take(data, "2", clock);

        assertNotNull(kept);
        assertAll(
                () -> assertEquals("one", Files.readString(kept.resolve("managed.tsv"))),
                () -> assertEquals("list", Files.readString(kept.resolve("imports/a.m3u"))),
                () -> assertFalse(Files.exists(kept.resolve("source-cache"))),
                () -> assertFalse(Files.exists(kept.resolve("mediaflow.log"))),
                () -> assertTrue(UpgradeSnapshot.recorded(data, "2")));
    }

    @Test
    void onlyTheLastFewCopiesAreKept() throws IOException {
        Files.writeString(file("managed.tsv"), "one");
        for (int build = 0; build < 6; build++) {
            UpgradeSnapshot.take(data, "b" + build,
                    Clock.fixed(clock.instant().plusSeconds(build), ZoneOffset.UTC));
        }

        try (var copies = Files.list(file(UpgradeSnapshot.DIRECTORY))) {
            assertEquals(3, copies.count());
        }
    }

    @Test
    void aCopyThatFailsIsTriedAgain() throws IOException {
        Files.writeString(file("managed.tsv"), "one");
        Files.writeString(file(UpgradeSnapshot.DIRECTORY), "in the way");

        assertThrows(IOException.class, () -> UpgradeSnapshot.take(data, "2", clock));
        assertFalse(UpgradeSnapshot.recorded(data, "2"));
    }
}
