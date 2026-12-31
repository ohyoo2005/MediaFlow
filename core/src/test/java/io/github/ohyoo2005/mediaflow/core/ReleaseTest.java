package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReleaseTest {

    @TempDir Path dir;

    private static final class Mutable extends Clock {
        Instant now = Instant.parse("2026-12-31T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final Mutable clock = new Mutable();

    @Test
    void l1_aFailedLineMovesBehindTheOthersUntilItCoolsDown() {
        var health = new LineHealth(clock);
        var lines = List.of("a", "b");
        health.failed("a");
        assertEquals(List.of("b", "a"), health.order(lines, s -> s));
        clock.now = clock.now.plusSeconds(6);
        assertEquals(List.of("a", "b"), health.order(lines, s -> s));
        health.failed("a"); // the second pause is longer
        clock.now = clock.now.plusSeconds(6);
        assertEquals(List.of("b", "a"), health.order(lines, s -> s));
    }

    @Test
    void l3_whenEverythingFailedTheOneDueSoonestIsStillTried() {
        var health = new LineHealth(clock);
        health.failed("a");
        health.failed("a");
        health.failed("b");
        assertEquals(List.of("b", "a"), health.order(List.of("a", "b"), s -> s));
    }

    @Test
    void l2_aLivePlaylistThatStopsChangingIsStale() {
        var health = new LineHealth(clock);
        byte[] live = "#EXTM3U\n#EXTINF:2,\n1.ts\n".getBytes(StandardCharsets.UTF_8);
        assertFalse(health.stale("a", live));
        clock.now = clock.now.plusSeconds(31);
        assertTrue(health.stale("a", live));
        assertFalse(health.stale("a", "#EXTM3U\n#EXTINF:2,\n2.ts\n".getBytes(StandardCharsets.UTF_8)));
        byte[] ended = "#EXTM3U\n#EXTINF:2,\n1.ts\n#EXT-X-ENDLIST\n".getBytes(StandardCharsets.UTF_8);
        health.stale("b", ended);
        clock.now = clock.now.plusSeconds(60);
        assertFalse(health.stale("b", ended), "a finished recording never changes");
    }

    @Test
    void l2_aBreakBetweenViewingsIsNotAStaleLine() {
        var health = new LineHealth(clock);
        byte[] live = "#EXTM3U\n#EXTINF:2,\n1.ts\n".getBytes(StandardCharsets.UTF_8);
        health.stale("a", live);
        clock.now = clock.now.plusSeconds(3600);
        assertFalse(health.stale("a", live));
    }

    @Test
    void g1_logLinesAreUnreadableWithoutTheKeyAndTamperingIsNoticed() throws IOException {
        var cipher = new LogCipher(dir.resolve("log.key"));
        String sealed = cipher.seal("管理员修改了配置");
        assertFalse(sealed.contains("管理员"));
        assertNotEquals(sealed, cipher.seal("管理员修改了配置"));
        assertEquals(Optional.of("管理员修改了配置"), new LogCipher(dir.resolve("log.key")).open(sealed));
        assertEquals(Optional.empty(), new LogCipher(dir.resolve("other.key")).open(sealed));
        char last = sealed.charAt(sealed.length() - 5);
        String forged = sealed.substring(0, sealed.length() - 5) + (last == 'A' ? 'B' : 'A')
                + sealed.substring(sealed.length() - 4);
        assertEquals(Optional.empty(), cipher.open(forged));
        assertEquals(Optional.empty(), cipher.open("v1:!!"));
    }

    @Test
    void g2_aDamagedKeyIsKeptAsideAndReplaced() throws IOException {
        Files.writeString(dir.resolve("log.key"), "rubbish");
        var cipher = new LogCipher(dir.resolve("log.key"));
        assertEquals(Optional.of("x"), cipher.open(cipher.seal("x")));
        assertTrue(Files.exists(dir.resolve("log.key.damaged")));
    }

    @Test
    void g4_secretsNeverReachTheLog() throws IOException {
        String clean = LogCipher.redact("GET http://user:pw@h/x.m3u8?token=abc123&a=1 Authorization: Bearer s3cr3t "
                + "generated one: zzz /live?auth_key=9 ");
        for (String secret : List.of("pw@", "abc123", "s3cr3t", "auth_key=9")) {
            assertFalse(clean.contains(secret), clean);
        }
        assertTrue(clean.contains("a=1"));
    }

    @Test
    void g1_theAuditTrailIsEncryptedOnDisk() throws IOException {
        var audit = new AuditLog(dir.resolve("audit.log"), clock, new LogCipher(dir.resolve("log.key")));
        audit.record("10.0.0.2", "config.update", "revision 2");
        assertFalse(Files.readString(dir.resolve("audit.log")).contains("config.update"));
        assertEquals("config.update", audit.recent(5).getFirst().action());
    }

    @Test
    void g3_linesFromBeforeEncryptionAreReadButNotAfterIt() throws IOException {
        Files.writeString(dir.resolve("audit.log"), "2026-01-01T00:00:00Z\tme\told\tx\n");
        var audit = new AuditLog(dir.resolve("audit.log"), clock, new LogCipher(dir.resolve("log.key")));
        audit.record("me", "new", "y");
        Files.writeString(dir.resolve("audit.log"), "2026-01-02T00:00:00Z\tme\tforged\tz\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertEquals(List.of("new", "old"), audit.recent(9).stream().map(AuditLog.Record::action).toList());
    }

    @Test
    void z1_onlyThisMachineAndPrivateNetworksCountAsHome() throws IOException {
        for (String home : List.of("127.0.0.1", "::1", "10.1.2.3", "172.16.0.9", "192.168.1.5", "169.254.1.1",
                "fe80::1", "fd12::1")) {
            assertTrue(Networks.isPrivate(InetAddress.getByName(home)), home);
        }
        for (String away : List.of("8.8.8.8", "172.32.0.1", "2408:8000::1", "100.64.0.1", "0.0.0.0")) {
            assertFalse(Networks.isPrivate(InetAddress.getByName(away)), away);
        }
    }

    @Test
    void z2_aReplacedTokenIsStoredAndDifferent() throws IOException {
        String first = Desktop.adminToken(dir);
        String second = Desktop.replaceAdminToken(dir);
        assertNotEquals(first, second);
        assertEquals(Optional.of(second), Desktop.readToken(dir));
    }
}
