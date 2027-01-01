package app.mediaflow.core;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** A token bucket per client, so that one looping player cannot starve the others. */
public final class RateLimiter {

    private static final int CLIENTS = 2000;

    private record Bucket(double tokens, Instant at) {}

    private final Clock clock;
    private final Map<String, Bucket> buckets = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bucket> eldest) {
            return size() > CLIENTS;
        }
    };

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** @return 0 if the request may proceed, else the seconds to wait */
    public synchronized long acquire(String client, int perMinute) {
        Instant now = clock.instant();
        var bucket = buckets.get(client);
        double perMilli = perMinute / 60_000.0;
        double tokens = bucket == null ? perMinute : Math.min(perMinute,
                bucket.tokens() + Math.max(0, now.toEpochMilli() - bucket.at().toEpochMilli()) * perMilli);
        if (tokens >= 1) {
            buckets.put(client, new Bucket(tokens - 1, now));
            return 0;
        }
        buckets.put(client, new Bucket(tokens, now));
        return Math.max(1, (long) Math.ceil((1 - tokens) / perMilli / 1000));
    }
}
