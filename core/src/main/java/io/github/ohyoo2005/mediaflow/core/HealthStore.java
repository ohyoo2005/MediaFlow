package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Recent results per URL: used for ranking and for backing off dead streams. */
public final class HealthStore {

    /** @param history newest last, '1' success and '0' failure */
    public record Health(String history, double kilobytesPerSecond, int height, long frozenUntil) {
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
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] p = line.split("\t");
            if (p.length != 5) continue;
            try {
                entries.put(p[0], new Health(p[1], Double.parseDouble(p[2]), Integer.parseInt(p[3]), Long.parseLong(p[4])));
            } catch (NumberFormatException ignored) {
                // a damaged line only loses history
            }
        }
    }

    public boolean isFrozen(String url) {
        var health = entries.get(url);
        return health != null && health.frozenUntil() > clock.millis();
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
            return new Health(history, speed, height, frozen);
        });
    }

    public synchronized void save(Set<String> keep) throws IOException {
        entries.keySet().retainAll(keep);
        var lines = new ArrayList<String>();
        entries.forEach((url, h) -> lines.add(String.join("\t", url, h.history(),
                Double.toString(h.kilobytesPerSecond()), Integer.toString(h.height()), Long.toString(h.frozenUntil()))));
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temp, lines, StandardCharsets.UTF_8);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
