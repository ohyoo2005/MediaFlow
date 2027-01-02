package app.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Tab-separated; {@link ManagedConfig#validate} excludes control characters, so no escaping is needed. */
public final class ManagedConfigStore {

    public enum Status { NONE, OK, RESTORED, DAMAGED }

    public record Loaded(ManagedConfig config, Status status) {}

    private static final String HEADER = "mediaflow-config\t1\t";
    private static final String FOOTER = "end";

    private final Path file;

    public ManagedConfigStore(Path file) {
        this.file = file;
    }

    /**
     * A file that cannot be fully understood is kept aside and the newest readable backup takes its
     * place. Without one, nothing is granted.
     */
    public Loaded load() {
        if (!Files.exists(file)) return new Loaded(ManagedConfig.empty(), Status.NONE);
        var config = read(file);
        if (config.isPresent()) return new Loaded(config.get(), Status.OK);
        try {
            AtomicFiles.setAside(file);
            for (Path backup : AtomicFiles.backups(file)) {
                var old = read(backup);
                if (old.isEmpty()) continue;
                Files.copy(backup, file);
                return new Loaded(old.get(), Status.RESTORED);
            }
        } catch (IOException ignored) {
            // without a backup that can be put in place, nothing is granted
        }
        return new Loaded(ManagedConfig.empty(), Status.DAMAGED);
    }

    private static Optional<ManagedConfig> read(Path file) {
        try {
            var config = parse(AtomicFiles.readLenient(file));
            config.validate();
            return Optional.of(config);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static ManagedConfig parse(List<String> lines) {
        if (lines.size() < 2 || !lines.getFirst().startsWith(HEADER) || !lines.getLast().equals(FOOTER)) {
            throw new IllegalArgumentException("incomplete file");
        }
        var grants = new ArrayList<AuthorizationPolicy.Grant>();
        var sources = new ArrayList<IptvEngine.Source>();
        var channels = new ArrayList<ManagedConfig.Channel>();
        var ignored = new ArrayList<String>();
        for (String line : lines.subList(1, lines.size() - 1)) {
            var p = line.split("\t", -1);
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
        return new ManagedConfig(revision, List.copyOf(grants), List.copyOf(sources), List.copyOf(channels),
                List.copyOf(ignored));
    }

    public void save(ManagedConfig config) throws IOException {
        var out = new StringBuilder(HEADER).append(config.revision()).append('\n');
        for (var g : config.grants()) {
            line(out, "grant", g.id(), g.host(), g.pathPrefix(), g.basis(),
                    g.validUntil() == null ? "" : g.validUntil().toString(), Boolean.toString(g.lan()));
        }
        for (var s : config.sources()) line(out, "source", s.id(), s.location(), s.userAgent(),
                Boolean.toString(s.follow()));
        for (var c : config.channels()) {
            var fields = new ArrayList<>(List.of("channel", c.group(), c.name()));
            fields.addAll(c.aliases());
            line(out, fields.toArray(String[]::new));
        }
        for (var name : config.ignored()) line(out, "ignored", name);
        if (Files.exists(file) && read(file).isPresent()) AtomicFiles.backup(file);
        AtomicFiles.write(file, out.append(FOOTER).append('\n').toString());
    }

    private static void line(StringBuilder out, String... fields) {
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) out.append('\t');
            if (fields[i] != null) out.append(fields[i]);
        }
        out.append('\n');
    }
}
