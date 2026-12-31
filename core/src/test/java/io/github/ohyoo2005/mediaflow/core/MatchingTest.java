package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MatchingTest {

    @TempDir Path dir;

    @Test
    void readsTemplateInOrder() throws Exception {
        var file = Files.writeString(dir.resolve("t.txt"), "\uFEFF# mine\nLoose\n\nHome,#genre#\nDoor\nYard\n");
        var groups = ChannelFiles.template(file);
        assertEquals(List.of("其他", "Home"), List.copyOf(groups.keySet()));
        assertEquals(List.of("Door", "Yard"), groups.get("Home"));
    }

    @Test
    void matchesRegexAliasesAfterExactNames() throws Exception {
        var file = Files.writeString(dir.resolve("a.txt"), "Cam 1,front,re:(?i)^cam.*\nCam 2,cam-back\n");
        var catalog = new ChannelCatalog(Map.of("g", List.of("Cam 1", "Cam 2")), ChannelFiles.aliases(file));
        assertEquals("Cam 1", catalog.match("CAMERA hd").orElseThrow().name());
        assertEquals("Cam 2", catalog.match("cam back").orElseThrow().name()); // exact beats regex
        assertEquals("Cam 1", catalog.match("front").orElseThrow().name());
        assertTrue(catalog.match("cam" + "x".repeat(200)).isEmpty());
    }

    @Test
    void j5_invalidRegexIsNamed() {
        var failure = assertThrows(IllegalArgumentException.class,
                () -> new ChannelCatalog(Map.of("g", List.of("A")), Map.of("A", List.of("re:(["))));
        assertTrue(failure.getMessage().contains("(["), failure.getMessage());
    }

    @Test
    @SuppressWarnings({"try", "PMD.UnusedLocalVariable"}) // the lock only has to be held
    void j1_dataDirectoryCannotBeShared() throws Exception {
        try (var first = DataDirectoryLock.acquire(dir)) {
            var failure = assertThrows(IllegalStateException.class, () -> DataDirectoryLock.acquire(dir));
            assertTrue(failure.getMessage().contains("already in use"), failure.getMessage());
        }
        DataDirectoryLock.acquire(dir).close();
    }

    @Test
    void j6_placeholderLoopIsNotPublished() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.pages.put("/loop.m3u8", "#EXTM3U\n#EXTINF:10,\n/a.ts\n#EXT-X-ENDLIST\n".getBytes());
            origin.pages.put("/live.m3u8", "#EXTM3U\n#EXTINF:10,\n/a.ts\n".getBytes());
            origin.list("/one", "/loop.m3u8", "/live.m3u8");
            var engine = origin.engine(dir, "/one");
            assertEquals(1, engine.refresh().rejected().get("placeholder_loop"));
            assertTrue(engine.streams().getFirst().url().endsWith("/live.m3u8"));
            assertEquals(1, engine.streams().size());
        }
    }
}
