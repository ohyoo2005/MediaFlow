package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SystemIntegrationTest {

    @TempDir Path dir;

    private Autostart autostart(String os) {
        return new Autostart(os, Map.of("APPDATA", dir.resolve("appdata").toString()), dir.resolve("home"));
    }

    @Test
    void autostartIsWrittenAndRemovedOnEachSystem() throws IOException {
        var entries = Map.of(
                "Windows 11", "appdata/Microsoft/Windows/Start Menu/Programs/Startup/MediaFlow.cmd",
                "Mac OS X", "home/Library/LaunchAgents/io.github.ohyoo2005.mediaflow.plist",
                "Linux", "home/.config/autostart/mediaflow.desktop");
        for (var entry : entries.entrySet()) {
            var autostart = autostart(entry.getKey());
            assertFalse(autostart.enabled());
            autostart.enable(List.of("/opt/Media Flow/bin/MediaFlow", "--background"));
            assertTrue(autostart.enabled());
            String text = Files.readString(dir.resolve(entry.getValue()));
            assertTrue(text.contains("/opt/Media Flow/bin/MediaFlow"), text);
            assertTrue(text.contains("--background"), text);
            autostart.disable();
            assertFalse(autostart.enabled());
            autostart.disable();
        }
    }

    @Test
    void autostartEscapesWhatEachFormatTreatsSpecially() throws IOException {
        var command = List.of("/a & <b> 100% $x/run");
        autostart("Mac OS X").enable(command);
        autostart("Linux").enable(command);
        autostart("Windows 11").enable(command);
        assertTrue(Files.readString(dir.resolve("home/Library/LaunchAgents/io.github.ohyoo2005.mediaflow.plist"))
                .contains("/a &amp; &lt;b&gt; 100% $x/run"));
        assertTrue(Files.readString(dir.resolve("home/.config/autostart/mediaflow.desktop"))
                .contains("Exec=\"/a & <b> 100%% \\\\$x/run\""));
        assertTrue(Files.readString(dir.resolve(
                "appdata/Microsoft/Windows/Start Menu/Programs/Startup/MediaFlow.cmd")).contains("100%% $x/run"));
    }

    @Test
    void a1_aCommandThatCannotBeStoredIsRefused() {
        assertThrows(IOException.class, () -> autostart("Linux").enable(List.of("/a\nb")));
        assertThrows(IOException.class, () -> autostart("Windows 11").enable(List.of("C:/a\"b")));
        assertThrows(IOException.class, () -> autostart("Linux").enable(List.of()));
    }

    @Test
    void theBundledFfmpegIsUsedUnlessAnotherOneIsConfigured() throws IOException {
        Path bin = Files.createDirectories(dir.resolve("app/ffmpeg"));
        assertEquals("ffmpeg", BundledTools.locate("ffmpeg", dir.resolve("app")));
        Path binary = Files.writeString(bin.resolve("ffmpeg"), "");
        binary.toFile().setExecutable(true);
        assertEquals(binary.toString(), BundledTools.locate("ffmpeg", dir.resolve("app")));
        assertEquals("/usr/local/bin/ffmpeg", BundledTools.locate("/usr/local/bin/ffmpeg", dir.resolve("app")));
        Path exe = Files.writeString(bin.resolve("ffprobe.exe"), "");
        exe.toFile().setExecutable(true);
        assertEquals(exe.toString(), BundledTools.locate("ffprobe", dir.resolve("app")));
        assertEquals("ffmpeg", BundledTools.locate("ffmpeg", null));
    }
}
