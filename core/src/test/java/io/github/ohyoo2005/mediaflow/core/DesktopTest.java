package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DesktopTest {

    @TempDir Path dir;

    @Test
    void d1_dataLivesBesideTheJarWhereverItIsStarted() throws Exception {
        Path jar = Files.writeString(dir.resolve("mediaflow.jar"), "x");
        assertEquals(dir, Desktop.home(jar.toString(), Path.of("/nowhere")));
        // not started from a single jar: an IDE or a test
        assertEquals(Path.of("/u/.mediaflow"), Desktop.home("a.jar:b.jar".replace(':',
                java.io.File.pathSeparatorChar), Path.of("/u")));
    }

    @Test
    void d1_onlyADoubleClickBecomesADesktopApplication() {
        assertTrue(Desktop.wanted(null, false, false, new String[0]));
        assertFalse(Desktop.wanted(null, true, false, new String[0]), "no screen");
        assertFalse(Desktop.wanted(null, false, true, new String[0]), "started in a terminal");
        assertFalse(Desktop.wanted(null, false, false, new String[] {"--server.port=1"}), "scripted");
        assertFalse(Desktop.wanted("false", false, false, new String[0]));
        assertTrue(Desktop.wanted("true", false, true, new String[0]));
    }

    @Test
    void d1_theFirstStartCreatesAPrivateTokenAndLaterOnesKeepIt() throws Exception {
        String token = Desktop.adminToken(dir);
        assertTrue(token.matches("[A-Za-z0-9_-]{32,}"), token);
        assertEquals(token, Desktop.adminToken(dir));
        assertEquals(token, Desktop.readToken(dir).orElseThrow());
        assertTrue(Desktop.readToken(dir.resolve("none")).isEmpty());
    }
}
