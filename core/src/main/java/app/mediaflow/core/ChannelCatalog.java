package app.mediaflow.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/** The channels the household wants, plus aliases. Anything else is ignored. */
public final class ChannelCatalog {

    public record Channel(String id, String group, String name) {}

    private static final int REGEX_NAME_LIMIT = 128; // names come from remote lists

    private record RegexAlias(Pattern pattern, String target) {}

    /** Swapped as a whole, so a reader never sees a half-applied change. */
    private record State(Map<String, Channel> channels, Map<String, String> groups, Map<String, String> aliases,
                         List<RegexAlias> patterns) {}

    private volatile State state;

    /** @param groups group name to channel names; @param aliasMap channel name to other spellings */
    public ChannelCatalog(Map<String, List<String>> groups, Map<String, List<String>> aliasMap) {
        replace(groups, aliasMap);
    }

    void replace(Map<String, List<String>> groups, Map<String, List<String>> aliasMap) {
        var channels = new LinkedHashMap<String, Channel>();
        var aliases = new LinkedHashMap<String, String>();
        var patterns = new ArrayList<RegexAlias>();
        groups.forEach((group, names) -> names.forEach(name -> {
            String key = normalize(name);
            channels.putIfAbsent(key, new Channel(Ids.of(key), group, name));
        }));
        aliasMap.forEach((name, others) -> others.forEach(o -> {
            if (!o.startsWith("re:")) {
                aliases.put(normalize(o), normalize(name));
                return;
            }
            try {
                patterns.add(new RegexAlias(Pattern.compile(o.substring(3)), normalize(name)));
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("invalid alias pattern " + o.substring(3), e);
            }
        }));
        var groupsById = channels.values().stream()
                .collect(Collectors.toUnmodifiableMap(Channel::id, Channel::group));
        state = new State(channels, groupsById, aliases, patterns);
    }

    boolean contains(String channelId) {
        return state.groups().containsKey(channelId);
    }

    /** The group the channel is in now, which may differ from the one it was published under. */
    String group(String channelId) {
        return state.groups().get(channelId);
    }

    static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\-_·]", "");
    }

    public Optional<Channel> match(String name) {
        var now = state;
        String key = normalize(name);
        var exact = now.channels().get(now.aliases().getOrDefault(key, key));
        if (exact != null || name.length() > REGEX_NAME_LIMIT) return Optional.ofNullable(exact);
        return now.patterns().stream()
                .filter(r -> r.pattern().matcher(name).find())
                .map(r -> now.channels().get(r.target()))
                .filter(Objects::nonNull)
                .findFirst();
    }

    public List<Channel> all() {
        return List.copyOf(state.channels().values());
    }
}
