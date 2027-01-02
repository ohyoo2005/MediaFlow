package app.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class UsabilityTest {

    @TempDir Path data;

    // ---- administrator password

    @Test
    void theGeneratedPasswordHasToBeReplacedAndIsThenGone() throws IOException {
        var credential = new AdminCredential(data, "", true);
        String initial = credential.initialPassword().orElseThrow();
        assertTrue(credential.matches(initial));

        credential.choose("correct-horse-7");

        assertTrue(credential.initialPassword().isEmpty());
        assertFalse(credential.matches(initial));
        assertTrue(credential.matches("correct-horse-7"));
        assertTrue(credential.matches("correct-horse-7"), "also from the remembered digest");
        assertFalse(credential.matches("correct-horse-8"));
        assertFalse(Files.exists(data.resolve("admin-token")));
        assertFalse(Files.readString(data.resolve("admin-password")).contains("correct-horse"));
        var restarted = new AdminCredential(data, "", true);
        assertTrue(restarted.initialPassword().isEmpty());
        assertTrue(restarted.matches("correct-horse-7"));
    }

    @Test
    void weakPasswordsAreRefusedAndNothingChanges() throws IOException {
        var credential = new AdminCredential(data, "", true);
        String initial = credential.initialPassword().orElseThrow();
        for (String weak : new String[] {null, "", "short7!", "aaaaaaaaaa", "with spaces 12", "密码密码密码密码密码",
                initial, "x".repeat(129)}) {
            assertThrows(IllegalArgumentException.class, () -> credential.choose(weak), String.valueOf(weak));
        }
        assertTrue(credential.matches(initial));
        assertFalse(credential.matches(null));
        assertFalse(Files.exists(data.resolve("admin-password")));
    }

    @Test
    void aDamagedPasswordFileLocksAndResetRecovers() throws IOException {
        new AdminCredential(data, "", true).choose("correct-horse-7");
        Files.writeString(data.resolve("admin-password"), "pbkdf2$1$AAAA$AAAA");
        var credential = new AdminCredential(data, "", true);
        assertTrue(credential.enabled());
        assertTrue(credential.initialPassword().isEmpty());
        assertFalse(credential.matches("correct-horse-7"));

        String again = credential.reset();

        assertTrue(credential.matches(again));
        assertEquals(again, credential.initialPassword().orElseThrow());
        assertFalse(Files.exists(data.resolve("admin-password")));
    }

    @Test
    void aPasswordThatCannotBeStoredLeavesTheOldOneInForce() throws IOException {
        var credential = new AdminCredential(data, "", true);
        String initial = credential.initialPassword().orElseThrow();
        Files.createDirectories(data.resolve("admin-password").resolve("in-the-way"));
        assertThrows(IOException.class, () -> credential.choose("correct-horse-7"));
        assertTrue(credential.matches(initial));
    }

    @Test
    void aConfiguredTokenCannotBeChangedAndNothingIsGeneratedWithoutAsking() throws IOException {
        var fixed = new AdminCredential(data, "configured-token-0001", true);
        assertTrue(fixed.matches("configured-token-0001"));
        assertFalse(fixed.changeable());
        assertTrue(fixed.initialPassword().isEmpty());
        assertThrows(IllegalStateException.class, () -> fixed.choose("correct-horse-7"));
        assertThrows(IllegalStateException.class, fixed::reset);

        var none = new AdminCredential(data, "", false);
        assertFalse(none.enabled());
        assertFalse(none.changeable());
        assertFalse(none.matches("anything-at-all"));
    }

    // ---- large lists

    @Test
    @Timeout(10)
    void thousandsOfGrantsSourcesAndChannelsAreAccepted() {
        var grants = IntStream.range(0, 5000).mapToObj(i ->
                new AuthorizationPolicy.Grant("g" + i, "h" + i + ".example.org", null, "mine", null, false)).toList();
        var sources = IntStream.range(0, 5000).mapToObj(i ->
                new IptvEngine.Source("s" + i, "https://h" + i + ".example.org/a.m3u")).toList();
        var channels = IntStream.range(0, 5000).mapToObj(i ->
                new ManagedConfig.Channel("g", "c" + i, List.of())).toList();
        assertDoesNotThrow(() -> new ManagedConfig(0, grants, sources, channels).validate());
        var tooMany = new ArrayList<>(sources);
        tooMany.add(new IptvEngine.Source("extra", "https://example.org/a.m3u"));
        var error = assertThrows(IllegalArgumentException.class,
                () -> new ManagedConfig(0, grants, tooMany, channels).validate());
        assertTrue(error.getMessage().contains("sources (at most 5000)"), error.getMessage());

        var policy = new AuthorizationPolicy(grants, List.of(), Clock.systemUTC());
        for (int i = 0; i < 100_000; i++) {
            assertTrue(policy.check("https://h" + (i % 5000) + ".example.org/x.m3u8").allowed());
        }
        assertFalse(policy.check("https://other.example.org/x.m3u8").allowed());
    }

    @Test
    void wildcardAndExactGrantsBothApply() {
        var policy = new AuthorizationPolicy(List.of(
                new AuthorizationPolicy.Grant("wide", "*.example.org", null, "mine", null, false),
                new AuthorizationPolicy.Grant("narrow", "tv.example.org", "/free", "mine", null, false)),
                List.of(), Clock.systemUTC());
        assertEquals("narrow", policy.check("https://tv.example.org/free/a").grant().id());
        assertEquals("wide", policy.check("https://tv.example.org/paid/a").grant().id());
        assertFalse(policy.check("https://example.org/a").allowed());
    }

    @Test
    void anImportSaysWhereEachChannelIsAndKnowsHomeNames() {
        var preview = Importer.preview("A,http://nas/1\nA,https://cdn.example.org/2\nB,http://192.168.1.2/3\n"
                + "A,http://nas/4\n");
        assertEquals(List.of("nas", "cdn.example.org"), preview.channels().getFirst().hosts());
        assertEquals(List.of(true, false, true), preview.hosts().stream().map(Importer.Host::lan).toList());
        assertTrue(Importer.isHome("printer.local"));
        assertFalse(Importer.isHome("[2001:db8::1]"));
    }
}
