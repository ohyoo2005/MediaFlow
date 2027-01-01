package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * On-demand RTSP/RTMP to HLS for devices that cannot play them. A process that dies or stops producing
 * output is replaced on the next request, with growing pauses so a dead source cannot cause a spawn loop.
 */
public final class Restreamer implements AutoCloseable {

    public enum Video { COPY, H264 }

    /**
     * @param maxHeight only used when transcoding; 0 keeps the source size
     */
    public record Options(Video video, int maxHeight, Duration stallTimeout) {
        public static Options defaults() {
            return new Options(Video.COPY, 0, Duration.ofSeconds(20));
        }
    }

    public record Status(String key, boolean running, int failures, String lastError) {}

    private static final class Session {
        Process process;
        Path directory;
        String url;
        long started;
        long lastAccess;
        long lastOutput;
        long newestFile;
    }

    private record Failure(int count, long retryAt, String reason) {}

    private static final String RELAY = "http://127.0.0.1:";
    private static final String LOG = "ffmpeg.log";
    private static final int SMOOTH_HEIGHT = 480;
    private static final long MINIMUM_FREE = 512L * 1024 * 1024;
    private static final long LOG_LIMIT = 1024 * 1024;
    private static final long FIRST_PAUSE = 5_000;
    private static final long LONGEST_PAUSE = 60_000;
    private static final long HEALTHY_AFTER = 60_000;

    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<String, Failure> failures = new HashMap<>();
    private final SafeFetcher fetcher;
    private final String ffmpeg;
    private final Path root;
    private final int maxSessions;
    private final Clock clock;
    private final Options options;
    private LongSupplier freeSpace;

    public Restreamer(SafeFetcher fetcher, String ffmpeg, Path root, int maxSessions, Clock clock) {
        this(fetcher, ffmpeg, root, maxSessions, clock, Options.defaults());
    }

    /** @param root a directory of its own: whatever a previous run left in it is removed */
    public Restreamer(SafeFetcher fetcher, String ffmpeg, Path root, int maxSessions, Clock clock, Options options) {
        this.fetcher = fetcher;
        this.ffmpeg = ffmpeg;
        this.root = root.toAbsolutePath().normalize();
        this.maxSessions = maxSessions;
        this.clock = clock;
        this.options = options;
        this.freeSpace = () -> usableSpace(this.root);
        try (var children = Files.list(this.root)) {
            children.forEach(Restreamer::delete);
        } catch (IOException ignored) {
            // nothing to clean up
        }
    }

    /** For tests: how much room is left where segments are written. */
    Restreamer freeSpace(LongSupplier bytes) {
        this.freeSpace = bytes;
        return this;
    }

    private static long usableSpace(Path directory) {
        for (Path p = directory; p != null; p = p.getParent()) {
            if (Files.exists(p)) return p.toFile().getUsableSpace();
        }
        return Long.MAX_VALUE;
    }

    /** True for the addresses that are played through a restream. */
    public static boolean handles(String url) {
        return url.regionMatches(true, 0, "rtsp:", 0, 5) || url.regionMatches(true, 0, "rtmp:", 0, 5);
    }

    private static final String MEDIA_ONLY = "mpegts,flv,matroska,webm,mov,mp4,aac,mp3,mpeg";

    /** The protocol whitelist keeps a hostile server from steering ffmpeg to files or other protocols. */
    static List<String> inputOptions(String url) {
        if (url.regionMatches(true, 0, "rtsp:", 0, 5)) {
            return List.of("-rtsp_transport", "tcp", "-protocol_whitelist", "rtsp,rtp,tcp,udp");
        }
        if (!url.startsWith(RELAY)) return List.of("-protocol_whitelist", "rtmp,tcp");
        // Relayed content comes from the upstream. Were it read as a playlist, FFmpeg would fetch the
        // addresses in it itself, without authorization: only plain media containers are accepted.
        return List.of("-protocol_whitelist", "http,tcp", "-format_whitelist", MEDIA_ONLY);
    }

    /** @return the directory holding index.m3u8, or null when at capacity or waiting after a failure */
    public synchronized Path open(String key, String url) throws IOException {
        fetcher.authorize(url);
        if (!handles(url)) throw new SafeFetcher.Denied("restream_is_rtsp_only");
        return start(key, url, options);
    }

