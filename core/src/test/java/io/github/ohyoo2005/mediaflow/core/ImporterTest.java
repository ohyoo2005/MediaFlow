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
        assertEquals(List.of(new Importer.Channel("News", "One", 2), new Importer.Channel("Home", "Door", 1)),
                preview.channels());
        assertEquals(List.of(new Importer.Host("live.example.org", 2, false),
                new Importer.Host("192.168.1.20", 1, true)), preview.hosts());
        assertEquals(List.of("https://guide.example.org/epg.xml"), preview.guides());
    }

    @Test
    void textListsUseTheGenreLines() {
        var preview = Importer.preview("新闻,#genre#\nOne,https://live.example.org/1\n");
        assertEquals(List.of(new Importer.Channel("新闻", "One", 1)), preview.channels());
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
}
