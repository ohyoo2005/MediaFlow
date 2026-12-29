package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunStoreTest {

    @TempDir Path dir;

    private RunStore open(Path file) {
        return new RunStore(file, Clock.systemUTC());
    }

    @Test
    void recordsRunsNewestFirstAndKeepsTheLast200() {
        var store = open(dir.resolve("h.db"));
        for (int i = 0; i < 205; i++) {
            store.finish(store.start("manual"), RunStore.Status.SUCCESS, 2, 1, "it's ok");
        }
        var runs = store.recent(500);
        assertEquals(200, runs.size());
        assertTrue(runs.get(0).id() > runs.get(1).id());
        assertEquals("it's ok", runs.get(0).detail());
        assertEquals(runs.get(0), store.find(runs.get(0).id()).orElseThrow());
        assertTrue(store.find(999_999).isEmpty());
    }

    @Test
    void f4_quarantinesACorruptDatabase() throws Exception {
        Path file = dir.resolve("h.db");
        Files.writeString(file, "this is not a database ".repeat(200));
        var store = open(file);
        assertTrue(store.available());
        assertTrue(store.start("manual") > 0);
        try (var files = Files.list(dir)) {
            assertTrue(files.anyMatch(f -> f.getFileName().toString().startsWith("h.db.corrupt-")));
        }
    }

    @Test
    void f5_leavesANewerSchemaUntouched() throws Exception {
        Path file = dir.resolve("h.db");
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file); var s = c.createStatement()) {
            s.execute("PRAGMA user_version = 99");
        }
        byte[] before = Files.readAllBytes(file);
        var store = open(file);
        assertFalse(store.available());
        assertEquals(0, store.start("manual"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void f6_unusableLocationDegradesWithoutThrowing() throws Exception {
        Path blocker = Files.writeString(dir.resolve("file"), "x");
        var store = open(blocker.resolve("h.db"));
        assertFalse(store.available());
        assertEquals(0, store.start("manual"));
        store.finish(0, RunStore.Status.SUCCESS, 0, 0, "");
        assertTrue(store.recent(10).isEmpty());
    }

    @Test
    void f7_marksRunsLeftOpenByACrash() {
        long id = open(dir.resolve("h.db")).start("schedule");
        assertEquals(RunStore.Status.INTERRUPTED,
                open(dir.resolve("h.db")).find(id).orElseThrow().status());
    }
}