    /**
     * A small transcode for slow networks and old devices, whatever the configured default is.
     *
     * @param key distinct from the key of the untouched restream of the same source
     */
    public synchronized Path openSmooth(String key, String source, String relay) throws IOException {
        fetcher.authorize(source);
        if (!handles(source) && !relay.startsWith(RELAY)) throw new SafeFetcher.Denied("relay_must_be_local");
        return start(key, handles(source) ? source : relay,
                new Options(Video.H264, SMOOTH_HEIGHT, options.stallTimeout()));
    }

    /**
     * Repackages an HTTP stream for browsers. FFmpeg reads it from this service, which fetches the
     * source with every redirect authorized; FFmpeg itself would follow redirects anywhere.
     *
     * @param relay an address of this service on the loopback interface
     */
    public synchronized Path openRelay(String key, String source, String relay) throws IOException {
        fetcher.authorize(source);
        if (!relay.startsWith(RELAY)) throw new SafeFetcher.Denied("relay_must_be_local");
        return start(key, relay, options);
    }

    /** False while every slot is taken; small transcodes never take the last one. */
    public synchronized boolean hasRoom(String key) {
        if (sessions.containsKey(key)) return true;
        if (sessions.size() >= maxSessions) return false;
        return !key.endsWith(LivePlayback.SMOOTH) || sessions.keySet().stream()
                .filter(k -> k.endsWith(LivePlayback.SMOOTH)).count() < Math.max(1, maxSessions - 1);
    }

    /**
     * Waits until the restream has something to play.
     *
     * @return false if it ended or stayed silent; it is then stopped and will be retried later
     */
    public boolean awaitPlayable(String key, Duration patience) throws InterruptedException {
        long until = System.nanoTime() + patience.toNanos();
        while (true) {
            synchronized (this) {
                var session = sessions.get(key);
                if (session == null) return false;
                if (Files.exists(session.directory.resolve("index.m3u8"))) return true;
                if (!session.process.isAlive()) {
                    fail(key, "ffmpeg ended with code " + session.process.exitValue());
                    return false;
                }
                if (System.nanoTime() >= until) {
                    fail(key, "no output after " + patience.toSeconds() + "s");
                    return false;
                }
            }
            Thread.sleep(100);
        }
    }

