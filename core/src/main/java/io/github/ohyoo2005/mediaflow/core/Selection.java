package io.github.ohyoo2005.mediaflow.core;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** How candidates are filtered and ordered. Unknown media properties never exclude a stream. */
public record Selection(List<String> sortBy, Map<Integer, Double> minSpeedByHeight, int minHeight, int maxHeight,
                        Set<String> excludedCodecs, List<String> pinned, Mode mode) {

    public enum Mode { FULL, QUICK }

    public static Selection defaults() {
        return new Selection(List.of("success", "resolution", "speed"), Map.of(), 0, 0, Set.of(), List.of(), Mode.FULL);
    }
}
