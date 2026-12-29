package io.github.ohyoo2005.mediaflow.core;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** The channels the household wants, plus aliases. Anything else is ignored. */
public final class ChannelCatalog {

    public record Channel(String id, String group, String name) {}

    private final Map<String, Channel> channels = new LinkedHashMap<>();
    private final Map<String, String> aliases = new LinkedHashMap<>();

    /** @param groups group name to channel names; @param aliasMap channel name to other spellings */
    public ChannelCatalog(Map<String, List<String>> groups, Map<String, List<String>> aliasMap) {
        groups.forEach((group, names) -> names.forEach(name -> {
            String key = normalize(name);
            channels.putIfAbsent(key, new Channel(Ids.of(key), group, name));
        }));
        aliasMap.forEach((name, others) -> others.forEach(o -> aliases.put(normalize(o), normalize(name))));
    }

    static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\-_·]", "");
    }

    public Optional<Channel> match(String name) {
        String key = normalize(name);
        return Optional.ofNullable(channels.get(aliases.getOrDefault(key, key)));
    }

    public List<Channel> all() {
        return List.copyOf(channels.values());
    }
}
