package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Measures a stream. For HLS, every URI a player would request (variants, segments, maps)
 * must be authorized, and any encryption is treated as "requires authorization".
 */
public final class Prober {

    /** @param refused the host the owner would have to authorize for this stream, else null */
    public record Measurement(boolean ok, String reason, double kilobytesPerSecond, long delayMillis, int height,
                              String codec, String refused) {
        static Measurement fail(String reason) { return fail(reason, null); }

        static Measurement fail(String reason, String refused) {
            return new Measurement(false, reason, 0, -1, 0, "", refused);
        }
    }

    private static final Pattern HEIGHT = Pattern.compile("(?m)^height=(\\d{1,5})\\s*$");
    private static final Pattern CODEC = Pattern.compile("(?m)^codec_name=([\\w-]+)\\s*$");
    private static final int PLAYLIST_LIMIT = 1024 * 1024;
    private static final int SAMPLE_LIMIT = 2 * 1024 * 1024;
    private static final Pattern RESOLUTION = Pattern.compile("RESOLUTION=\\d+x(\\d+)");
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("URI=\"([^\"]*)\"");

    private static final Pattern DURATION = Pattern.compile("#EXTINF:\\s*(\\d+(?:\\.\\d+)?)");
    private static final int PLACEHOLDER_SECONDS = 120;

    private final SafeFetcher fetcher;
    private final Duration timeout;
    private final String ffprobe;
    private volatile boolean inspectionFailed;

    private record Media(int height, String codec) {
        static final Media UNKNOWN = new Media(0, "");
    }

    public Prober(SafeFetcher fetcher, Duration timeout, String ffprobe) {
        this.fetcher = fetcher;
        this.timeout = timeout;
        this.ffprobe = ffprobe;
    }

    /** False once ffprobe could not be started. */
    public boolean inspectionAvailable() {
        return !inspectionFailed;
    }

    public Measurement probe(String url) throws InterruptedException {
        try {
            if (Restreamer.handles(url)) return probeLive(url);
            var first = fetcher.fetch(url, SAMPLE_LIMIT, timeout);
            if (!isPlaylist(first.body())) {
                // DASH manifests and web pages may carry DRM we do not inspect
                return looksLikeMarkup(first.body()) ? Measurement.fail("unsupported_format") : speed(first, 0);
            }
            return probeHls(first);
        } catch (SafeFetcher.Denied e) {
            // only a missing or lapsed grant is something the owner can change by authorizing the host
            boolean grantable = "no_grant".equals(e.getMessage()) || "grant_expired".equals(e.getMessage());
            return Measurement.fail(e.getMessage(), grantable ? e.host() : null);
        } catch (IOException | IllegalArgumentException e) {
            return Measurement.fail("unreachable");
        }
    }

    private Measurement probeHls(SafeFetcher.Result playlist) throws IOException, InterruptedException {
        int height = 0;
        if (playlist.truncated() || playlist.body().length > PLAYLIST_LIMIT) return Measurement.fail("playlist_too_large");
        String text = new String(playlist.body(), StandardCharsets.UTF_8);
        URI base = playlist.finalUri();
        if (text.contains("#EXT-X-STREAM-INF")) {
            var variants = checkUris(text, base);
            if (variants.isEmpty()) return Measurement.fail("empty_playlist");
            var matcher = RESOLUTION.matcher(text);
            while (matcher.find()) height = Math.max(height, number(matcher.group(1)));
            // every variant is inspected: a player may pick any of them
            List<String> segments = List.of();
            for (String variant : variants.stream().distinct().toList()) {
                var media = fetcher.fetch(variant, PLAYLIST_LIMIT, timeout);
                if (media.truncated() || !isPlaylist(media.body())) return Measurement.fail("invalid_variant");
                String body = new String(media.body(), StandardCharsets.UTF_8);
                if (body.contains("#EXT-X-STREAM-INF")) return Measurement.fail("nested_master");
                var checked = checkUris(body, media.finalUri());
                if (checked.isEmpty()) return Measurement.fail("empty_playlist");
                if (isPlaceholderLoop(body)) return Measurement.fail("placeholder_loop");
                segments = checked;
            }
            return speed(fetcher.fetch(segments.getLast(), SAMPLE_LIMIT, timeout), height);
        }
        var segments = checkUris(text, base);
        if (segments.isEmpty()) return Measurement.fail("empty_playlist");
        if (isPlaceholderLoop(text)) return Measurement.fail("placeholder_loop");
        return speed(fetcher.fetch(segments.getLast(), SAMPLE_LIMIT, timeout), height);
    }

