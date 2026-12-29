package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Uses stand-in scripts for FFmpeg so process handling is tested without media servers. */
@DisabledOnOs(OS.WINDOWS)
class ExternalProcessTest {

    @TempDir Path dir;

    private static SafeFetcher fetcher() {
        return new SafeFetcher(new AuthorizationPolicy(
                List.of(new AuthorizationPolicy.Grant("cam", "127.0.0.1", null, "own device", null, true)),
                List.of(), Clock.systemDefaultZone()));
    }

    private String script(String name, String body) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return file.toString();
    }

    @Test
    void probesRtspWithHardTimeout() throws Exception {
        try (var fetcher = fetcher()) {
            var good = new Prober(fetcher, Duration.ofSeconds(5), script("ok", "echo codec_name=h264; echo height=1080"));
            assertEquals(1080, good.probe("rtsp://127.0.0.1/cam").height());
            var bad = new Prober(fetcher, Duration.ofSeconds(5), script("bad", "exit 1"));
            assertEquals("unreachable", bad.probe("rtsp://127.0.0.1/cam").reason());
            var hung = new Prober(fetcher, Duration.ofMillis(300), script("hang", "exec sleep 30"));
            assertEquals("timeout", hung.probe("rtsp://127.0.0.1/cam").reason());
        }
    }

    @Test
    void restreamHonoursCapacityAndCleansUp() throws Exception {
        String ffmpeg = script("ffmpeg", "exec sleep 30");
        try (var fetcher = fetcher();
             var restreamer = new Restreamer(fetcher, ffmpeg, dir.resolve("hls"), 1, Clock.systemUTC())) {
            assertThrows(SafeFetcher.Denied.class, () -> restreamer.open("../escape", "rtsp://127.0.0.1/cam"));
            Path first = restreamer.open("a", "rtsp://127.0.0.1/cam");
            assertNotNull(first);
            assertNull(restreamer.open("b", "rtsp://127.0.0.1/cam2"));
            assertThrows(SafeFetcher.Denied.class, () -> restreamer.open("c", "http://127.0.0.1/x"));
            restreamer.stopIdle(Duration.ofMillis(-1));
            assertTrue(Files.notExists(first));
        }
    }
}
