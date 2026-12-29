package io.github.ohyoo2005.mediaflow.core;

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

/** The channels the household wants, plus aliases. Anything else is ignored. */
public final class ChannelCatalog {

    public record Channel(String id, String group, String name) {}

    private final Map<String, Channel> channels = new LinkedHashMap<>();
    private final Map<String, String> aliases = new LinkedHashMap<>();

    private static final int REGEX_NAME_LIMIT = 128; // names come from remote lists

    private record RegexAlias(Pattern pattern, String target) {}

    private final List<RegexAlias> regexAliases = new ArrayList<>();

    /** @param groups group name to channel names; @param aliasMap channel name to other spellings */
    public ChannelCatalog(Map<String, List<String>> groups, Map<String, List<String>> aliasMap) {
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
                regexAliases.add(new RegexAlias(Pattern.compile(o.substring(3)), normalize(name)));
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("invalid alias pattern " + o.substring(3), e);
            }
        }));
    }

    static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\-_·]", "");
    }

    public Optional<Channel> match(String name) {
        String key = normalize(name);
        var exact = channels.get(aliases.getOrDefault(key, key));
        if (exact != null || name.length() > REGEX_NAME_LIMIT) return Optional.ofNullable(exact);
        return regexAliases.stream()
                .filter(r -> r.pattern().matcher(name).find())
                .map(r -> channels.get(r.target()))
                .filter(Objects::nonNull)
                .findFirst();
    }

    public List<Channel> all() {
        return List.copyOf(channels.values());
    }
}
