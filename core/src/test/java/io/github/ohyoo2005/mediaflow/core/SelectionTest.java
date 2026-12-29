package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@DisabledOnOs(OS.WINDOWS)
class SelectionTest {

    @TempDir Path dir;

    private String script(String body) throws IOException {
        Path file = Files.createTempFile(dir, "ffprobe", ".sh");
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return file.toString();
    }

    private String probe1080() throws IOException {
        return script("cat >/dev/null; echo codec_name=hevc; echo height=1080");
    }

    private static Selection selection(Map<Integer, Double> speeds, int minHeight, Set<String> codecs,
                                       List<String> pinned, Selection.Mode mode) {
        return new Selection(List.of("success", "resolution", "speed"), speeds, minHeight, 0, codecs, pinned, mode);
    }

    private static Selection with(int minHeight, Set<String> codecs) {
        return selection(Map.of(), minHeight, codecs, List.of(), Selection.Mode.FULL);
    }

    private IptvEngine engine(TestOrigin origin, String ffprobe, Selection selection) throws IOException {
        return origin.engine(dir.resolve("data"), ffprobe, selection, new IptvEngine.Source("l", origin.url("/list")));
    }

    @Test
    void readsResolutionAndCodecFromTheDownloadedSample() throws Exception {
        Path sample = dir.resolve("s.ts");
        try {
            new ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=size=640x360:rate=10",
                    "-t", "2", "-c:v", "mpeg2video", "-f", "mpegts", sample.toString()).inheritIO().start().waitFor();
        } catch (IOException e) {
            assumeTrue(false, "ffmpeg not installed");
        }
        try (var origin = new TestOrigin()) {
            origin.pages.put("/a.ts", Files.readAllBytes(sample));
            origin.list("/list", "/a.ts");
            var excluded = engine(origin, "ffprobe", with(0, Set.of("mpeg2video")));
            assertEquals(1, excluded.refresh().rejected().get("codec_excluded"));
            var tooSmall = engine(origin, "ffprobe", with(720, Set.of()));
            assertEquals(1, tooSmall.refresh().rejected().get("resolution_out_of_range"));
        }
    }

    @Test
    void p1_missingFfprobeKeepsStreamsAndSaysSo() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            var engine = engine(origin, dir.resolve("nope").toString(), with(720, Set.of("hevc")));
            assertEquals(1, engine.refresh().published());
            assertFalse(engine.mediaInspectionAvailable());
        }
    }

    @Test
    void p2_p3_brokenFfprobeMeansUnknown() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            for (String body : List.of("exec sleep 30", "echo height=banana; exit 0", "echo height=1; exit 1")) {
                long started = System.nanoTime();
                var engine = engine(origin, script(body), with(720, Set.of()));
                assertEquals(1, engine.refresh().published(), body);
                assertTrue(System.nanoTime() - started < 15_000_000_000L, body);
            }
        }
    }

    @Test
    void appliesSpeedThresholdForTheStreamHeight() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            var engine = engine(origin, probe1080(),
                    selection(Map.of(720, 1.0, 1080, 1e12), 0, Set.of(), List.of(), Selection.Mode.FULL));
            assertEquals(1, engine.refresh().rejected().get("too_slow"));
        }
    }

    @Test
    void p5_pinnedRanksFirstButIsStillAuthorized() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.pages.put("/z.ts", new byte[100_000]);
            origin.pages.put("/list", ("Demo," + origin.url("/a.ts") + "\nDemo," + origin.url("/z.ts")
                    + "\nDemo,http://unlisted.invalid/x.ts\n").getBytes());
            var engine = engine(origin, probe1080(), selection(Map.of(), 0, Set.of(),
                    List.of("http://unlisted.invalid/", origin.url("/z.ts")), Selection.Mode.FULL));
            assertEquals(2, engine.refresh().published());
            assertTrue(engine.streams().getFirst().url().endsWith("/z.ts"));
        }
    }

    @Test
    void p6_quickModeStopsEarlyButFallsThroughFailures() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.pages.put("/b.ts", new byte[100_000]);
            origin.pages.put("/c.ts", new byte[100_000]);
            origin.list("/list", "/dead.ts", "/b.ts", "/c.ts");
            var engine = engine(origin, probe1080(),
                    selection(Map.of(), 0, Set.of(), List.of(), Selection.Mode.QUICK));
            assertEquals(1, engine.refresh().published());
            assertTrue(origin.agents.containsKey("/dead.ts"));
            assertTrue(origin.agents.containsKey("/b.ts"));
            assertFalse(origin.agents.containsKey("/c.ts"));
        }
    }

    @Test
    void p6_quickModeProbesInPreferenceOrderEveryTime() throws Exception {
        for (int round = 0; round < 20; round++) {
            try (var origin = new TestOrigin()) {
                var paths = new java.util.ArrayList<String>();
                for (int i = 0; i < 8; i++) {
                    paths.add("/s" + i + ".ts");
                    origin.pages.put(paths.getLast(), new byte[100_000]);
                }
                origin.list("/list", paths.toArray(String[]::new));
                var selection = selection(Map.of(), 0, Set.of(), List.of(origin.url("/s7.ts")), Selection.Mode.QUICK);
                origin.engine(dir.resolve("data" + round), "true", selection,
                        new IptvEngine.Source("l", origin.url("/list"))).refresh();
                assertEquals(Set.of("/list", "/s7.ts"), origin.agents.keySet(), "round " + round);
            }
        }
    }

    @Test
    void p4_loadsHealthWrittenByTheOldFormat() throws Exception {
        Path file = dir.resolve("health.tsv");
        Files.writeString(file, "http://h/a\t111\t500.0\t720\t0\n");
        new HealthStore(file, Clock.systemUTC()).save(null);
        assertTrue(Files.readString(file).startsWith("http://h/a\t111\t500.0\t720\t0\t-1"));
    }

    @Test
    void sendsThePerSourceUserAgentWhenFetchingTheList() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            origin.engine(dir.resolve("data"), probe1080(), Selection.defaults(),
                    new IptvEngine.Source("l", origin.url("/list"), "MyPlayer/1.0")).refresh();
            assertEquals("MyPlayer/1.0", origin.agents.get("/list"));
            assertEquals("mediaflow/0.1", origin.agents.get("/a.ts"));
        }
    }

    @Test
    void p7_rejectsInvalidSettingsByName() {
        var unknownKey = assertThrows(IllegalArgumentException.class, () -> new Selection(List.of("beauty"),
                Map.of(), 0, 0, Set.of(), List.of(), Selection.Mode.FULL));
        assertTrue(unknownKey.getMessage().contains("sort-by"), unknownKey.getMessage());
        var reversed = assertThrows(IllegalArgumentException.class, () -> new Selection(List.of("speed"),
                Map.of(), 1080, 720, Set.of(), List.of(), Selection.Mode.FULL));
        assertTrue(reversed.getMessage().contains("max-height"), reversed.getMessage());
    }
}
