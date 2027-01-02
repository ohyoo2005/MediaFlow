package app.mediaflow.core;

import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What was added through the management API, on top of the configuration file.
 *
 * @param ignored names the owner removed, which followed sources must not bring back
 */
public record ManagedConfig(long revision, List<AuthorizationPolicy.Grant> grants, List<IptvEngine.Source> sources,
                            List<Channel> channels, List<String> ignored) {

    public record Channel(String group, String name, List<String> aliases) {}

    public ManagedConfig(long revision, List<AuthorizationPolicy.Grant> grants, List<IptvEngine.Source> sources,
                         List<Channel> channels) {
        this(revision, grants, sources, channels, List.of());
    }

    public static ManagedConfig empty() {
        return new ManagedConfig(0, List.of(), List.of(), List.of());
    }

    /** Of each kind: well above the largest public lists, still small enough to keep in memory. */
    public static final int LIMIT = 5000;

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern HOST = Pattern.compile("(\\*\\.)?[A-Za-z0-9.-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}]");
    private static final Pattern WEB = Pattern.compile("(?i)https?://[^\\s]{1,2000}");

    /** @throws IllegalArgumentException naming the offending field */
    public void validate() {
        limit("grants", grants, LIMIT);
        limit("sources", sources, LIMIT);
        limit("channels", channels, LIMIT);
        limit("ignored", ignored, LIMIT);
        ignored.forEach(name -> text("ignored", name));
        unique("grants.id", grants.stream().map(AuthorizationPolicy.Grant::id).toList());
        unique("sources.id", sources.stream().map(IptvEngine.Source::id).toList());
        unique("channels.name", channels.stream().map(c -> ChannelCatalog.normalize(text("channels.name", c.name())))
                .toList());
        for (var grant : grants) {
            require(ID.matcher(grant.id()).matches(), "grants.id");
            require(HOST.matcher(grant.host()).matches(), "grants.host");
            String prefix = grant.pathPrefix();
            require(prefix == null || prefix.isEmpty() || (prefix.startsWith("/") && clean(prefix, 500)),
                    "grants.pathPrefix");
            require(clean(grant.basis(), 500), "grants.basis");
        }
        for (var source : sources) {
            require(source.id() != null && ID.matcher(source.id()).matches(), "sources.id");
            // web addresses and uploads only: a local path here would let the API read files on the server
            require(source.location() != null && (WEB.matcher(source.location()).matches()
                    || Importer.validStored(source.location())), "sources.location");
            require(source.userAgent() == null || source.userAgent().matches("[ -~]{0,200}"), "sources.userAgent");
        }
        for (var channel : channels) {
            text("channels.group", channel.group());
            require(channel.aliases() != null && channel.aliases().size() <= 50, "channels.aliases");
            for (String alias : channel.aliases()) {
                text("channels.aliases", alias);
                // patterns supplied at run time could backtrack without end
                require(!alias.startsWith("re:") && !alias.contains(","), "channels.aliases");
            }
        }
    }

    private static boolean clean(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static String text(String field, String value) {
        require(clean(value, 128), field);
        return value;
    }

    private static void require(boolean valid, String field) {
        if (!valid) throw new IllegalArgumentException("invalid " + field);
    }

    private static void limit(String field, List<?> list, int max) {
        require(list != null && list.size() <= max, field + " (at most " + max + ")");
    }

    private static void unique(String field, List<String> values) {
        require(new HashSet<>(values).size() == values.size(), field + " (duplicate)");
    }
}
