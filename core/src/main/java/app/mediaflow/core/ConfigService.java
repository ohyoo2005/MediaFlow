package app.mediaflow.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Applies the configuration file plus managed additions to the running service. */
public final class ConfigService {

    /** What the configuration file declares; the API cannot change it. */
    public record Base(List<AuthorizationPolicy.Grant> grants, Map<String, List<String>> groups,
                       Map<String, List<String>> aliases, List<IptvEngine.Source> sources) {}

    public static final class Stale extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final int LISTED = 50;

    private final Base base;
    private final ManagedConfigStore store;
    private final AuditLog audit;
    private final AuthorizationPolicy policy;
    private final ChannelCatalog catalog;
    private final ManagedConfigStore.Status status;
    private ManagedConfig current;
    private IptvEngine engine;
    private Runnable afterChange = () -> {};

    public ConfigService(Base base, ManagedConfigStore store, AuditLog audit, AuthorizationPolicy policy,
                         ChannelCatalog catalog) {
        this.base = base;
        this.store = store;
        this.audit = audit;
        this.policy = policy;
        this.catalog = catalog;
        var loaded = store.load();
        this.status = loaded.status();
        this.current = withoutCollisions(loaded.config());
        apply();
    }

    /** @param afterChange runs after a change has taken effect */
    public synchronized void attach(IptvEngine engine, Runnable afterChange) {
        this.engine = engine;
        engine.adoptWith(this::adopt);
        this.afterChange = afterChange;
        apply();
    }

    public synchronized ManagedConfig current() {
        return current;
    }

    public ManagedConfigStore.Status status() {
        return status;
    }

    /** All or nothing: validated, audited and saved before anything takes effect. */
    public synchronized ManagedConfig update(ManagedConfig proposed, String actor) throws IOException {
        if (proposed.revision() != current.revision()) throw new Stale();
        proposed.validate();
        if (withoutCollisions(proposed).equals(proposed) == false) {
            throw new IllegalArgumentException("an id or channel name is already used by the configuration file");
        }
        var gone = orphaned(proposed.sources());
        var channels = proposed.channels().stream().filter(c -> !gone.contains(id(c.name()))).toList();
        var next = new ManagedConfig(current.revision() + 1, List.copyOf(proposed.grants()),
                List.copyOf(proposed.sources()), channels, ignoredAfter(proposed.sources(), proposed.channels()));
        audit.record(actor, "config.update", "revision " + next.revision()
                + "; grants " + diff(current.grants(), next.grants(), AuthorizationPolicy.Grant::id)
                + "; sources " + diff(current.sources(), next.sources(), IptvEngine.Source::id)
                + "; channels " + diff(current.channels(), next.channels(), ManagedConfig.Channel::name));
        save(next, actor);
        afterChange.run();
        return next;
    }

    private void save(ManagedConfig next, String actor) throws IOException {
        try {
            store.save(next);
        } catch (IOException e) {
            audit.record(actor, "config.update.failed", "revision " + next.revision() + " was not saved");
            throw e;
        }
        current = next;
        apply();
    }

    /** The channels that would disappear together with this source; for asking before it is removed. */
    public synchronized List<String> exclusiveTo(String sourceId) {
        var gone = orphaned(current.sources().stream().filter(s -> !s.id().equals(sourceId)).toList());
        return current.channels().stream().map(ManagedConfig.Channel::name).filter(n -> gone.contains(id(n)))
                .toList();
    }

    /** Channel ids that only the sources missing from {@code kept} offer. */
    private Set<String> orphaned(List<IptvEngine.Source> kept) {
        if (engine == null) return Set.of();
        var ids = kept.stream().map(IptvEngine.Source::id).collect(Collectors.toSet());
        var remaining = Stream.concat(base.sources().stream(), kept.stream()).toList();
        var locations = remaining.stream().map(IptvEngine.Source::location).collect(Collectors.toSet());
        // the same list under another id is the same supply, even before it has been read again
        var removed = current.sources().stream()
                .filter(s -> !ids.contains(s.id()) && !locations.contains(s.location())).toList();
        var gone = new HashSet<String>();
        removed.forEach(s -> gone.addAll(engine.provided(s)));
        if (!gone.isEmpty()) remaining.forEach(s -> gone.removeAll(engine.provided(s)));
        return gone;
    }

    /** What the owner takes away from a followed list must stay away. */
    private List<String> ignoredAfter(List<IptvEngine.Source> sources, List<ManagedConfig.Channel> channels) {
        var ignored = new LinkedHashSet<>(current.ignored());
        var kept = channels.stream().map(c -> ChannelCatalog.normalize(c.name())).collect(Collectors.toSet());
        if (Stream.concat(current.sources().stream(), sources.stream()).anyMatch(IptvEngine.Source::follow)) {
            current.channels().forEach(c -> ignored.add(ChannelCatalog.normalize(c.name())));
        }
        ignored.removeAll(kept);
        // the newest decisions matter most when the list is full
        return ignored.stream().skip(Math.max(0, ignored.size() - ManagedConfig.LIMIT)).toList();
    }

