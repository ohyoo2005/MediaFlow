package app.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.HashSet;

/** Tab-separated; {@link ManagedConfig#validate} excludes control characters, so no escaping is needed. */
public final class ManagedConfigStore {

    public enum Status { NONE, OK, RESTORED, DAMAGED }

    public record Loaded(ManagedConfig config, Status status) {}

    private static final String HEADER = "mediaflow-config\t1\t";
    private static final String FOOTER = "end";

    private static final String EXTRA_HEADER = "mediaflow-extra\t1";

    private final Path file;
    /** What older versions do not know lives beside the main file, which they can therefore still read. */
    private final Path extraFile;

    public ManagedConfigStore(Path file) {
        this.file = file;
        this.extraFile = file.resolveSibling("managed-extra.tsv");
    }

    /** @param inline written by the one version that kept everything in the main file */
    private record Main(ManagedConfig config, boolean inline) {}

    private record Extra(Set<String> followed, List<String> ignored) {
        static final Extra NONE = new Extra(Set.of(), List.of());
    }

    /**
     * A file that cannot be fully understood is kept aside and the newest readable backup takes its
     * place. Without one, nothing is granted.
     */
    public Loaded load() {
        if (!Files.exists(file)) return new Loaded(ManagedConfig.empty(), Status.NONE);
        var main = read(file);
        if (main.isPresent()) return complete(main.get(), Status.OK);
        try {
            AtomicFiles.setAside(file);
            for (Path backup : AtomicFiles.backups(file)) {
                var old = read(backup);
                if (old.isEmpty()) continue;
                Files.copy(backup, file);
                return complete(old.get(), Status.RESTORED);
            }
        } catch (IOException ignored) {
            // without a backup that can be put in place, nothing is granted
        }
        return new Loaded(ManagedConfig.empty(), Status.DAMAGED);
    }

    private Loaded complete(Main main, Status status) {
        var config = main.config();
        if (Files.exists(extraFile)) {
            var extra = readExtra(extraFile);
            if (extra.isEmpty()) {
                status = Status.RESTORED;
                extra = restoreExtra();
            }
            config = merge(config, extra.orElse(Extra.NONE));
        }
        if (main.inline()) {
            try {
                save(config); // at once, so that going back is possible from now on
            } catch (IOException ignored) {
                // still readable as it is; the next change converts it
            }
        }
        return new Loaded(config, status);
    }

    private Optional<Extra> restoreExtra() {
        try {
            AtomicFiles.setAside(extraFile);
            for (Path backup : AtomicFiles.backups(extraFile)) {
                var old = readExtra(backup);
                if (old.isEmpty()) continue;
                Files.copy(backup, extraFile);
                return old;
            }
        } catch (IOException ignored) {
            // nothing follows and nothing is ignored until the owner says so again
        }
        return Optional.empty();
    }

    /**
     * Adds what the side file knows. A version that keeps these inline writes them empty after having run
     * on the newer layout, because it never saw them there: empty must not erase what is known.
     */
    private static ManagedConfig merge(ManagedConfig config, Extra extra) {
        var sources = config.sources().stream().map(s -> new IptvEngine.Source(s.id(), s.location(), s.userAgent(),
                s.follow() || extra.followed().contains(s.id() + "\t" + s.location()))).toList();
        var ignored = Stream.concat(config.ignored().stream(), extra.ignored().stream()).distinct().toList();
        var merged = new ManagedConfig(config.revision(), config.grants(), sources, config.channels(), ignored);
        try {
            merged.validate();
            return merged;
        } catch (IllegalArgumentException edited) {
            return config;
        }
    }

