package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineFailureTest {

    @TempDir Path data;

    @Test
    void f1_startsWithCorruptedDataFiles() throws Exception {
        byte[] garbage = {(byte) 0xff, (byte) 0xfe, 0, (byte) 0xc3, 0x28};
        Files.write(data.resolve("health.tsv"), garbage);
        Files.write(data.resolve("snapshot.tsv"), garbage);
        try (var origin = new TestOrigin()) {
            assertEquals(0, origin.engine(data, "/list").streams().size());
        }
    }

    @Test
    void f2_failedSourceFallsBackToLastGoodContent() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.pages.put("/b.ts", new byte[100_000]);
            origin.list("/one", "/a.ts");
            origin.list("/two", "/b.ts");
            var engine = origin.engine(data, "/one", "/two");
            assertEquals(2, engine.refresh().published());
            origin.pages.remove("/two");                     // only this source is down
            var report = engine.refresh();
            assertEquals(1, report.sourceErrors().size());
            assertEquals(2, report.published());
        }
    }

    @Test
    void f3_outageWithoutCacheKeepsHealthHistory() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/one", "/a.ts");
            origin.engine(data, "/one").refresh();
            Files.createDirectories(data.resolve("source-cache"));
            try (var files = Files.list(data.resolve("source-cache"))) {
                for (var file : files.toList()) Files.delete(file);
            }
            origin.pages.remove("/one");
            origin.engine(data, "/one").refresh();
            assertTrue(Files.readString(data.resolve("health.tsv")).contains("/a.ts"));
        }
    }

    @Test
    void f2_errorPageWithStatus200DoesNotReplaceTheCache() throws Exception {
        try (var origin = new TestOrigin()) {
            origin.list("/one", "/a.ts");
            var engine = origin.engine(data, "/one");
            engine.refresh();
            origin.pages.put("/one", "<html>maintenance</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (int i = 0; i < 2; i++) {
                var report = engine.refresh();
                assertEquals(1, report.published());
                assertEquals(1, report.sourceErrors().size());
            }
        }
    }
}
