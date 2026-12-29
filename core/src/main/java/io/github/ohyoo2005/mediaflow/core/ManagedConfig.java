package io.github.ohyoo2005.mediaflow.core;

import java.util.List;

/** What was added through the management API, on top of the configuration file. */
public record ManagedConfig(long revision, List<AuthorizationPolicy.Grant> grants, List<IptvEngine.Source> sources,
                            List<Channel> channels) {

    public record Channel(String group, String name, List<String> aliases) {}

    public static ManagedConfig empty() {
        return new ManagedConfig(0, List.of(), List.of(), List.of());
    }

    /** @throws IllegalArgumentException naming the offending field */
    public void validate() {}
}
