package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Lets a browser play HLS through this service: playlists are rewritten so that every further request
 * comes back here, where the address is authorized again. Only addresses handed out this way exist.
 */
public final class PlaybackProxy {

    public record Media(String type, byte[] body) {}

    private static final String PLAYLIST = "application/vnd.apple.mpegurl";
    private static final int LIMIT = 32 * 1024 * 1024;
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("URI=\"([^\"]*)\"");

    private final SafeFetcher fetcher;
    private final String prefix;
    private final SecretKeySpec secret;
    private final Map<String, String> targets;

    /** @param prefix the path under which {@link #resource} is served */
    public PlaybackProxy(SafeFetcher fetcher, String prefix, int capacity) {
        this.fetcher = fetcher;
        this.prefix = prefix;
        var key = new byte[32];
        new SecureRandom().nextBytes(key);
        this.secret = new SecretKeySpec(key, "HmacSHA256");
        this.targets = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > capacity;
            }
        };
    }

    /** @return empty if the address is not an HLS playlist */
    public Optional<Media> open(String url) throws IOException, InterruptedException {
        // the start is enough to tell, and a live transport stream would never end
        try (InputStream in = fetcher.open(url)) {
            if (!isPlaylist(in.readNBytes(16))) return Optional.empty();
        }
        return Optional.of(playlist(fetcher.fetch(url, LIMIT, Duration.ofSeconds(20))));
    }

    /** @return empty for a token this run never handed out, or has forgotten */
    public Optional<Media> resource(String token) throws IOException, InterruptedException {
        String url;
        synchronized (targets) {
            url = targets.get(token);
        }
        if (url == null) return Optional.empty();
        var result = fetcher.fetch(url, LIMIT, Duration.ofSeconds(20));
        if (isPlaylist(result.body())) return Optional.of(playlist(result));
        if (result.truncated()) throw new IOException("segment incomplete or too large");
        String path = result.finalUri().getPath();
        String type = path.endsWith(".m4s") || path.endsWith(".mp4") ? "video/mp4"
                : path.endsWith(".aac") ? "audio/aac" : path.endsWith(".vtt") ? "text/vtt" : "video/mp2t";
        return Optional.of(new Media(type, result.body()));
    }

    private static boolean isPlaylist(byte[] body) {
        return new String(body, 0, Math.min(body.length, 16), StandardCharsets.UTF_8)
                .replace("\uFEFF", "").startsWith("#EXTM3U");
    }

    private Media playlist(SafeFetcher.Result result) throws IOException {
        if (result.truncated()) throw new IOException("playlist incomplete or too large");
        URI base = result.finalUri();
        var out = new StringBuilder();
        for (String raw : new String(result.body(), StandardCharsets.UTF_8).split("\\R")) {
            String line = raw.strip();
            if ((line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-SESSION-KEY"))
                    && !line.matches(".*[:,]METHOD=NONE(,.*)?")) {
                throw new SafeFetcher.Denied("encrypted");
            }
            if (line.startsWith("#")) {
                var attribute = URI_ATTRIBUTE.matcher(line);
                var rewritten = new StringBuilder();
                while (attribute.find()) {
                    attribute.appendReplacement(rewritten, java.util.regex.Matcher.quoteReplacement(
                            "URI=\"" + handOut(base, attribute.group(1)) + "\""));
                }
                attribute.appendTail(rewritten);
                out.append(rewritten);
            } else if (!line.isEmpty()) {
                out.append(handOut(base, line));
            }
            out.append('\n');
        }
        return new Media(PLAYLIST, out.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String handOut(URI base, String reference) throws IOException {
        String url;
        try {
            url = base.resolve(reference).toString();
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid address in playlist", e);
        }
        fetcher.authorize(url);
        String token;
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            token = HexFormat.of().formatHex(mac.doFinal(url.getBytes(StandardCharsets.UTF_8)), 0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        synchronized (targets) {
            targets.put(token, url);
        }
        return prefix + token;
    }
}
