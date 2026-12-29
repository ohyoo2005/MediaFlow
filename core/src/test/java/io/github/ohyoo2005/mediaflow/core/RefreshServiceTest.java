package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RefreshServiceTest {

    @TempDir Path dir;

    private final LinkedBlockingQueue<RefreshService.Outcome> outcomes = new LinkedBlockingQueue<>();

    private RefreshService.Outcome await() throws InterruptedException {
        var outcome = outcomes.poll(15, TimeUnit.SECONDS);
        assertTrue(outcome != null, "refresh did not finish");
        return outcome;
    }

    private RunStore store() {
        return new RunStore(dir.resolve("h.db"), Clock.systemUTC());
    }

    @Test
    void f8_f9_rejectsOverlapAndCancelsWithoutTouchingTheList() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            var engine = origin.engine(dir, "/list");
            var store = store();
            try (var service = new RefreshService(engine, store, Duration.ofMinutes(1), outcomes::add)) {
                service.start("manual");
                assertEquals(RunStore.Status.SUCCESS, await().status());
                var before = engine.streams();

                origin.stall = true;
                long id = service.start("manual").orElseThrow();
                assertTrue(service.start("manual").isEmpty());
                assertTrue(service.cancel());
                assertEquals(RunStore.Status.CANCELLED, await().status());
                assertEquals(before, engine.streams());
                assertEquals(RunStore.Status.CANCELLED, store.find(id).orElseThrow().status());
                assertFalse(service.cancel());

                origin.stall = false;
                assertTrue(service.start("manual").isPresent(), "must be usable right after cancel");
                assertEquals(RunStore.Status.SUCCESS, await().status());
            }
        }
    }

    @Test
    void f10_abortsARefreshThatExceedsItsDeadline() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.stall = true;
            var store = store();
            try (var service = new RefreshService(origin.engine(dir, "/list"), store,
                    Duration.ofMillis(300), outcomes::add)) {
                long id = service.start("schedule").orElseThrow();
                assertEquals(RunStore.Status.FAILED, await().status());
                assertEquals("timeout", store.find(id).orElseThrow().detail());
            }
        }
    }

    @Test
    void f6_refreshStillWorksWithoutHistory() throws Exception {
        Path blocker = Files.writeString(dir.resolve("file"), "x");
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            var engine = origin.engine(dir.resolve("data"), "/list");
            try (var service = new RefreshService(engine, new RunStore(blocker.resolve("h.db"), Clock.systemUTC()),
                    Duration.ofMinutes(1), outcomes::add)) {
                assertEquals(0, service.start("manual").orElseThrow());
                assertEquals(RunStore.Status.SUCCESS, await().status());
                assertEquals(1, engine.streams().size());
            }
        }
    }

    @Test
    void aListenerThatThrowsDoesNotWedgeTheService() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            try (var service = new RefreshService(origin.engine(dir, "/list"), store(), Duration.ofMinutes(1), o -> {
                outcomes.add(o);
                throw new IllegalStateException("boom");
            })) {
                service.start("manual");
                await();
                Thread.sleep(100);
                assertTrue(service.start("manual").isPresent());
                await();
            }
        }
    }
}
