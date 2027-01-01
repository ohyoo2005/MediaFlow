package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * What FFmpeg reads an HTTP source through. It is handed plain media only: an HLS source is followed
 * here, segment by segment, so that every address is authorized by this service.
 */
public final class Relay {

    private static final int PLAYLIST_LIMIT = 1024 * 1024;
    private static final int SEGMENT_LIMIT = 32 * 1024 * 1024;
    private static final Duration SEGMENT_TIME = Duration.ofSeconds(20);
    private static final Pattern BANDWIDTH = Pattern.compile("[:,]BANDWIDTH=(\\d{1,12})");
    private static final Pattern MAP = Pattern.compile("^#EXT-X-MAP:URI=\"([^\"]*)\"$");

    private final SafeFetcher fetcher;
    private final Duration idle;

    /** @param idle how long a source may send nothing before it is given up */
    public Relay(SafeFetcher fetcher, Duration idle) {
        this.fetcher = fetcher;
        this.idle = idle;
    }

    public void copy(String url, OutputStream out) throws IOException, InterruptedException {
        var start = fetcher.fetch(url, 16, idle);
        if (new String(start.body(), StandardCharsets.UTF_8).replace("\uFEFF", "").startsWith("#EXTM3U")) {
            join(url, out);
        } else {
            stream(url, out);
        }
    }

    private void stream(String url, OutputStream out) throws IOException, InterruptedException {
        var last = new AtomicLong(System.nanoTime());
        try (InputStream in = fetcher.open(url); var watch = Executors.newSingleThreadScheduledExecutor()) {
            long pause = Math.max(100, idle.toMillis() / 4);
            var task = watch.scheduleAtFixedRate(() -> {
                if (System.nanoTime() - last.get() > idle.toNanos()) close(in);
            }, pause, pause, TimeUnit.MILLISECONDS);
            try {
                var buffer = new byte[32 * 1024];
                for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                    out.write(buffer, 0, n);
                    last.set(System.nanoTime());
                }
            } finally {
                task.cancel(false);
            }
        }
    }

    private static void close(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // the reader notices either way
        }
    }

    private record Playlist(URI base, List<String> lines) {}

    private Playlist read(String url) throws IOException, InterruptedException {
        var result = fetcher.fetch(url, PLAYLIST_LIMIT, idle);
        if (result.truncated()) throw new IOException("playlist incomplete or too large");
        var lines = new String(result.body(), StandardCharsets.UTF_8).lines().map(String::strip)
                .filter(line -> !line.isEmpty()).toList();
        for (String line : lines) {
            if (line.startsWith("#EXT-X-KEY") && !line.matches(".*[:,]METHOD=NONE(,.*)?")) {
                throw new SafeFetcher.Denied("encrypted");
            }
            if (line.startsWith("#EXT-X-BYTERANGE")) throw new IOException("byte ranges are not relayed");
        }
        return new Playlist(result.finalUri(), lines);
    }

    /** The variant with the least data: the relay feeds the small transcode. */
    private static String smallest(Playlist master) throws IOException {
        String chosen = null;
        long least = Long.MAX_VALUE;
        long bandwidth = -1;
        for (String line : master.lines()) {
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO") && line.contains("URI=")) {
                throw new IOException("separate audio tracks are not relayed");
            }
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                var m = BANDWIDTH.matcher(line);
                bandwidth = m.find() ? number(m.group(1)) : Long.MAX_VALUE - 1;
            } else if (bandwidth >= 0 && !line.startsWith("#")) {
                if (bandwidth < least) {
                    least = bandwidth;
                    chosen = master.base().resolve(line).toString();
                }
                bandwidth = -1;
            }
        }
        if (chosen == null) throw new IOException("playlist without a usable variant");
        return chosen;
    }

    private static long number(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void join(String url, OutputStream out) throws IOException, InterruptedException {
        var playlist = read(url);
        String media = url;
        if (playlist.lines().stream().anyMatch(l -> l.startsWith("#EXT-X-STREAM-INF"))) {
            media = smallest(playlist);
            playlist = read(media);
        }
        long next = -1;
        String header = null;
        long progressed = System.nanoTime();
        while (true) {
            long sequence = 0;
            long target = 2;
            var segments = new ArrayList<String>();
            String map = null;
            for (String line : playlist.lines()) {
                if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    sequence = number(line.substring(line.indexOf(':') + 1));
                } else if (line.startsWith("#EXT-X-TARGETDURATION:")) {
                    target = number(line.substring(line.indexOf(':') + 1));
                } else if (line.startsWith("#EXT-X-MAP")) {
                    var m = MAP.matcher(line);
                    if (!m.matches()) throw new IOException("unsupported initialization section");
                    map = playlist.base().resolve(m.group(1)).toString();
                } else if (!line.startsWith("#")) {
                    segments.add(playlist.base().resolve(line).toString());
                }
            }
            boolean ended = playlist.lines().contains("#EXT-X-ENDLIST");
            // a live stream is joined near its end; a restarted numbering starts over there
            if (next < 0 || next > sequence + segments.size()) {
                next = sequence + (ended ? 0 : Math.max(0, segments.size() - 3));
            }
            next = Math.max(next, sequence);
            if (map != null && !map.equals(header)) {
                send(map, out);
                header = map;
            }
            for (; next < sequence + segments.size(); next++) {
                send(segments.get((int) (next - sequence)), out);
                progressed = System.nanoTime();
            }
            if (ended) return;
            if (System.nanoTime() - progressed > idle.toNanos() + TimeUnit.SECONDS.toNanos(2 * target)) {
                throw new IOException("the source stopped");
            }
            Thread.sleep(Math.max(500, Math.min(5000, target * 500)));
            playlist = read(media);
        }
    }

    private void send(String url, OutputStream out) throws IOException, InterruptedException {
        var segment = fetcher.fetch(url, SEGMENT_LIMIT, SEGMENT_TIME);
        if (segment.truncated()) throw new IOException("segment incomplete or too large");
        out.write(segment.body());
        out.flush();
    }
}
