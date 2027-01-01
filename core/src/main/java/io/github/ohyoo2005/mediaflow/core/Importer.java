package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;

/** Shows what a list contains, so the owner can decide what to authorize and keep. */
public final class Importer {

    /** @param hosts where its streams are, in order of appearance */
    public record Channel(String group, String name, int streams, List<String> hosts) {}

    /** @param lan looks like a device in the home network */
    public record Host(String host, int streams, boolean lan) {}

    public record Preview(List<Channel> channels, List<Host> hosts, List<String> guides) {}

    public static final int LIMIT = 5 * 1024 * 1024;
    private static final int CHANNELS = ManagedConfig.LIMIT;
    private static final String GENRE = ",#genre#";

    private Importer() {}

    public static Preview preview(String content) {
        if (content.getBytes(StandardCharsets.UTF_8).length > LIMIT) {
            throw new IllegalArgumentException("the list is larger than 5 MB");
        }
        var groups = groups(content);
        var channels = new LinkedHashMap<String, Channel>();
        var hosts = new LinkedHashMap<String, Integer>();
        for (var entry : SourceParser.parse(content, "import")) {
            URI uri;
            try {
                uri = URI.create(entry.url());
            } catch (IllegalArgumentException e) {
                continue;
            }
            // addresses the policy would refuse anyway are not offered
            if (uri.getHost() == null || uri.getRawUserInfo() != null) continue;
            String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
            hosts.merge(host, 1, Integer::sum);
            String name = entry.name().replaceAll("\\p{Cntrl}", " ").strip();
            if (!fits(name)) continue;
            // names the configuration treats as one channel are one channel here too
            String key = ChannelCatalog.normalize(name);
            if (channels.size() < CHANNELS || channels.containsKey(key)) {
                String group = groups.getOrDefault(name, "未分组");
                channels.merge(key, new Channel(fits(group) ? group : "未分组", name, 1, List.of(host)),
                        (first, one) -> new Channel(first.group(), first.name(), first.streams() + 1,
                                Stream.concat(first.hosts().stream(), one.hosts().stream()).distinct().toList()));
            }
        }
        if (channels.isEmpty()) throw new IllegalArgumentException("no channels were found in the list");
        return new Preview(List.copyOf(channels.values()),
                hosts.entrySet().stream().map(e -> new Host(e.getKey(), e.getValue(), isHome(e.getKey()))).toList(),
                SourceParser.guides(content));
    }

    private static boolean fits(String text) {
        return !text.isBlank() && text.length() <= 128 && text.chars().noneMatch(Character::isISOControl);
    }

    private static final String SCHEME = "import:";

    /** Keeps an uploaded list in the data directory. @return the source location naming it */
    public static String store(Path data, String content) throws IOException {
        preview(content);
        String id = Ids.of(content);
        AtomicFiles.write(data.resolve("imports").resolve(id + ".m3u"), content);
        return SCHEME + id;
    }

    static boolean isStored(String location) {
        return location.startsWith(SCHEME);
    }

    static boolean validStored(String location) {
        return location.matches(SCHEME + "[0-9a-f]{16,64}");
    }

    /** The name is checked, so a location can never reach outside the upload directory. */
    static Path resolve(Path data, String location) throws IOException {
        if (!validStored(location)) throw new IOException("not an uploaded list");
        return data.resolve("imports").resolve(location.substring(SCHEME.length()) + ".m3u");
    }

    /** Group per channel name, from group-title attributes or "name,#genre#" lines. */
    private static java.util.Map<String, String> groups(String content) {
        var groups = new java.util.HashMap<String, String>();
        String section = null;
        String title = null;
        for (String raw : content.replace("\uFEFF", "").split("\\R")) {
            String line = raw.strip();
            if (line.endsWith(GENRE)) {
                section = line.substring(0, line.length() - GENRE.length());
            } else if (line.startsWith("#EXTINF")) {
                int at = line.indexOf("group-title=\"");
                title = at < 0 ? null : line.substring(at + 13, Math.max(at + 13, line.indexOf('"', at + 13)));
                var entry = SourceParser.parse(line + "\nhttp://x", "g");
                if (!entry.isEmpty() && title != null && !title.isBlank()) {
                    groups.putIfAbsent(entry.getFirst().name(), title);
                }
            } else if (section != null && line.contains(",") && line.contains("://")) {
                groups.putIfAbsent(line.substring(0, line.indexOf(',')).strip(), section);
            }
        }
        return groups;
    }

    /** Only literal and local names: no lookups of public hosts while previewing. */
    public static boolean isHome(String host) {
        // a name without a dot (nas, router) only resolves inside the home network
        if (host.endsWith(".local") || host.endsWith(".lan") || !host.contains(".") && !host.startsWith("[")) return true;
        if (!host.matches("[0-9.]+") && !host.startsWith("[")) return false;
        try {
            InetAddress address = InetAddress.getByName(host);
            return address.isSiteLocalAddress() || address.isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** @param location a web address, or what {@link #store} returned */
    public static String read(Path data, String location, boolean lan) throws IOException, InterruptedException {
        return isStored(location) ? Files.readString(resolve(data, location), StandardCharsets.UTF_8)
                : fetch(location, lan);
    }

    /**
     * Reads a list before it has been added: the owner has just named this one host.
     *
     * @param lan the owner says it is a device in the home network
     */
    public static String fetch(String url, boolean lan) throws IOException, InterruptedException {
        URI uri = URI.create(url.strip());
        if (uri.getScheme() == null || !uri.getScheme().matches("(?i)https?") || uri.getHost() == null) {
            throw new IllegalArgumentException("an http or https address is required");
        }
        var grant = new AuthorizationPolicy.Grant("import", uri.getHost(), null, "import preview", null, lan);
        var policy = new AuthorizationPolicy(List.of(grant), new ArrayList<>(), Clock.systemUTC());
        try (var fetcher = new SafeFetcher(policy)) {
            var result = fetcher.fetch(url, LIMIT, Duration.ofSeconds(30));
            if (result.truncated()) throw new IOException("the list is incomplete or larger than 5 MB");
            return new String(result.body(), StandardCharsets.UTF_8);
        }
    }
}
