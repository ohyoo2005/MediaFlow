package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ImporterTest {

    @Test
    void listsChannelsHostsAndGuide() {
        var preview = Importer.preview("""
                #EXTM3U x-tvg-url="https://guide.example.org/epg.xml"
                #EXTINF:-1 group-title="News",One
                https://live.example.org/one.m3u8
                #EXTINF:-1,One
                https://live.example.org/one-b.m3u8
                #EXTINF:-1 group-title="Home",Door
                rtsp://192.168.1.20/door
                #EXTINF:-1,Secret
                http://user:pw@live.example.org/x
                """);
        assertEquals(List.of(new Importer.Channel("News", "One", 2, List.of("live.example.org")), new Importer.Channel("Home", "Door", 1, List.of("192.168.1.20"))),
                preview.channels());
        assertEquals(List.of(new Importer.Host("live.example.org", 2, false),
                new Importer.Host("192.168.1.20", 1, true)), preview.hosts());
        assertEquals(List.of("https://guide.example.org/epg.xml"), preview.guides());
    }

    @Test
    void w1_everyPreviewedChannelCanBeSavedAsItIs() {
        var preview = Importer.preview("CCTV-1,https://h.example/1\nCCTV1,https://h.example/2\n"
                + "x".repeat(129) + ",https://h.example/3\n" + "g".repeat(129) + ",#genre#\nTwo,https://h.example/4\n");
        assertEquals(List.of(new Importer.Channel("未分组", "CCTV-1", 2, List.of("h.example")),
                        new Importer.Channel("未分组", "Two", 1, List.of("h.example"))),
                preview.channels());
        new ManagedConfig(0, List.of(), List.of(), preview.channels().stream()
                .map(c -> new ManagedConfig.Channel(c.group(), c.name(), List.of())).toList()).validate();
    }

    @Test
    void textListsUseTheGenreLines() {
        var preview = Importer.preview("新闻,#genre#\nOne,https://live.example.org/1\n");
        assertEquals(List.of(new Importer.Channel("新闻", "One", 1, List.of("live.example.org"))), preview.channels());
    }

    @Test
    void w1_emptyOversizedOrChannellessContentIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> Importer.preview(""));
        assertThrows(IllegalArgumentException.class, () -> Importer.preview("<html>not a list</html>"));
        assertThrows(IllegalArgumentException.class,
                () -> Importer.preview("a,https://h.example/1\n".repeat(300_000)));
    }

    @Test
    void w2_aListIsOnlyFetchedFromTheHostTheOwnerNamed() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.channels(java.nio.file.Files.createTempDirectory("i"), "A");
            String url = origin.url("/channels");
            assertTrue(Importer.fetch(url, true).contains("/A.ts"));
            // without saying it is a home device, a local address is refused
            assertThrows(java.io.IOException.class, () -> Importer.fetch(url, false));
            assertThrows(IllegalArgumentException.class, () -> Importer.fetch("file:///etc/passwd", true));
        }
    }

    @Test
    void anUploadedListBecomesASourceThatCannotNameOtherFiles(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        String location = Importer.store(dir, "One,https://live.example.org/1\n");
        assertTrue(location.matches("import:[0-9a-f]{16,64}"), location);
        assertEquals("One,https://live.example.org/1\n",
                java.nio.file.Files.readString(Importer.resolve(dir, location)));
        new ManagedConfig(0, List.of(), List.of(new IptvEngine.Source("a", location)), List.of()).validate();
        for (String bad : List.of("import:../managed", "import:", "/etc/passwd", "file:///etc/passwd")) {
            assertThrows(IllegalArgumentException.class, () -> new ManagedConfig(0, List.of(),
                    List.of(new IptvEngine.Source("a", bad)), List.of()).validate(), bad);
        }
    }

    @Test
    void anUploadedListIsReadByTheEngine(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        try (var origin = new TestOrigin()) {
            String location = Importer.store(dir, "Demo," + origin.url("/a.ts") + "\n");
            var engine = origin.engine(dir, "ffprobe", Selection.defaults(), new IptvEngine.Source("up", location));
            var report = engine.refresh();
            assertEquals(1, report.published(), report.toString());
        }
    }
}
