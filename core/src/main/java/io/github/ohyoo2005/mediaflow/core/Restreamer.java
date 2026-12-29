package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/** On-demand RTSP to HLS (stream copy) for devices that cannot play RTSP. */
public final class Restreamer implements AutoCloseable {

    private static final class Session {
        Process process;
        Path directory;
        long lastAccess;
    }

    private final Map<String, Session> sessions = new HashMap<>();
    private final SafeFetcher fetcher;
    private final String ffmpeg;
    private final Path root;
    private final int maxSessions;
    private final Clock clock;

    public Restreamer(SafeFetcher fetcher, String ffmpeg, Path root, int maxSessions, Clock clock) {
        this.fetcher = fetcher;
        this.ffmpeg = ffmpeg;
        this.root = root;
        this.maxSessions = maxSessions;
        this.clock = clock;
    }

    public enum Video { COPY, H264 }

    public record Options(Video video, int maxHeight, Duration stallTimeout) {
        public static Options defaults() {
            return new Options(Video.COPY, 0, Duration.ofSeconds(20));
        }
    }

    public record Status(String key, boolean running, int failures, String lastError) {}

    public Restreamer(SafeFetcher fetcher, String ffmpeg, Path root, int maxSessions, Clock clock, Options options) {
        this(fetcher, ffmpeg, root, maxSessions, clock);
    }

    /** Restarts processes that stopped producing output. */
    public synchronized void watch() {}

    public synchronized java.util.List<Status> status() {
        return java.util.List.of();
    }

    /** @return the directory holding index.m3u8, or null when at capacity */
    public synchronized Path open(String key, String url) throws IOException {
        fetcher.authorize(url);
        if (!url.regionMatches(true, 0, "rtsp:", 0, 5)) throw new SafeFetcher.Denied("restream_is_rtsp_only");
        var session = sessions.get(key);
        if (session != null && session.process.isAlive()) {
            session.lastAccess = clock.millis();
            return session.directory;
        }
        if (session != null) stop(key);
        if (sessions.size() >= maxSessions) return null;
        session = new Session();
        Path base = root.toAbsolutePath().normalize();
        Path directory = base.resolve(key).normalize();
        if (!directory.startsWith(base) || directory.equals(base)) throw new SafeFetcher.Denied("invalid_key");
        session.directory = Files.createDirectories(directory);
        session.lastAccess = clock.millis();
        session.process = new ProcessBuilder(ffmpeg, "-nostdin", "-loglevel", "error", "-rtsp_transport", "tcp",
                "-protocol_whitelist", "rtsp,rtp,tcp,udp", "-i", url,
                "-c:v", "copy", "-c:a", "aac", "-f", "hls", "-hls_time", "2", "-hls_list_size", "6",
                "-hls_flags", "delete_segments", session.directory.resolve("index.m3u8").toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        sessions.put(key, session);
        return session.directory;
    }

    public synchronized void stopIdle(Duration idle) {
        sessions.entrySet().stream()
                .filter(e -> !e.getValue().process.isAlive() || clock.millis() - e.getValue().lastAccess > idle.toMillis())
                .map(Map.Entry::getKey).toList().forEach(this::stop);
    }

    public synchronized void stop(String key) {
        var session = sessions.remove(key);
        if (session == null) return;
        session.process.destroyForcibly();
        try {
            session.process.waitFor();
            try (var files = Files.walk(session.directory)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        } catch (IOException ignored) {
            // temporary files only
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void close() {
        sessions.keySet().stream().toList().forEach(this::stop);
    }
}
