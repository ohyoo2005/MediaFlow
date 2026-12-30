package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest {

    @TempDir Path dir;

    private static UserSettings https(String domain, String email, String challenge, String provider, String id,
                                      String secret) {
        return new UserSettings(6, "", true, domain, email, challenge, provider, id, secret);
    }

    private static String refused(UserSettings settings) {
        return assertThrows(IllegalArgumentException.class, settings::validate).getMessage();
    }

    @Test
    void u1_invalidValuesNameTheField() {
        UserSettings.defaults().validate();
        assertTrue(refused(new UserSettings(0, "", false, "", "", "http-01", "", "", "")).contains("refreshHours"));
        assertTrue(refused(new UserSettings(6, "nonsense", false, "", "", "http-01", "", "", ""))
                .contains("fetchProxy"));
        assertTrue(refused(https("192.168.1.2", "a@b.example", "http-01", "", "", "")).contains("domain"));
        assertTrue(refused(https("tv.local", "a@b.example", "http-01", "", "", "")).contains("domain"));
        assertTrue(refused(https("tv.example.org", "nobody", "http-01", "", "", "")).contains("email"));
        assertTrue(refused(https("tv.example.org", "a@b.example", "magic", "", "", "")).contains("challenge"));
        assertTrue(refused(https("tv.example.org", "a@b.example", "dns-01", "nope", "", "s")).contains("dnsProvider"));
        assertTrue(refused(https("tv.example.org", "a@b.example", "dns-01", "aliyun", "", "s")).contains("dnsKeyId"));
        assertTrue(refused(https("tv.example.org", "a@b.example", "dns-01", "cloudflare", "", ""))
                .contains("dnsSecret"));
        https("tv.example.org", "a@b.example", "dns-01", "cloudflare", "", "token").validate();
    }

    @Test
    void u1_savedPrivatelyAndDamageFallsBackToTheLastVersion() throws IOException {
        var store = new SettingsStore(dir.resolve("settings.properties"));
        assertEquals(UserSettings.defaults(), store.load());
        var wanted = https("tv.example.org", "a@b.example", "dns-01", "aliyun", "id", "very=secret\nvalue");
        assertThrows(IllegalArgumentException.class, () -> store.save(https("", "", "http-01", "", "", "")));
        store.save(new UserSettings(12, "http://127.0.0.1:7890", false, "", "", "http-01", "", "", ""));
        assertEquals(12, store.load().refreshHours());
        assertEquals(7890, store.load().proxyAddress().getPort());
        store.save(https("tv.example.org", "a@b.example", "dns-01", "aliyun", "id", "very=secret"));
        assertEquals("very=secret", store.load().dnsSecret());
        Path file = dir.resolve("settings.properties");
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
        assertTrue(!wanted.toString().contains("secret"), "secrets stay out of logs");
        Files.writeString(file, "refreshHours=banana\n");
        // M9: the previous version is put back rather than silently starting over
        assertEquals(12, store.load().refreshHours());
        assertTrue(store.damaged());
    }
}
