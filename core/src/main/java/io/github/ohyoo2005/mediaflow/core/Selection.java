package io.github.ohyoo2005.mediaflow.core;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** How candidates are filtered and ordered. Unknown media properties never exclude a stream. */
public record Selection(List<String> sortBy, Map<Integer, Double> minSpeedByHeight, int minHeight, int maxHeight,
                        Set<String> excludedCodecs, List<String> pinned, Mode mode) {

    public enum Mode { FULL, QUICK }

    private static final Set<String> SORT_KEYS = Set.of("success", "resolution", "speed", "delay", "ipv4", "ipv6");

    public Selection {
        sortBy = sortBy.stream().map(k -> k.strip().toLowerCase(Locale.ROOT)).toList();
        if (sortBy.isEmpty() || !SORT_KEYS.containsAll(sortBy)) {
            throw new IllegalArgumentException("mediaflow.sort-by must only contain " + SORT_KEYS + ": " + sortBy);
        }
        if (minHeight < 0 || maxHeight < 0 || (maxHeight > 0 && maxHeight < minHeight)) {
            throw new IllegalArgumentException("mediaflow.max-height must be 0 or at least min-height");
        }
        if (minSpeedByHeight.values().stream().anyMatch(v -> v == null || v < 0)) {
            throw new IllegalArgumentException("mediaflow.min-speed-by-height values must not be negative");
        }
        minSpeedByHeight = Map.copyOf(minSpeedByHeight);
        excludedCodecs = excludedCodecs.stream().map(c -> c.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        pinned = pinned.stream().filter(p -> !p.isBlank()).toList();
    }

    boolean isPinned(String url) {
        return pinned.stream().anyMatch(url::startsWith);
    }

    /** @return why a measured stream is unwanted, or null */
    String rejection(Prober.Measurement m, double defaultSpeed) {
        int height = m.height();
        if (height > 0 && (height < minHeight || (maxHeight > 0 && height > maxHeight))) {
            return "resolution_out_of_range";
        }
        if (excludedCodecs.contains(m.codec())) return "codec_excluded";
        double required = minSpeedByHeight.entrySet().stream()
                .filter(e -> e.getKey() <= height)
                .max(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .orElse(defaultSpeed);
        // zero speed means "not measured" (RTSP)
        return m.kilobytesPerSecond() > 0 && m.kilobytesPerSecond() < required ? "too_slow" : null;
    }

    public static Selection defaults() {
        return new Selection(List.of("success", "resolution", "speed"), Map.of(), 0, 0, Set.of(), List.of(), Mode.FULL);
    }
}
