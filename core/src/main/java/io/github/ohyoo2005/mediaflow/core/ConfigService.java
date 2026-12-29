package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Applies the configuration file plus managed additions to the running service. */
public final class ConfigService {

    /** What the configuration file declares; the API cannot change it. */
    public record Base(List<AuthorizationPolicy.Grant> grants, Map<String, List<String>> groups,
                       Map<String, List<String>> aliases, List<IptvEngine.Source> sources) {}

    public static final class Stale extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    public ConfigService(Base base, ManagedConfigStore store, AuditLog audit, AuthorizationPolicy policy,
                         ChannelCatalog catalog) {}

    /** @param afterChange runs after a change has taken effect */
    public void attach(IptvEngine engine, Runnable afterChange) {}

    public ManagedConfig current() {
        return ManagedConfig.empty();
    }

    public ManagedConfigStore.Status status() {
        return ManagedConfigStore.Status.NONE;
    }

    public ManagedConfig update(ManagedConfig proposed, String actor) throws IOException {
        return proposed;
    }
}
