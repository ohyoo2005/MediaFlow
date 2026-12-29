package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Recent results per URL: used for ranking and for backing off dead streams. */
public final class HealthStore {

    /** @param history newest last, '1' success and '0' failure */
    public record Health(String history, double kilobytesPerSecond, int height, long frozenUntil,
                         long delayMillis) {
        public double successRate() {
            return history.isEmpty() ? 0 : history.chars().filter(c -> c == '1').count() / (double) history.length();
        }
    }

    private static final int WINDOW = 10;
    private final Map<String, Health> entries = new ConcurrentHashMap<>();
    private final Path file;
    private final Clock clock;

    public HealthStore(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        if (!Files.exists(file)) return;
        for (String line : AtomicFiles.readLenient(file)) {
            String[] p = line.split("\t");
            if (p.length != 5 && p.length != 6) continue; // 5: written before delay was recorded
            try {
                entries.put(p[0], new Health(p[1], Double.parseDouble(p[2]), Integer.parseInt(p[3]), Long.parseLong(p[4]),
                        p.length == 6 ? Long.parseLong(p[5]) : -1));
            } catch (NumberFormatException ignored) {
                // a damaged line only loses history
            }
        }
    }

    public boolean isFrozen(String url) {
        var health = entries.get(url);
        return health != null && health.frozenUntil() > clock.millis();
    }

    /** Success rate so far; unknown URLs rank between proven and failing ones. */
    double expectation(String url) {
        var health = entries.get(url);
        return health == null ? 0.5 : health.successRate();
    }

    public Health record(String url, Prober.Measurement m) {
        return entries.compute(url, (key, old) -> {
            String history = (old == null ? "" : old.history()) + (m.ok() ? "1" : "0");
            if (history.length() > WINDOW) history = history.substring(history.length() - WINDOW);
            int failures = history.length() - 1 - history.lastIndexOf('1');
            long frozen = failures >= 3
                    ? clock.millis() + Math.min(Duration.ofHours(24).toMillis(), Duration.ofMinutes(1L << failures).toMillis())
                    : 0;
            double speed = m.ok()
                    ? (old == null || old.kilobytesPerSecond() == 0 ? m.kilobytesPerSecond()
                       : old.kilobytesPerSecond() * 0.6 + m.kilobytesPerSecond() * 0.4)
                    : (old == null ? 0 : old.kilobytesPerSecond());
            int height = m.ok() ? m.height() : (old == null ? 0 : old.height());
            long delay = m.ok() ? m.delayMillis() : (old == null ? -1 : old.delayMillis());
            return new Health(history, speed, height, frozen, delay);
        });
    }

    /** @param keep URLs to retain, or null to prune nothing */
    public synchronized void save(Set<String> keep) throws IOException {
        if (keep != null) entries.keySet().retainAll(keep);
        var text = new StringBuilder();
        entries.forEach((url, h) -> text.append(String.join("\t", url, h.history(),
                Double.toString(h.kilobytesPerSecond()), Integer.toString(h.height()),
                Long.toString(h.frozenUntil()), Long.toString(h.delayMillis()))).append('\n'));
        AtomicFiles.write(file, text.toString());
    }
}
