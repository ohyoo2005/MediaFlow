package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataSafetyTest {

    @TempDir Path dir;

    private static ManagedConfig config(long revision, String channel) {
        return new ManagedConfig(revision, List.of(), List.of(),
                List.of(new ManagedConfig.Channel("g", channel, List.of())));
    }

    private static String channel(ManagedConfigStore.Loaded loaded) {
        return loaded.config().channels().getFirst().name();
    }

    @Test
    void b1_overwritingKeepsTheTenNewestPreviousVersions() throws IOException {
        Path file = dir.resolve("managed.tsv");
        var store = new ManagedConfigStore(file);
        for (int i = 1; i <= 14; i++) store.save(config(i, "c" + i));
        var backups = AtomicFiles.backups(file);
        assertEquals(10, backups.size());
        assertTrue(Files.readString(backups.getFirst()).contains("\tc13"));
        assertTrue(Files.readString(backups.getLast()).contains("\tc4"));
    }

    @Test
    void b2_aDamagedFileIsReplacedByTheNewestReadableBackup() throws IOException {
        Path file = dir.resolve("managed.tsv");
        var store = new ManagedConfigStore(file);
        store.save(config(1, "one"));
        store.save(config(2, "two"));
        store.save(config(3, "three"));
        Files.writeString(file, "garbage");
        Files.writeString(AtomicFiles.backups(file).getFirst(), "also garbage");

        var loaded = store.load();

        assertEquals(ManagedConfigStore.Status.RESTORED, loaded.status());
        assertEquals("one", channel(loaded));
        assertEquals("garbage", Files.readString(dir.resolve("managed.tsv.damaged")));
        assertEquals("one", channel(new ManagedConfigStore(file).load()), "the restored file is written back");
    }

    @Test
    void b3_nothingReadableMeansNothingIsGranted() throws IOException {
        Path file = dir.resolve("managed.tsv");
        Files.writeString(file, "garbage");
        var loaded = new ManagedConfigStore(file).load();
        assertEquals(ManagedConfigStore.Status.DAMAGED, loaded.status());
        assertTrue(loaded.config().grants().isEmpty());
        assertTrue(Files.exists(dir.resolve("managed.tsv.damaged")));
    }

    @Test
    void b2_settingsAreRestoredToo() throws IOException {
        Path file = dir.resolve("settings.properties");
        var store = new SettingsStore(file);
        var d = UserSettings.defaults();
        store.save(new UserSettings(7, "", false, "", "", d.challenge(), "", "", ""));
        store.save(new UserSettings(9, "", false, "", "", d.challenge(), "", "", ""));
        Files.writeString(file, "refreshHours=banana");
        assertEquals(7, store.load().refreshHours());
        assertTrue(store.damaged());
        for (Path backup : AtomicFiles.backups(file)) assertOwnerOnly(backup);
    }

    private static void assertOwnerOnly(Path file) throws IOException {
        if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) return;
        assertEquals("rw-------",
                java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    @Test
    void dataLivesInTheUsersDirectoryOfEachSystem() {
        var home = Path.of("/home/u");
        assertEquals(Path.of("C:/Users/u/AppData/Local").resolve("MediaFlow"),
                AppData.directory("Windows 11", Map.of("LOCALAPPDATA", "C:/Users/u/AppData/Local"), home));
        assertEquals(home.resolve("Library/Application Support/MediaFlow"),
                AppData.directory("Mac OS X", Map.of(), home));
        assertEquals(home.resolve(".local/share/mediaflow"), AppData.directory("Linux", Map.of(), home));
        assertEquals(Path.of("/x/mediaflow"), AppData.directory("Linux", Map.of("XDG_DATA_HOME", "/x"), home));
        // a relative XDG_DATA_HOME is invalid and ignored
        assertEquals(home.resolve(".local/share/mediaflow"),
                AppData.directory("Linux", Map.of("XDG_DATA_HOME", "rel"), home));
    }

    private Path legacy() throws IOException {
        Path old = Files.createDirectories(dir.resolve("old/data"));
        Files.writeString(old.resolve("admin-token"), "token");
        Files.writeString(old.resolve("managed.tsv"), "cfg");
        Files.createDirectories(old.resolve("acme"));
        Files.writeString(old.resolve("acme/privkey.pem"), "key");
        Files.writeString(old.resolve("instance.lock"), "");
        return old;
    }

    @Test
    void m1_dataFromBesideTheJarIsCopiedAndKept() throws IOException {
        Path old = legacy();
        Path now = dir.resolve("new/data");
        assertTrue(AppData.migrate(List.of(dir.resolve("absent"), old), now));
        assertEquals("key", Files.readString(now.resolve("acme/privkey.pem")));
        assertEquals("cfg", Files.readString(now.resolve("managed.tsv")));
        assertFalse(Files.exists(now.resolve("instance.lock")));
        assertTrue(Files.exists(old.resolve("managed.tsv")));
    }

    @Test
    void m2_existingDataIsNeverOverwritten() throws IOException {
        Path old = legacy();
        Path now = Files.createDirectories(dir.resolve("new/data"));
        Files.writeString(now.resolve("managed.tsv"), "mine");
        assertFalse(AppData.migrate(List.of(old), now));
        assertEquals("mine", Files.readString(now.resolve("managed.tsv")));
        assertFalse(Files.exists(now.resolve("admin-token")));
    }

    @Test
    void m3_anInterruptedCopyIsNotUsedAndIsRetried() throws IOException {
        Path old = legacy();
        Path now = dir.resolve("new/data");
        Path partial = Files.createDirectories(dir.resolve("new/data.migrating"));
        Files.writeString(partial.resolve("managed.tsv"), "half");
        assertTrue(AppData.migrate(List.of(old), now));
        assertEquals("cfg", Files.readString(now.resolve("managed.tsv")));
        assertFalse(Files.exists(partial));
    }

    @Test
    void m2_oldDataThatIsTheNewDirectoryIsLeftAlone() throws IOException {
        Path old = legacy();
        assertFalse(AppData.migrate(List.of(old), old));
        assertEquals("cfg", Files.readString(old.resolve("managed.tsv")));
    }

    @Test
    void m2_filesAlreadyInTheNewDirectoryAreNeverDeleted() throws IOException {
        Path old = legacy();
        Path now = Files.createDirectories(dir.resolve("new/data/logos")).getParent();
        Files.writeString(now.resolve("logos/mine.png"), "logo");
        Files.writeString(now.resolve("acme-notes.txt"), "note");
        assertTrue(AppData.migrate(List.of(old), now));
        assertEquals("cfg", Files.readString(now.resolve("managed.tsv")));
        assertEquals("logo", Files.readString(now.resolve("logos/mine.png")));
        assertEquals("note", Files.readString(now.resolve("acme-notes.txt")));
        assertEquals("logo", Files.readString(dir.resolve("new/data.previous-1/logos/mine.png")));
    }
}
