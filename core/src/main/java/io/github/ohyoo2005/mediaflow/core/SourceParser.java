package io.github.ohyoo2005.mediaflow.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Parses M3U and "name,url" text lists. Entries that declare DRM or custom headers are dropped. */
public final class SourceParser {

    private static final Pattern TVG_NAME = Pattern.compile("tvg-name=\"([^\"]+)\"");
    private static final Pattern TVG_LOGO = Pattern.compile("tvg-logo=\"(https?://[^\"]+)\"");
    private static final Pattern ATTRIBUTE = Pattern.compile("[\\w-]+=\"[^\"]*\"");

    private SourceParser() {}

    private static final Pattern GUIDE = Pattern.compile("(?:x-tvg-url|url-tvg)=\"([^\"]+)\"");

    /** Guide addresses named in the list's header. */
    public static List<String> guides(String content) {
        String header = content.replace("\uFEFF", "").lines().findFirst().orElse("");
        var match = GUIDE.matcher(header);
        if (!header.startsWith("#EXTM3U") || !match.find()) return List.of();
        return java.util.Arrays.stream(match.group(1).split(",")).map(String::strip)
                .filter(u -> u.matches("(?i)^https?://.+")).limit(5).toList();
    }

    public static List<Entry> parse(String content, String sourceId) {
        var entries = new ArrayList<Entry>();
        String name = null;
        boolean protectedEntry = false;
        String logo = "";
        for (String raw : content.replace("\uFEFF", "").split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                var image = TVG_LOGO.matcher(line);
                logo = image.find() ? image.group(1) : "";
                var tvg = TVG_NAME.matcher(line);
                if (tvg.find()) {
                    name = tvg.group(1);
                } else {
                    String rest = ATTRIBUTE.matcher(line).replaceAll("");
                    int comma = rest.indexOf(',');
                    name = comma < 0 ? null : rest.substring(comma + 1).strip();
                }
            } else if (line.startsWith("#KODIPROP") || line.startsWith("#EXTVLCOPT") || line.startsWith("#EXTHTTP")) {
                protectedEntry = true;
            } else if (line.startsWith("#")) {
                continue;
            } else if (line.contains("://")) {
                String url = line;
                String entryName = name;
                int comma = line.indexOf(',');
                if (comma > 0 && comma < line.indexOf("://")) {
                    entryName = line.substring(0, comma).strip();
                    url = line.substring(comma + 1).strip();
                }
                // "|Header=..." and "$label" suffixes: headers mean the stream is gated
                if (url.contains("|")) protectedEntry = true;
                int dollar = url.lastIndexOf('$');
                if (dollar > 0) url = url.substring(0, dollar);
                if (!protectedEntry && entryName != null && !entryName.isBlank()) {
                    entries.add(new Entry(entryName, url, sourceId, logo));
                }
                name = null;
                logo = "";
                protectedEntry = false;
            }
        }
        return entries;
    }
}