    private static Optional<Extra> readExtra(Path path) {
        try {
            var lines = AtomicFiles.readLenient(path);
            if (lines.size() < 2 || !lines.getFirst().equals(EXTRA_HEADER) || !lines.getLast().equals(FOOTER)) {
                return Optional.empty();
            }
            var followed = new HashSet<String>();
            var ignored = new ArrayList<String>();
            for (String line : lines.subList(1, lines.size() - 1)) {
                var p = line.split("\t", -1);
                if (p.length == 3 && p[0].equals("follow")) followed.add(p[1] + "\t" + p[2]);
                else if (p.length == 2 && p[0].equals("ignored")) ignored.add(p[1]);
                else return Optional.empty();
            }
            return Optional.of(new Extra(followed, List.copyOf(ignored)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static Optional<Main> read(Path file) {
        try {
            var main = parse(AtomicFiles.readLenient(file));
            main.config().validate();
            return Optional.of(main);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Main parse(List<String> lines) {
        if (lines.size() < 2 || !lines.getFirst().startsWith(HEADER) || !lines.getLast().equals(FOOTER)) {
            throw new IllegalArgumentException("incomplete file");
        }
        var grants = new ArrayList<AuthorizationPolicy.Grant>();
        var sources = new ArrayList<IptvEngine.Source>();
        var channels = new ArrayList<ManagedConfig.Channel>();
        var ignored = new ArrayList<String>();
        boolean inline = false;
        for (String line : lines.subList(1, lines.size() - 1)) {
            var p = line.split("\t", -1);
            inline |= p[0].equals("ignored") || p[0].equals("source") && p.length > 4;
            switch (p[0]) {
                case "grant" -> grants.add(new AuthorizationPolicy.Grant(p[1], p[2], p[3].isEmpty() ? null : p[3],
                        p[4], p[5].isEmpty() ? null : LocalDate.parse(p[5]), Boolean.parseBoolean(p[6])));
                case "source" -> sources.add(new IptvEngine.Source(p[1], p[2], p[3],
                        p.length > 4 && Boolean.parseBoolean(p[4])));
                case "ignored" -> ignored.add(p[1]);
                case "channel" -> channels.add(new ManagedConfig.Channel(p[1], p[2],
                        List.copyOf(Arrays.asList(p).subList(3, p.length))));
                default -> throw new IllegalArgumentException("unknown line");
            }
        }
        long revision = Long.parseLong(lines.getFirst().substring(HEADER.length()));
        return new Main(new ManagedConfig(revision, List.copyOf(grants), List.copyOf(sources), List.copyOf(channels),
                List.copyOf(ignored)), inline);
    }

    public void save(ManagedConfig config) throws IOException {
        saveExtra(config); // first: on its own it never grants anything
        var out = new StringBuilder(HEADER).append(config.revision()).append('\n');
        for (var g : config.grants()) {
            line(out, "grant", g.id(), g.host(), g.pathPrefix(), g.basis(),
                    g.validUntil() == null ? "" : g.validUntil().toString(), Boolean.toString(g.lan()));
        }
        for (var s : config.sources()) line(out, "source", s.id(), s.location(), s.userAgent());
        for (var c : config.channels()) {
            var fields = new ArrayList<>(List.of("channel", c.group(), c.name()));
            fields.addAll(c.aliases());
            line(out, fields.toArray(String[]::new));
        }
        if (Files.exists(file) && read(file).isPresent()) AtomicFiles.backup(file);
        AtomicFiles.write(file, out.append(FOOTER).append('\n').toString());
    }

    private void saveExtra(ManagedConfig config) throws IOException {
        var out = new StringBuilder(EXTRA_HEADER).append('\n');
        config.sources().stream().filter(IptvEngine.Source::follow)
                .forEach(s -> line(out, "follow", s.id(), s.location()));
        config.ignored().forEach(name -> line(out, "ignored", name));
        String next = out.append(FOOTER).append('\n').toString();
        boolean exists = Files.exists(extraFile);
        if (!exists && next.equals(EXTRA_HEADER + "\n" + FOOTER + "\n")) return;
        if (exists && readExtra(extraFile).isPresent()) AtomicFiles.backup(extraFile);
        AtomicFiles.write(extraFile, next);
    }

    private static void line(StringBuilder out, String... fields) {
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) out.append('\t');
            if (fields[i] != null) out.append(fields[i]);
        }
        out.append('\n');
    }
}