    private Path start(String key, String url, Options wanted) throws IOException {
        Path directory = root.resolve(key).normalize();
        if (!directory.startsWith(root) || directory.equals(root)) throw new SafeFetcher.Denied("invalid_key");
        var session = sessions.get(key);
        if (session != null) {
            if (session.process.isAlive()) {
                session.lastAccess = clock.millis();
                return session.directory;
            }
            fail(key, "ffmpeg ended with code " + session.process.exitValue());
        }
        var failure = failures.get(key);
        if (failure != null && clock.millis() < failure.retryAt()) return null;
        if (!hasRoom(key)) return null;
        if (freeSpace.getAsLong() < MINIMUM_FREE) {
            record(key, "not enough disk space");
            return null;
        }
        session = new Session();
        session.directory = Files.createDirectories(directory);
        session.url = url;
        session.started = session.lastAccess = session.lastOutput = clock.millis();
        try {
            session.process = new ProcessBuilder(command(url, directory, wanted))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.appendTo(directory.resolve(LOG).toFile())).start();
        } catch (IOException e) {
            delete(directory);
            record(key, "cannot start ffmpeg: " + e.getMessage());
            return null;
        }
        sessions.put(key, session);
        return session.directory;
    }

    private List<String> command(String url, Path directory, Options wanted) {
        var command = new ArrayList<>(List.of(ffmpeg, "-nostdin", "-loglevel", "error"));
        command.addAll(inputOptions(url));
        command.addAll(List.of("-i", url));
        if (wanted.video() == Video.COPY) {
            command.addAll(List.of("-c:v", "copy"));
        } else {
            command.addAll(List.of("-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency",
                    "-g", "50", "-pix_fmt", "yuv420p"));
            if (wanted.maxHeight() > 0) {
                command.addAll(List.of("-vf", "scale=-2:'trunc(min(" + wanted.maxHeight() + ",ih)/2)*2'"));
            }
            if (wanted.maxHeight() == SMOOTH_HEIGHT) {
                command.addAll(List.of("-maxrate", "1200k", "-bufsize", "2400k"));
            }
        }
        // numbering from the clock: a restarted process must not reuse names a player has already seen
        command.addAll(List.of("-c:a", "aac", "-f", "hls", "-hls_time", "2", "-hls_list_size", "6",
                "-hls_start_number_source", "epoch", "-hls_flags", "delete_segments",
                directory.resolve("index.m3u8").toString()));
        return command;
    }

    /** Stops processes that ended or no longer produce output; the next request starts them again. */
    public synchronized void watch() {
        long now = clock.millis();
        for (String key : List.copyOf(sessions.keySet())) {
            var session = sessions.get(key);
            if (!session.process.isAlive()) {
                fail(key, "ffmpeg ended with code " + session.process.exitValue());
                continue;
            }
            bound(session.directory.resolve(LOG));
            long newest = newestOutput(session.directory);
            if (newest != session.newestFile) {
                session.newestFile = newest;
                session.lastOutput = now;
                if (now - session.started > HEALTHY_AFTER) failures.remove(key);
            } else if (now - session.lastOutput > options.stallTimeout().toMillis()) {
                fail(key, "no output for " + options.stallTimeout().toSeconds() + "s");
            }
        }
    }

    /** A source that makes ffmpeg complain for days must not fill the disk. */
    private static void bound(Path log) {
        try {
            if (Files.exists(log) && Files.size(log) > LOG_LIMIT) {
                try (var channel = FileChannel.open(log, StandardOpenOption.WRITE)) {
                    channel.truncate(0);
                }
            }
        } catch (IOException ignored) {
            // tried again on the next watch
        }
    }

    private static long newestOutput(Path directory) {
        try (var files = Files.list(directory)) {
            return files.filter(p -> !p.getFileName().toString().equals(LOG))
                    .mapToLong(p -> p.toFile().lastModified()).max().orElse(0);
        } catch (IOException e) {
            return 0;
        }
    }

    public synchronized List<Status> status() {
        var keys = new java.util.TreeSet<>(sessions.keySet());
        keys.addAll(failures.keySet());
        return keys.stream().map(key -> {
            var session = sessions.get(key);
            var failure = failures.get(key);
            return new Status(key, session != null && session.process.isAlive(),
                    failure == null ? 0 : failure.count(), failure == null ? null : failure.reason());
        }).toList();
    }

    private void fail(String key, String reason) {
        var session = sessions.get(key);
        String detail = tail(session.directory.resolve(LOG), session.url);
        stop(key);
        record(key, detail.isEmpty() ? reason : reason + ": " + detail);
    }

    private void record(String key, String reason) {
        var previous = failures.get(key);
        int count = previous == null ? 1 : previous.count() + 1;
        long pause = Math.min(LONGEST_PAUSE, FIRST_PAUSE << Math.min(count - 1, 10));
        failures.put(key, new Failure(count, clock.millis() + pause, reason));
    }

    /** The end of what ffmpeg complained about, without the source address (it may carry a secret). */
    private static String tail(Path log, String url) {
        try (var file = new RandomAccessFile(log.toFile(), "r")) {
            var bytes = new byte[(int) Math.min(file.length(), 2048)];
            file.seek(file.length() - bytes.length);
            file.readFully(bytes);
            String text = new String(bytes, StandardCharsets.UTF_8).replace(url, "<source>").strip();
            return text.length() > 300 ? text.substring(text.length() - 300) : text;
        } catch (IOException e) {
            return "";
        }
    }

    public synchronized void stopIdle(Duration idle) {
        watch();
        sessions.entrySet().stream()
                .filter(e -> clock.millis() - e.getValue().lastAccess > idle.toMillis())
                .map(Map.Entry::getKey).toList().forEach(this::stop);
    }

    public synchronized void stop(String key) {
        var session = sessions.remove(key);
        if (session == null) return;
        session.process.destroyForcibly();
        try {
            session.process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        delete(session.directory);
    }

    /** Temporary files only; symbolic links are removed, never followed. */
    private static void delete(Path path) {
        try (var files = Files.walk(path)) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // the next start tries again
        }
    }

    @Override
    public synchronized void close() {
        sessions.keySet().stream().toList().forEach(this::stop);
    }
}
