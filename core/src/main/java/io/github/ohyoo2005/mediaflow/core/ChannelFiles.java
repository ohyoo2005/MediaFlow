package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Plain-text channel template and alias lists. */
public final class ChannelFiles {

    private static final String UNGROUPED = "其他";

    private ChannelFiles() {}

    public static Map<String, List<String>> template(Path file) throws IOException {
        var groups = new LinkedHashMap<String, List<String>>();
        String group = UNGROUPED;
        for (String line : lines(file)) {
            int comma = line.indexOf(',');
            if (comma >= 0 && line.substring(comma + 1).strip().equals("#genre#")) {
                group = line.substring(0, comma).strip();
            } else {
                String name = comma < 0 ? line : line.substring(0, comma).strip();
                if (!name.isEmpty()) groups.computeIfAbsent(group, k -> new ArrayList<>()).add(name);
            }
        }
        return groups;
    }

    public static Map<String, List<String>> aliases(Path file) throws IOException {
        var aliases = new LinkedHashMap<String, List<String>>();
        for (String line : lines(file)) {
            var parts = line.split(",");
            for (int i = 1; i < parts.length; i++) {
                if (!parts[i].isBlank()) {
                    aliases.computeIfAbsent(parts[0].strip(), k -> new ArrayList<>()).add(parts[i].strip());
                }
            }
        }
        return aliases;
    }

    private static List<String> lines(Path file) throws IOException {
        return AtomicFiles.readLenient(file).stream()
                .map(l -> l.replace("\uFEFF", "").strip())
                .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                .toList();
    }
}
