package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Turns "play this channel" into something every HLS player can follow: the best line that works right
 * now, passed through or repackaged, and a smaller transcode on request.
 */
public final class LivePlayback {

    /** Either a playlist to send, or the key of the restream to send the player to. */
    public record Answer(PlaybackProxy.Media media, String restream) {}

    /** Appended to a stream key to name its small transcode. */
    public static final String SMOOTH = "-sd";

    private static final java.time.Duration PATIENCE = java.time.Duration.ofSeconds(12);

    private final PlaybackProxy proxy;
    private final Restreamer restreamer;
    private final LineHealth health;
    private final Function<IptvEngine.Stream, String> key;
    private final UnaryOperator<String> relay;

    /** @param relay the loopback address FFmpeg reads an HTTP stream from, given its key */
    public LivePlayback(PlaybackProxy proxy, Restreamer restreamer, LineHealth health,
                        Function<IptvEngine.Stream, String> key, UnaryOperator<String> relay) {
        this.proxy = proxy;
        this.restreamer = restreamer;
        this.health = health;
        this.key = key;
        this.relay = relay;
    }

    /** @throws IOException when no line of the channel can be played */
    public Answer channel(List<IptvEngine.Stream> lines, boolean smooth) throws IOException, InterruptedException {
        IOException last = new IOException("no line can be played");
        Answer standing = null;
        for (var line : health.order(lines, IptvEngine.Stream::url)) {
            try {
                var answer = line(line, smooth);
                if (answer.media() != null) {
                    if (!health.stale(line.url(), answer.media().body())) return answer;
                    health.failed(line.url());
                    // better a playlist that stands still than none, if nothing else turns up
                    standing = standing == null ? answer : standing;
                } else if (answer.restream().endsWith(SMOOTH) || playable(line)) {
                    return answer;
                }
            } catch (SafeFetcher.Denied denied) {
                last = denied;
            } catch (IOException e) {
                health.failed(line.url());
                last = e;
            }
        }
        if (standing != null) return standing;
        throw last;
    }

    /** A restream is started now, so that the next line can be tried if it cannot run. */
    private boolean playable(IptvEngine.Stream line) throws IOException, InterruptedException {
        String name = key.apply(line);
        if (!restreamer.hasRoom(name)) return false; // busy here: nothing wrong with the line
        if (restreamer(line, name) != null && restreamer.awaitPlayable(name, PATIENCE)) {
            health.succeeded(line.url());
            return true;
        }
        health.failed(line.url());
        return false;
    }

    /** One particular line, for players that do their own switching. A restream starts when asked for. */
    public Answer line(IptvEngine.Stream stream, boolean smooth) throws IOException, InterruptedException {
        String name = key.apply(stream);
        // a transcoder that is missing, full or failing must not take away the picture that works without it
        if (smooth && restreamer.openSmooth(name + SMOOTH, stream.url(), relay.apply(name + SMOOTH)) != null
                && restreamer.awaitPlayable(name + SMOOTH, PATIENCE)) {
            return new Answer(null, name + SMOOTH);
        }
        if (!Restreamer.handles(stream.url())) {
            var hls = proxy.open(stream.url());
            if (hls.isPresent()) return new Answer(hls.get(), null);
        }
        return new Answer(null, name);
    }

    private java.nio.file.Path restreamer(IptvEngine.Stream stream, String name) throws IOException {
        return Restreamer.handles(stream.url()) ? restreamer.open(name, stream.url())
                : restreamer.openRelay(name, stream.url(), relay.apply(name));
    }

    /** The segments of a restream, started again if it has stopped; null while it cannot run. */
    public java.nio.file.Path segments(IptvEngine.Stream stream, boolean smooth)
            throws IOException, InterruptedException {
        String name = key.apply(stream);
        return smooth ? restreamer.openSmooth(name + SMOOTH, stream.url(), relay.apply(name + SMOOTH))
                : restreamer(stream, name);
    }
}
