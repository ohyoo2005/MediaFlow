package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class OutputsTest {

    @TempDir Path dir;

    private final ChannelCatalog catalog = new ChannelCatalog(Map.of("g", List.of("Demo")), Map.of());

    private static byte[] guide(String body) {
        return ("<?xml version=\"1.0\"?><tv>" + body + "</tv>").getBytes(StandardCharsets.UTF_8);
    }

    private static String programme(String id, String start, String title) {
        return "<programme channel=\"" + id + "\" start=\"" + start + "\"><title>" + title + "</title></programme>";
    }

    private static final String CHANNEL = "<channel id=\"1\"><display-name>Other</display-name>"
            + "<display-name>Demo</display-name></channel>";

    private EpgMerger.Merged merge(Duration shift, byte[]... documents) throws Exception {
        return EpgMerger.merge(List.of(documents), catalog, shift);
    }

    @Test
    void e1_brokenGuideIsSkipped() throws Exception {
        byte[] truncated = "<tv><channel id=\"1\"><display-name>Demo</display-name></channel><progr"
                .getBytes(StandardCharsets.UTF_8);
        var merged = merge(Duration.ZERO, truncated, guide(CHANNEL + programme("1", "20261229080000 +0800", "News")));
        assertEquals(1, merged.brokenDocuments());
        assertTrue(merged.xml().contains("News"), merged.xml());
    }

    @Test
    void e2_nothingUsableYieldsNoGuide() throws Exception {
        assertNull(merge(Duration.ZERO, "<tv><oops".getBytes(StandardCharsets.UTF_8)).xml());
        assertNull(merge(Duration.ZERO, guide(CHANNEL)).xml());
    }

    @Test
    void e2_guideSurvivesARestartAndIgnoresDamage() throws Exception {
        Path file = dir.resolve("epg.xml");
        new GuideStore(file).save("<tv>\n</tv>\n");
        assertEquals("<tv>\n</tv>\n", new GuideStore(file).load().orElseThrow());
        Files.writeString(file, "<tv>\n<chan");
        assertTrue(new GuideStore(file).load().isEmpty());
    }

    @Test
    void e3_emptyChannelDoesNotShadowLaterData() throws Exception {
        var merged = merge(Duration.ZERO, guide(CHANNEL),
                guide(CHANNEL + programme("1", "20261229080000 +0800", "News")));
        assertTrue(merged.xml().contains("News"));
    }

    @Test
    void e4_shiftsTimesAndKeepsUnreadableOnes() throws Exception {
        var merged = merge(Duration.ofHours(1), guide(CHANNEL + programme("1", "20261231233000 +0800", "Late")
                + programme("1", "soon", "Odd")));
        assertTrue(merged.xml().contains("start=\"20270101003000 +0800\""), merged.xml());
        assertTrue(merged.xml().contains("start=\"soon\""), merged.xml());
    }

    @Test
    void e5_onlyAuthorizedSourceLogosAreUsed() throws Exception {
        for (boolean granted : new boolean[] {true, false}) {
            try (var origin = new TestOrigin()) {
                String logo = granted ? origin.url("/logo.png") : "http://tracker.invalid/logo.png";
                origin.pages.put("/list", ("#EXTM3U\n#EXTINF:-1 tvg-logo=\"" + logo + "\",Demo\n"
                        + origin.url("/a.ts") + "\n").getBytes(StandardCharsets.UTF_8));
                var engine = origin.engine(dir.resolve("d" + granted), "/list");
                engine.refresh();
                var id = engine.streams().getFirst().channelId();
                assertEquals(granted, engine.sourceLogo(id).isPresent());
            }
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void e6_servesOnlyRasterImagesInsideTheDirectory() throws Exception {
        Path logos = Files.createDirectory(dir.resolve("logos"));
        Path secret = Files.writeString(dir.resolve("secret.png"), "x");
        Files.writeString(logos.resolve("Demo.png"), "png");
        Files.writeString(logos.resolve("Script.svg"), "<svg/>");
        Files.createSymbolicLink(logos.resolve("Leak.png"), secret);
        var library = new LogoLibrary(logos);
        assertTrue(library.find("demo").isPresent());
        assertTrue(library.find("Script").isEmpty());
        assertTrue(library.find("Leak").isEmpty());
        assertTrue(library.find("../secret").isEmpty());
    }

    @Test
    void writesIdsAndLogosWithoutLettingThemBreakTheList() {
        var stream = new IptvEngine.Stream("id", "g", "Demo", "http://h/a");
        String m3u = Playlists.m3u(List.of(stream), null, IptvEngine.Stream::url, s -> "http://h/l,1\"\n.png");
        assertTrue(m3u.contains("tvg-id=\"Demo\""), m3u);
        assertTrue(m3u.contains("tvg-logo=\"http://h/l,1.png\""), m3u);
    }

    @Test
    void e8_reportsUnmatchedNamesWithinBounds() throws Exception {
        try (var origin = new TestOrigin()) {
            var list = new StringBuilder("x".repeat(400) + "," + origin.url("/a.ts") + "\n");
            for (int i = 0; i < 600; i++) list.append("n").append(i).append(',').append(origin.url("/a.ts")).append('\n');
            list.append("n1,").append(origin.url("/b.ts")).append('\n');
            origin.pages.put("/list", list.toString().getBytes(StandardCharsets.UTF_8));
            var engine = origin.engine(dir.resolve("data"), "/list");
            engine.refresh();
            var unmatched = engine.unmatched();
            assertEquals(500, unmatched.size());
            assertEquals("n1", unmatched.getFirst().name()); // most frequent first
            assertEquals(2, unmatched.getFirst().count());
            assertTrue(unmatched.stream().allMatch(u -> u.name().length() <= 128));
        }
    }

    @Test
    void filtersByAddressFamily() throws IOException, InterruptedException {
        try (var origin = new TestOrigin()) {
            origin.list("/list", "/a.ts");
            var engine = origin.engine(dir.resolve("data"), "/list");
            engine.refresh();
            assertEquals(1, engine.streams(4).size());
            assertEquals(0, engine.streams(6).size());
        }
    }
}