    /** A finished playlist this short is a "no signal" or advert clip, not a live channel. */
    private static boolean isPlaceholderLoop(String playlist) {
        if (!playlist.contains("#EXT-X-ENDLIST")) return false;
        var matcher = DURATION.matcher(playlist);
        double seconds = 0;
        while (matcher.find()) {
            try {
                seconds += Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException malformed) {
                return false; // unknown length: not proof of a placeholder
            }
        }
        return seconds < PLACEHOLDER_SECONDS;
    }

    /** Rejects encryption, authorizes all referenced URIs and returns the ones on their own lines. */
    private List<String> checkUris(String text, URI base) throws IOException {
        var lines = new ArrayList<String>();
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("#")) {
                if ((line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-SESSION-KEY"))
                        && !line.matches(".*[:,]METHOD=NONE(,.*)?")) {
                    throw new SafeFetcher.Denied("encrypted");
                }
                var attribute = URI_ATTRIBUTE.matcher(line);
                while (attribute.find()) fetcher.authorize(base.resolve(attribute.group(1)).toString());
            } else {
                String resolved = base.resolve(line).toString();
                fetcher.authorize(resolved);
                lines.add(resolved);
            }
        }
        return lines;
    }

    private static boolean looksLikeMarkup(byte[] body) {
        String head = new String(body, 0, Math.min(body.length, 64), StandardCharsets.UTF_8).replace("\uFEFF", "");
        return head.stripLeading().startsWith("<");
    }

    private static boolean isPlaylist(byte[] body) {
        return new String(body, 0, Math.min(body.length, 16), StandardCharsets.UTF_8).replace("\uFEFF", "").startsWith("#EXTM3U");
    }

    private Measurement speed(SafeFetcher.Result result, int declaredHeight) throws InterruptedException {
        if (result.body().length < 1024) return Measurement.fail("too_little_data");
        double kbps = result.body().length / 1024.0 / (result.millisTotal() / 1000.0);
        var media = inspect(result.body());
        int height = media.height() > 0 ? media.height() : declaredHeight;
        return new Measurement(true, "ok", kbps, result.millisToHeaders(), height, media.codec(), null);
    }

    /**
     * ffprobe only sees bytes that were already fetched through authorization: the protocol
     * whitelist stops a crafted sample from making it open the network or local files.
     */
    private Media inspect(byte[] sample) throws InterruptedException {
        Process process;
        try {
            process = new ProcessBuilder(ffprobe, "-v", "error", "-protocol_whitelist", "pipe",
                    "-select_streams", "v:0", "-show_entries", "stream=codec_name,height",
                    "-of", "default=nw=1", "pipe:0")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            inspectionFailed = true;
            return Media.UNKNOWN;
        }
        inspectionFailed = false;
        // written on another thread so that a stuck ffprobe cannot block past the timeout
        Thread.ofVirtual().start(() -> {
            try (var in = process.getOutputStream()) {
                in.write(sample);
            } catch (IOException ignored) {
                // ffprobe stops reading once it has what it needs
            }
        });
        try {
            return read(process);
        } catch (IOException e) {
            return Media.UNKNOWN;
        } finally {
            process.destroyForcibly();
        }
    }

    /** @return UNKNOWN unless the process ended successfully in time */
    private Media read(Process process) throws IOException, InterruptedException {
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS) || process.exitValue() != 0) {
            return Media.UNKNOWN;
        }
        return parse(new String(process.getInputStream().readNBytes(4096), StandardCharsets.UTF_8));
    }

    /** 0, which means unknown, for a number too large to be a picture height. */
    private static int number(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Media parse(String output) {
        var height = HEIGHT.matcher(output);
        var codec = CODEC.matcher(output);
        return new Media(height.find() ? number(height.group(1)) : 0, codec.find() ? codec.group(1) : "");
    }

    /** RTSP and RTMP cannot be sampled over the fetcher, so ffprobe connects itself (home devices only). */
    private Measurement probeLive(String url) throws IOException, InterruptedException {
        fetcher.authorize(url);
        long started = System.nanoTime();
        var command = new ArrayList<>(List.of(ffprobe, "-v", "error"));
        command.addAll(Restreamer.inputOptions(url));
        command.addAll(List.of("-select_streams", "v:0", "-show_entries", "stream=codec_name,height",
                "-of", "default=nw=1", url));
        var process = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) return Measurement.fail("timeout");
            var media = process.exitValue() == 0
                    ? parse(new String(process.getInputStream().readNBytes(4096), StandardCharsets.UTF_8))
                    : Media.UNKNOWN;
            if (media.height() == 0) return Measurement.fail("unreachable");
            return new Measurement(true, "ok", 0, (System.nanoTime() - started) / 1_000_000,
                    media.height(), media.codec(), null);
        } finally {
            process.destroyForcibly();
        }
    }
}