    /** Takes over what followed sources offer. Anything removed or changed in the meantime is left out. */
    synchronized void adopt(List<IptvEngine.Discovered> found) throws IOException {
        var following = current.sources().stream().filter(IptvEngine.Source::follow).map(IptvEngine.Source::id)
                .collect(Collectors.toSet());
        var channels = new ArrayList<>(current.channels());
        var taken = new HashSet<>(current.ignored());
        var added = new ArrayList<String>();
        for (var one : found) {
            if (channels.size() >= ManagedConfig.LIMIT) break;
            if (!following.contains(one.sourceId()) || catalog.match(one.name()).isPresent()
                    || !taken.add(ChannelCatalog.normalize(one.name()))) continue;
            channels.add(new ManagedConfig.Channel(one.group(), one.name(), List.of()));
            added.add(one.name());
        }
        if (added.isEmpty()) return;
        var next = new ManagedConfig(current.revision() + 1, current.grants(), current.sources(),
                List.copyOf(channels), current.ignored());
        next.validate();
        audit.record("system", "channels.adopt", added.size() + " added: " + sample(added));
        save(next, "system");
    }

    /** Renames a group of the added channels; channels of the configuration file keep theirs. */
    public synchronized ManagedConfig renameGroup(String from, String to, String actor) throws IOException {
        var channels = current.channels().stream()
                .map(c -> c.group().equals(from) ? new ManagedConfig.Channel(to, c.name(), c.aliases()) : c).toList();
        if (channels.equals(current.channels())) {
            throw new IllegalArgumentException("no channel can be moved from that group");
        }
        var next = new ManagedConfig(current.revision() + 1, current.grants(), current.sources(), channels,
                current.ignored());
        next.validate();
        audit.record(actor, "group.rename", from + " -> " + to);
        save(next, actor);
        afterChange.run();
        return next;
    }

    private static String id(String name) {
        return Ids.of(ChannelCatalog.normalize(name));
    }

    /** Ids only: addresses may carry secrets. */
    private static <T> String diff(List<T> before, List<T> after, Function<T, String> id) {
        Map<String, T> old = before.stream().collect(Collectors.toMap(id, Function.identity()));
        var ids = after.stream().map(id).collect(Collectors.toSet());
        var changes = Stream.concat(
                after.stream().filter(e -> !Objects.equals(old.get(id.apply(e)), e))
                        .map(e -> (old.containsKey(id.apply(e)) ? "~" : "+") + id.apply(e)),
                old.keySet().stream().filter(k -> !ids.contains(k)).map(k -> "-" + k))
                .toList();
        return changes.isEmpty() ? "unchanged" : sample(changes);
    }

    private static String sample(List<String> changes) {
        if (changes.size() <= LISTED) return String.join(" ", changes);
        // a bulk import stays one readable, complete audit line
        return String.join(" ", changes.subList(0, LISTED)) + " and " + (changes.size() - LISTED) + " more";
    }

    /** The configuration file wins, also when it changed after something was added here. */
    private ManagedConfig withoutCollisions(ManagedConfig config) {
        Set<String> grantIds = base.grants().stream().map(AuthorizationPolicy.Grant::id).collect(Collectors.toSet());
        Set<String> sourceIds = base.sources().stream().map(IptvEngine.Source::id).collect(Collectors.toSet());
        var names = new HashSet<String>();
        base.groups().values().forEach(list -> list.forEach(n -> names.add(ChannelCatalog.normalize(n))));
        return new ManagedConfig(config.revision(),
                config.grants().stream().filter(g -> !grantIds.contains(g.id())).toList(),
                config.sources().stream().filter(s -> !sourceIds.contains(s.id())).toList(),
                config.channels().stream().filter(c -> !names.contains(ChannelCatalog.normalize(c.name()))).toList(),
                config.ignored());
    }

    private void apply() {
        policy.replaceGrants(Stream.concat(base.grants().stream(), current.grants().stream()).toList());
        var groups = new LinkedHashMap<String, List<String>>();
        base.groups().forEach((group, names) -> groups.put(group, new ArrayList<>(names)));
        var aliases = new LinkedHashMap<String, List<String>>();
        base.aliases().forEach((name, others) -> aliases.put(name, new ArrayList<>(others)));
        for (var channel : current.channels()) {
            groups.computeIfAbsent(channel.group(), k -> new ArrayList<>()).add(channel.name());
            aliases.computeIfAbsent(channel.name(), k -> new ArrayList<>()).addAll(channel.aliases());
        }
        catalog.replace(groups, aliases);
        if (engine != null) {
            engine.updateSources(Stream.concat(base.sources().stream(), current.sources().stream()).toList());
        }
    }
}
