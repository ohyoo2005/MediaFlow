package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SupplyTest {

    @TempDir Path dir;

    private static Selection tooDemanding() {
        return new Selection(List.of("speed"), java.util.Map.of(0, 1e12), 0, 0, java.util.Set.of(), List.of(),
                Selection.Mode.FULL);
    }

    @Test
    void s1_slowStreamsFillAnOtherwiseEmptyChannelOnlyWhenAsked() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/l", "/a.ts");
            var source = new IptvEngine.Source("l", origin.url("/l"));
            var strict = origin.engine(dir.resolve("a"), "ffprobe", tooDemanding(), source);
            strict.refresh();
            assertTrue(strict.streams().isEmpty());

            var relaxed = origin.engine(dir.resolve("b"), "ffprobe", tooDemanding(), source)
                    .relaxSpeedWhenEmpty(true);
            var report = relaxed.refresh();
            assertEquals(1, relaxed.streams().size());
            assertEquals(1, report.published());
        }
    }

    @Test
    void guidesDeclaredByAuthorizedSourcesAreCollected() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.pages.put("/g", ("#EXTM3U url-tvg=\"" + origin.url("/epg.xml")
                    + ",https://unlisted.example/e.xml\"\n#EXTINF:-1,Demo\n" + origin.url("/a.ts") + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            var engine = origin.engine(dir, "/g");
            engine.refresh();
            assertEquals(List.of(origin.url("/epg.xml")), engine.sourceGuides());
        }
    }
}
