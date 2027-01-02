package app.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.mediaflow.core.DeviceRegistry.Scope;
import app.mediaflow.core.DeviceRegistry.Validity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AccessTest {

    private static final class Ticking extends Clock {
        private Instant now = Instant.parse("2027-01-01T00:00:00Z");

        void pass(Duration d) {
            now = now.plus(d);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TempDir
    Path data;

    private final Ticking clock = new Ticking();

    private DeviceRegistry open() throws IOException {
        return new DeviceRegistry(data, clock);
    }

    @Test
    void aTicketWorksUntilItExpiresAndSurvivesARestart() throws IOException {
        var issued = open().create("客厅电视", Scope.PLAY, Validity.WEEK);
        var again = open();
        assertEquals("客厅电视", again.verify(issued.ticket()).orElseThrow().name());
        clock.pass(Duration.ofDays(8));
        assertTrue(again.verify(issued.ticket()).isEmpty());
        assertFalse(Files.readString(data.resolve("devices.txt")).contains(issued.ticket()));
    }

    @Test
    void aLongTermDeviceStaysWhileItIsUsedAndLapsesWhenIdle() throws IOException {
        var registry = open();
        var ticket = registry.create("phone", Scope.PLAY, Validity.ONGOING).ticket();
        for (int i = 0; i < 4; i++) {
            clock.pass(Duration.ofDays(80));
            assertTrue(registry.verify(ticket).isPresent());
        }
        clock.pass(Duration.ofDays(91));
        assertTrue(registry.verify(ticket).isEmpty());
    }

    @Test
    void forgedResetAndRevokedTicketsAreRefused() throws IOException {
        var registry = open();
        var issued = registry.create("pad", Scope.PLAY, Validity.YEAR);
        String ticket = issued.ticket();
        String id = issued.device().id();
        char last = ticket.charAt(ticket.length() - 1);
        for (String forged : new String[] {null, "", "x", id, id + ".", ticket.substring(0, ticket.length() - 1)
                + (last == 'A' ? 'B' : 'A'), "ffffffffffffffff" + ticket.substring(ticket.indexOf('.'))}) {
            assertTrue(registry.verify(forged).isEmpty(), String.valueOf(forged));
        }
        var fresh = registry.reset(id).orElseThrow();
        assertNotEquals(ticket, fresh.ticket());
        assertTrue(registry.verify(ticket).isEmpty());
        assertTrue(registry.revoke(id));
        assertTrue(registry.verify(fresh.ticket()).isEmpty());
        assertFalse(registry.revoke(id));
    }

    @Test
    void namesAreCleanedAndTheNumberOfDevicesIsBounded() throws IOException {
        var registry = open();
        assertEquals("a b", registry.create(" a\tb ", Scope.PLAY, Validity.DAY).device().name());
        assertThrows(IllegalArgumentException.class, () -> registry.create("  ", Scope.PLAY, Validity.DAY));
        assertThrows(IllegalArgumentException.class, () -> registry.create("x".repeat(41), Scope.PLAY, Validity.DAY));
        for (int i = 1; i < DeviceRegistry.LIMIT; i++) registry.create("d" + i, Scope.PLAY, Validity.YEAR);
        assertThrows(IllegalArgumentException.class, () -> registry.create("one more", Scope.PLAY, Validity.YEAR));
        clock.pass(Duration.ofDays(2)); // the one-day guest makes room
        registry.create("one more", Scope.PLAY, Validity.YEAR);
    }

    @Test
    void lockingOutEveryoneIsRefused() throws IOException {
        var registry = open();
        assertThrows(IllegalArgumentException.class, () -> registry.setRequirePairing(true));
        registry.create("m", Scope.MONITOR, Validity.YEAR);
        assertThrows(IllegalArgumentException.class, () -> registry.setRequirePairing(true));
        registry.create("tv", Scope.PLAY, Validity.YEAR);
        registry.setRequirePairing(true);
        assertTrue(open().requirePairing());
    }

    @Test
    void aDamagedFileClosesTheDoorAndIsKept() throws IOException {
        var ticket = open().create("tv", Scope.PLAY, Validity.YEAR).ticket();
        Files.writeString(data.resolve("devices.txt"), "garbage\n" + Files.readString(data.resolve("devices.txt")));
        var registry = open();
        assertTrue(registry.damaged());
        assertTrue(registry.requirePairing());
        assertTrue(registry.verify(ticket).isPresent());
        assertTrue(Files.exists(data.resolve("devices.txt.damaged")));
    }

    @Test
    void aLostKeyInvalidatesEveryLink() throws IOException {
        var ticket = open().create("tv", Scope.PLAY, Validity.YEAR).ticket();
        Files.writeString(data.resolve("device.key"), "short");
        var registry = open();
        assertTrue(registry.damaged());
        assertTrue(registry.verify(ticket).isEmpty());
    }

    @Test
    void aFailedSaveChangesNothing() throws IOException {
        var registry = open();
        var issued = registry.create("tv", Scope.PLAY, Validity.YEAR);
        Files.createDirectory(data.resolve("devices.txt.tmp"));
        Files.createDirectory(data.resolve("devices.txt.tmp").resolve("keep"));
        assertThrows(IOException.class, () -> registry.revoke(issued.device().id()));
        assertThrows(IOException.class, () -> registry.create("pad", Scope.PLAY, Validity.YEAR));
        assertTrue(registry.verify(issued.ticket()).isPresent());
        assertEquals(1, registry.list().size());
    }

    @Test
    void aPairingCodeWorksOnceAndNotForLong() {
        var codes = new PairingCodes(clock);
        var offer = codes.offer("tv", Scope.PLAY, Validity.YEAR);
        assertTrue(offer.code().matches("\\d{6}"));
        assertEquals("tv", codes.redeem(offer.code()).orElseThrow().name());
        assertTrue(codes.redeem(offer.code()).isEmpty());
        var late = codes.offer("tv", Scope.PLAY, Validity.YEAR);
        clock.pass(Duration.ofMinutes(11));
        assertTrue(codes.redeem(late.code()).isEmpty());
        assertTrue(codes.redeem(null).isEmpty());
    }

    @Test
    void guessingBurnsAllPendingCodesAndTheyDoNotPileUp() {
        var codes = new PairingCodes(clock);
        // old mistakes do not count against a new code, and one address cannot reach the limit in time
        for (int i = 0; i < 99; i++) codes.redeem("wrong");
        var kept = codes.offer("tv", Scope.PLAY, Validity.YEAR);
        for (int i = 0; i < 50; i++) codes.redeem("wrong");
        assertTrue(codes.redeem(kept.code()).isPresent());
        var offer = codes.offer("tv", Scope.PLAY, Validity.YEAR);
        for (int i = 0; i < 100; i++) codes.redeem("wrong");
        assertTrue(codes.redeem(offer.code()).isEmpty());
        var first = codes.offer("a", Scope.PLAY, Validity.DAY);
        for (int i = 0; i < 5; i++) codes.offer("b", Scope.PLAY, Validity.DAY);
        assertTrue(codes.redeem(first.code()).isEmpty());
    }

    @Test
    void requestsBeyondTheRateAreAskedToWait() {
        var limiter = new RateLimiter(clock);
        for (int i = 0; i < 5; i++) assertEquals(0, limiter.acquire("a", 5));
        long wait = limiter.acquire("a", 5);
        assertTrue(wait >= 1 && wait <= 60);
        assertEquals(0, limiter.acquire("b", 5));
        clock.pass(Duration.ofSeconds(wait));
        assertEquals(0, limiter.acquire("a", 5));
        for (int i = 0; i < 5000; i++) limiter.acquire("k" + i, 5);
    }

    @Test
    void whoMayReachTheStreams() {
        // path kind, linked device, static token configured / matching, private, loopback, pairing required
        assertEquals(0, MediaAccess.decide(true, false, false, false, true, false, false));
        assertEquals(403, MediaAccess.decide(true, false, false, false, false, false, false));
        assertEquals(401, MediaAccess.decide(true, false, true, false, true, false, false));
        assertEquals(0, MediaAccess.decide(true, false, true, true, false, false, false));
        assertEquals(401, MediaAccess.decide(true, false, false, false, true, false, true));
        assertEquals(401, MediaAccess.decide(true, false, true, false, true, false, true));
        assertEquals(0, MediaAccess.decide(true, false, false, false, true, true, true));
        assertEquals(0, MediaAccess.decide(true, true, true, false, false, false, true));
        // stream addresses carry their own key, which the static token does not have to repeat
        assertEquals(0, MediaAccess.decide(false, false, true, false, false, false, false));
        assertEquals(403, MediaAccess.decide(false, false, false, false, false, false, false));
        assertEquals(401, MediaAccess.decide(false, false, false, false, true, false, true));
        // closing anonymous access never opens what the token already closed, and token holders keep playing
        assertEquals(401, MediaAccess.decide(true, false, true, false, true, true, true));
        assertEquals(0, MediaAccess.decide(true, false, true, true, false, false, true));
        assertEquals(0, MediaAccess.decide(false, false, true, false, false, false, true));
    }

    @Test
    void ticketsNeverReachTheLog() throws IOException {
        String ticket = open().create("tv", Scope.PLAY, Validity.YEAR).ticket();
        String line = LogCipher.redact("GET /sub/" + ticket + "/playlist.m3u failed");
        assertFalse(line.contains(ticket), line);
    }

    @Test
    void theOwnerIsToldWhatNeedsAttention() {
        var today = LocalDate.parse("2027-01-01");
        var now = clock.instant();
        var quiet = new Advisor.Facts(today, now, 1, List.of(today.plusDays(400)), false, 10, now,
                Duration.ofHours(6), List.of(), 10L << 30, true, "OK", List.of(), false, null);
        assertEquals(List.of(), Advisor.review(quiet));
        var bad = new Advisor.Facts(today, now, 1, List.of(today.plusDays(3), today.minusDays(1)), true, 0,
                now.minus(Duration.ofDays(2)), Duration.ofHours(6), List.of("s1"), 1L << 20, false, "EXPIRED",
                List.of("客厅电视"), true, "192.168.1.5");
        assertEquals(List.of("password", "streams", "stale", "grant-expired", "grant-expiring", "sources", "disk",
                "ffmpeg", "certificate", "device-expiring", "devices-damaged", "address"),
                Advisor.review(bad).stream().map(Advisor.Notice::code).toList());
        var empty = new Advisor.Facts(today, now, 0, List.of(), false, 0, null, Duration.ofHours(6),
                List.of(), 10L << 30, true, null, List.of(), false, null);
        assertEquals(List.of("setup"), Advisor.review(empty).stream().map(Advisor.Notice::code).toList());
    }

    @Test
    void aChangedLanAddressIsRememberedForAWeek() throws IOException {
        var memory = new AddressMemory(data.resolve("addresses.txt"), clock);
        assertTrue(memory.observe(List.of("192.168.1.5")).isEmpty());
        assertTrue(memory.observe(List.of()).isEmpty()); // offline is not a change
        assertEquals("192.168.1.5", memory.observe(List.of("192.168.1.9")).orElseThrow());
        var restarted = new AddressMemory(data.resolve("addresses.txt"), clock);
        assertEquals("192.168.1.5", restarted.observe(List.of("192.168.1.9")).orElseThrow());
        clock.pass(Duration.ofDays(8));
        assertTrue(restarted.observe(List.of("192.168.1.9")).isEmpty());
    }
}
