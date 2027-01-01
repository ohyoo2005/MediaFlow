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

    // ---- checking a list before adding it

    private static final AuthorizationPolicy.Grant NONE =
            new AuthorizationPolicy.Grant("unused", "unused.invalid", null, "none", null, false);

    private static ListCheck check(List<AuthorizationPolicy.Grant> grants) {
        return new ListCheck(new ListCheck.Rules(() -> grants, List.of("blocked"), true, Clock.systemUTC()),
                Duration.ofSeconds(3), "ffprobe-not-there");
    }

    private static ListCheck.Progress finished(ListCheck check) throws InterruptedException {
        var progress = check.progress(0);
        while (progress.running()) {
            Thread.sleep(50);
            progress = check.progress(0);
        }
        return progress;
    }

    private static final List<ListCheck.Allowed> HERE = List.of(new ListCheck.Allowed("127.0.0.1", true));

    @Test
    @Timeout(60)
    void channelsAreReportedAsReachableOrNotWithTheReason() throws Exception {
        try (var origin = new TestOrigin(); var check = check(List.of(NONE))) {
            origin.pages.put("/page", "<html>sign in</html>".getBytes(StandardCharsets.UTF_8));
            origin.pages.put("/elsewhere.m3u8", "#EXTM3U\n#EXTINF:4,\nhttps://cdn.example.org/1.ts\n"
                    .getBytes(StandardCharsets.UTF_8));
            String list = "#EXTM3U\n"
                    + "Good," + origin.url("/gone.ts") + "\nGood," + origin.url("/a.ts") + "\n"
                    + "Gone," + origin.url("/gone.ts") + "\n"
                    + "Web," + origin.url("/page") + "\n"
                    + "Far," + origin.url("/elsewhere.m3u8") + "\n"
                    + "Other,https://not-ticked.example.org/x.m3u8\n";

            assertTrue(check.start(list, Set.of(), HERE, "mine"));
            var progress = finished(check);

            assertEquals(5, progress.total());
            assertEquals(5, progress.done());
            var byName = progress.results().stream()
                    .collect(java.util.stream.Collectors.toMap(ListCheck.Result::name, r -> r));
            assertTrue(byName.get("Good").ok());
            assertTrue(byName.get("Good").kilobytesPerSecond() > 0);
            assertEquals("unreachable", byName.get("Gone").reason());
            assertEquals("unsupported_format", byName.get("Web").reason());
            assertEquals("no_grant", byName.get("Far").reason());
            assertEquals(List.of("cdn.example.org"), byName.get("Far").refused());
            assertEquals("no_grant", byName.get("Other").reason());
            assertTrue(byName.get("Other").refused().isEmpty(), "a host left out on purpose is not asked for again");
            assertEquals(2, check.progress(3).results().size());
            assertTrue(check.progress(99).results().isEmpty());
        }
    }

    @Test
    @Timeout(60)
    void oneCheckAtATimeAndStoppingKeepsWhatWasFound() throws Exception {
        try (var origin = new TestOrigin(); var check = check(List.of(NONE))) {
            // its own host name: a host's lines are tried two at a time, in no promised order
            var list = new StringBuilder("Quick," + origin.url("/a.ts").replace("127.0.0.1", "localhost") + "\n");
            for (int i = 0; i < 40; i++) {
                origin.slow.add("/slow" + i);
                list.append("Slow").append(i).append(',').append(origin.url("/slow" + i)).append('\n');
            }
            var hosts = List.of(HERE.getFirst(), new ListCheck.Allowed("localhost", true));
            assertTrue(check.start(list.toString(), Set.of(), hosts, "mine"));
            assertFalse(check.start(list.toString(), Set.of(), hosts, "mine"));
            while (check.progress(0).results().stream().noneMatch(ListCheck.Result::ok)) Thread.sleep(20);

            check.cancel();

            var progress = check.progress(0);
            assertFalse(progress.running());
            assertEquals(41, progress.total());
            assertTrue(progress.results().stream().anyMatch(ListCheck.Result::ok));
            assertTrue(progress.done() < 41);
        }
    }

    @Test
    void nothingIsCheckedWithoutAnAllowedHostOrAReadableList() {
        try (var check = check(List.of())) {
            assertThrows(IllegalArgumentException.class, () -> check.start("A,http://127.0.0.1/a\n", Set.of(), List.of(), "mine"));
            assertThrows(IllegalArgumentException.class, () -> check.start("nothing here", Set.of(), HERE, "mine"));
            assertThrows(IllegalArgumentException.class, () -> check.start("A,http://127.0.0.1/a\n", Set.of(), HERE, " "));
            assertThrows(IllegalArgumentException.class,
                    () -> check.start("A,http://127.0.0.1/a\n", Set.of("B"), HERE, "mine"));
            assertFalse(check.progress(0).running());
        }
    }
}
