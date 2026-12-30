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
    void theJarsDirectoryIsKnownOnlyWhenStartedFromASingleJar() throws Exception {
        Path jar = Files.writeString(dir.resolve("mediaflow.jar"), "x");
        assertEquals(dir, Desktop.jarDirectory(jar.toString()).orElseThrow());
        assertTrue(Desktop.jarDirectory("a.jar" + java.io.File.pathSeparator + "b.jar").isEmpty());
        assertTrue(Desktop.jarDirectory("classes").isEmpty());
    }

    @Test
    void theStartCommandFollowsHowTheApplicationWasStarted() {
        assertEquals(java.util.List.of("/opt/MediaFlow/bin/MediaFlow", "--background"),
                Desktop.startCommand("/opt/MediaFlow/bin/MediaFlow", "/jre/bin/java", "/x/mediaflow.jar"));
        assertEquals(java.util.List.of("/jre/bin/javaw", "-jar", "/x/mediaflow.jar", "--background"),
                Desktop.startCommand(null, "/jre/bin/javaw", "/x/mediaflow.jar"));
    }

    @Test
    void aBusyPortIsAvoidedAndTheChoiceIsRemembered() throws Exception {
        try (var busy = new java.net.ServerSocket(0)) {
            int taken = busy.getLocalPort();
            int chosen = Desktop.port(dir, taken);
            assertTrue(chosen != taken && chosen > 0);
            assertEquals(chosen, Desktop.port(dir, taken), "devices keep the same address next time");
        }
        Files.writeString(dir.resolve("port"), "banana");
        assertTrue(Desktop.port(dir, 18000) >= 18000);
    }

    @Test
    void d1_onlyADoubleClickBecomesADesktopApplication() {
        assertTrue(Desktop.wanted(null, false, false, new String[0]));
        assertFalse(Desktop.wanted(null, true, false, new String[0]), "no screen");
        assertFalse(Desktop.wanted(null, false, true, new String[0]), "started in a terminal");
        assertFalse(Desktop.wanted(null, false, false, new String[] {"--server.port=1"}), "scripted");
        assertFalse(Desktop.wanted("false", false, false, new String[0]));
        assertTrue(Desktop.wanted("true", false, true, new String[0]));
        assertTrue(Desktop.wanted(null, false, false, new String[] {"--background"}), "started at sign-in");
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
