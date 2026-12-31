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
        for (var line : health.order(lines, IptvEngine.Stream::url)) {
            try {
                var answer = line(line, smooth);
                if (answer.media() == null) {
                    // a restream is started now, so that the next line can be tried if it cannot run
                    if (answer.restream().endsWith(SMOOTH) || segments(line, false) != null) return answer;
                    health.failed(line.url());
                    continue;
                }
                if (!health.stale(line.url(), answer.media().body())) return answer;
                health.failed(line.url());
                // better a playlist that stands still than none, if nothing else turns up
                if (lines.size() == 1) return answer;
            } catch (SafeFetcher.Denied denied) {
                last = denied;
            } catch (IOException e) {
                health.failed(line.url());
                last = e;
            }
        }
        throw last;
    }

    /** One particular line, for players that do their own switching. A restream starts when asked for. */
    public Answer line(IptvEngine.Stream stream, boolean smooth) throws IOException, InterruptedException {
        String name = key.apply(stream);
        // a transcoder that is missing, full or failing must not take away the picture that works without it
        if (smooth && restreamer.openSmooth(name + SMOOTH, stream.url(), relay.apply(name + SMOOTH)) != null) {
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
