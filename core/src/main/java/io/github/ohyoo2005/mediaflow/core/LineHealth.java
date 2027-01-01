package io.github.ohyoo2005.mediaflow.core;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** What playback has taught about the lines of a channel. A bad line cools down, it is never removed. */
public final class LineHealth {

    private static final long FIRST_PAUSE = 5_000;
    private static final long LONGEST_PAUSE = 300_000;
    private static final long STALE_AFTER = 30_000;
    /** Longer than this between two looks means nobody was watching. */
    private static final long WATCHING = 45_000;

    private record Penalty(int count, long until) {}

    private record Seen(int hash, long since, long last) {}

    private final Clock clock;
    private static final int REMEMBERED = 5000;

    private final Map<String, Penalty> penalties = bounded();
    private final Map<String, Seen> seen = bounded();

    /** Addresses with changing tokens must not accumulate for ever. */
    private static <V> Map<String, V> bounded() {
        return new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > REMEMBERED;
            }
        };
    }

    public LineHealth(Clock clock) {
        this.clock = clock;
    }

    public synchronized void failed(String url) {
        var previous = penalties.get(url);
        int count = previous == null ? 1 : previous.count() + 1;
        long pause = Math.min(LONGEST_PAUSE, FIRST_PAUSE << Math.min(count - 1, 10));
        penalties.put(url, new Penalty(count, clock.millis() + pause));
        seen.remove(url);
    }

    /** What plays is forgiven: an old hiccup must not count for ever. */
    public synchronized void succeeded(String url) {
        penalties.remove(url);
    }

    /** Ranked order, with cooling lines last, soonest due first. */
    public synchronized <T> List<T> order(List<T> lines, Function<T, String> url) {
        long now = clock.millis();
        return lines.stream().sorted(Comparator.comparingLong(line -> {
            var penalty = penalties.get(url.apply(line));
            return penalty == null || penalty.until() <= now ? 0 : penalty.until();
        })).toList();
    }

    /** Counts a standing playlist against its line, as one step. */
    public synchronized void failIfStale(String playlistUrl, String line, byte[] playlist) {
        if (stale(playlistUrl, playlist)) {
            failed(line);
            seen.remove(playlistUrl); // counted once; it has another 30 seconds to move
        }
    }

    /** True for a live media playlist that has not moved while someone kept asking for it. */
    public synchronized boolean stale(String url, byte[] playlist) {
        String text = new String(playlist, StandardCharsets.UTF_8);
        if (!text.contains("#EXTINF") || text.contains("#EXT-X-ENDLIST")) return false;
        long now = clock.millis();
        int hash = Arrays.hashCode(playlist);
        var previous = seen.get(url);
        boolean unchanged = previous != null && previous.hash() == hash && now - previous.last() <= WATCHING;
        long since = unchanged ? previous.since() : now;
        seen.put(url, new Seen(hash, since, now));
        return now - since > STALE_AFTER;
    }
}
