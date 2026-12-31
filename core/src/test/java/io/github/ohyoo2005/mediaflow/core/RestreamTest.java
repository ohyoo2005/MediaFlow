package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@DisabledOnOs(OS.WINDOWS)
class RestreamTest {

    @TempDir Path dir;

    private static final class Mutable extends Clock {
        Instant now = Instant.parse("2026-12-30T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void pass(int seconds) { now = now.plusSeconds(seconds); }
    }

    private final Mutable clock = new Mutable();
    private final SafeFetcher fetcher = new SafeFetcher(new AuthorizationPolicy(
            List.of(new AuthorizationPolicy.Grant("cam", "127.0.0.1", null, "own device", null, true)),
            List.of(), Clock.systemUTC()));

    /** A stand-in ffmpeg that records every start and its arguments. */
    private String ffmpeg(String body) throws IOException {
        Path file = dir.resolve("ffmpeg.sh");
        Files.writeString(file, "#!/bin/sh\necho \"$@\" >> " + dir.resolve("starts") + "\n" + body + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return file.toString();
    }

    private List<String> starts() throws IOException, InterruptedException {
        Thread.sleep(300); // the script writes its line asynchronously
        return Files.exists(dir.resolve("starts")) ? Files.readAllLines(dir.resolve("starts")) : List.of();
    }

    private Restreamer restreamer(String ffmpeg, Restreamer.Video video, int height) {
        return new Restreamer(fetcher, ffmpeg, dir.resolve("hls"), 2, clock,
                new Restreamer.Options(video, height, Duration.ofSeconds(20)));
    }

    @Test
    void httpStreamsAreReadThroughOurOwnRelayOnly() throws Exception {
        try (var restreamer = restreamer(ffmpeg("sleep 30"), Restreamer.Video.COPY, 0)) {
            String relay = "http://127.0.0.1:8080/relay/k";
            assertNotNull(restreamer.openRelay("k", "http://127.0.0.1:9/live.ts", relay));
            String command = starts().getFirst();
            assertTrue(command.contains("-protocol_whitelist http,tcp "), command);
            // a relayed playlist must never be followed: FFmpeg would fetch its addresses unauthorized
            assertTrue(command.contains("-format_whitelist mpegts,flv,matroska,webm,mov,mp4,aac,mp3,mpeg -i " + relay),
                    command);
            assertFalse(command.contains(":9/live.ts"), "ffmpeg never sees the upstream address");
            org.junit.jupiter.api.Assertions.assertThrows(SafeFetcher.Denied.class,
                    () -> restreamer.openRelay("x", "https://elsewhere.example/live.ts", relay));
            org.junit.jupiter.api.Assertions.assertThrows(SafeFetcher.Denied.class,
                    () -> restreamer.openRelay("y", "http://127.0.0.1:9/live.ts", "http://elsewhere.example/r"));
        }
    }

    @Test
    void s1_smoothPlaybackTranscodesSmallWhateverTheDefaultIs() throws Exception {
        try (var restreamer = restreamer(ffmpeg("sleep 30"), Restreamer.Video.COPY, 0)) {
            assertNotNull(restreamer.openSmooth("sd", "http://127.0.0.1:9/live.ts", "http://127.0.0.1:8080/relay/k"));
            String command = starts().getFirst();
            assertTrue(command.contains("-c:v libx264"), command);
            assertTrue(command.contains("min(480,ih)"), command);
            assertTrue(command.contains("-maxrate 1200k"), command);
        }
    }

    @Test
    void s2_noNewRestreamOnAnAlmostFullDisk() throws Exception {
        try (var restreamer = restreamer(ffmpeg("sleep 30"), Restreamer.Video.COPY, 0).freeSpace(() -> 1024)) {
            assertNull(restreamer.open("a", "rtsp://127.0.0.1/cam"));
            assertTrue(restreamer.status().getFirst().lastError().contains("disk"));
        }
    }

    @Test
    void s3_theErrorLogOfARunningProcessIsBounded() throws Exception {
        try (var restreamer = restreamer(ffmpeg("head -c 3000000 /dev/zero >&2; sleep 30"),
                Restreamer.Video.COPY, 0)) {
            Path directory = restreamer.open("a", "rtsp://127.0.0.1/cam");
            starts();
            restreamer.watch();
            assertTrue(Files.size(directory.resolve("ffmpeg.log")) < 1_100_000);
        }
    }

    @Test
    void r1_missingFfmpegIsReportedNotThrown() throws Exception {
        try (var restreamer = restreamer(dir.resolve("nope").toString(), Restreamer.Video.COPY, 0)) {
            assertNull(restreamer.open("a", "rtsp://127.0.0.1/cam"));
            assertTrue(restreamer.status().getFirst().lastError().contains("cannot start"));
        }
    }

    @Test
    void r2_crashLoopBacksOffAndKeepsTheReason() throws Exception {
        try (var restreamer = restreamer(ffmpeg("echo 'Connection refused' >&2; exit 1"), Restreamer.Video.COPY, 0)) {
            restreamer.open("a", "rtsp://127.0.0.1/cam");
            assertEquals(1, starts().size());
            for (int i = 0; i < 5; i++) assertNull(restreamer.open("a", "rtsp://127.0.0.1/cam"));
            assertEquals(1, starts().size(), "no respawn while backing off");
            assertTrue(restreamer.status().getFirst().lastError().contains("Connection refused"));
            clock.pass(120);
            restreamer.open("a", "rtsp://127.0.0.1/cam");
            assertEquals(2, starts().size());
        }
    }

    @Test
    void r3_stalledProcessIsRestarted() throws Exception {
        try (var restreamer = restreamer(ffmpeg("exec sleep 30"), Restreamer.Video.COPY, 0)) {
            assertNotNull(restreamer.open("a", "rtsp://127.0.0.1/cam"));
            clock.pass(10);
            restreamer.watch();
            assertEquals(1, starts().size());
            clock.pass(30);
            restreamer.watch();
            assertFalse(restreamer.status().getFirst().running());
            clock.pass(120);
            assertNotNull(restreamer.open("a", "rtsp://127.0.0.1/cam"));
            assertEquals(2, starts().size());
        }
    }

    @Test
    @SuppressWarnings({"try", "PMD.UnusedLocalVariable"}) // constructing it is what cleans up
    void r4_leftoversAreRemovedAtStartup() throws Exception {
        Path stale = Files.createDirectories(dir.resolve("hls/old"));
        Files.writeString(stale.resolve("index1.ts"), "x");
        try (var restreamer = restreamer("true", Restreamer.Video.COPY, 0)) {
            assertFalse(Files.exists(stale));
        }
    }

    @Test
    void r5_segmentNumbersDoNotStartOverAndTranscodingIsOptional() throws Exception {
        String script = ffmpeg("exec sleep 30");
        try (var copy = restreamer(script, Restreamer.Video.COPY, 0)) {
            copy.open("a", "rtsp://127.0.0.1/cam");
            String args = starts().getLast();
            assertTrue(args.contains("-hls_start_number_source epoch") && args.contains("-c:v copy"), args);
        }
        try (var h264 = restreamer(script, Restreamer.Video.H264, 720)) {
            h264.open("b", "rtmp://127.0.0.1/live");
            String args = starts().getLast();
            assertTrue(args.contains("-c:v libx264") && args.contains("720"), args);
            assertTrue(args.contains("-protocol_whitelist rtmp,tcp") && !args.contains("-rtsp_transport"), args);
        }
    }

    @Test
    void rtmpIsAllowedForHomeDevicesOnly() {
        var policy = new AuthorizationPolicy(List.of(
                new AuthorizationPolicy.Grant("h", "127.0.0.1", null, "mine", null, true),
                new AuthorizationPolicy.Grant("p", "example.org", null, "licensed", null, false)),
                List.of(), Clock.systemUTC());
        assertTrue(policy.check("rtmp://127.0.0.1/live").allowed());
        assertEquals("rtsp_only_for_lan", policy.check("rtmp://example.org/live").reason());
    }
}
