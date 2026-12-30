package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProgressiveTest {

    @TempDir Path dir;

    private static List<String> names(IptvEngine engine) {
        return engine.streams().stream().map(IptvEngine.Stream::name).toList();
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(50);
        assertTrue(condition.getAsBoolean());
    }

    @Test
    void p1_p2_finishedChannelsArePlayableEarlyAndCancellingRestores() throws Exception {
        try (var origin = new TestOrigin()) {
            var engine = origin.channels(dir, "Fast", "Slow");
            origin.slow.add("/Slow.ts");
            var refresh = new Thread(() -> {
                try {
                    engine.refresh();
                } catch (Exception expected) {
                    // interrupted below
                }
            });
            refresh.start();
            waitFor(() -> names(engine).contains("Fast"));
            assertTrue(refresh.isAlive(), "published before the refresh ended");
            refresh.interrupt();
            refresh.join(10_000);
            assertEquals(List.of(), names(engine), "a cancelled refresh leaves no trace");
        }
    }

    @Test
    void channelsWithoutAnyStreamAreListed() throws Exception {
        try (var origin = new TestOrigin()) {
            var engine = origin.channels(dir, "Here", "Gone");
            origin.pages.remove("/Gone.ts");
            engine.refresh();
            assertEquals(List.of("Gone"), engine.missing().stream().map(ChannelCatalog.Channel::name).toList());
        }
    }

    @Test
    void h1_sourceFailuresAreCountedKeptAndCleared() throws Exception {
        try (var origin = new TestOrigin()) {
            var engine = origin.engine(dir, "/list");
            engine.refresh();
            engine.refresh();
            var status = engine.sourceStatus().getFirst();
            assertEquals(2, status.failures());
            assertNull(status.lastSuccess());
            assertNotNull(status.lastError());

            engine = origin.engine(dir, "/list");
            assertEquals(2, engine.sourceStatus().getFirst().failures(), "survives a restart");
            origin.list("/list", "/a.ts");
            engine.refresh();
            status = engine.sourceStatus().getFirst();
            assertEquals(0, status.failures());
            assertNotNull(status.lastSuccess());
            assertNull(status.lastError());
        }
    }
}
