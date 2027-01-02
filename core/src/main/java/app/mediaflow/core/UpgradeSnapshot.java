package app.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Set;

/**
 * Before a different build touches the data, keeps a copy of it as the previous build left it. The files
 * stay readable by older versions anyway; this is for when something goes wrong all the same.
 */
public final class UpgradeSnapshot {

    public static final String DIRECTORY = "upgrade-backups";
    private static final String MARKER = "installed-build";
    private static final int KEPT = 3;
    private static final Set<String> SKIPPED = Set.of(MARKER, "instance.lock", "admin-url", "epg.xml");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private UpgradeSnapshot() {}

    /**
     * Call while holding the data directory, before anything reads or writes it.
     *
     * @return where the copy is, or null if none was needed
     * @throws IOException if a copy was needed and could not be made; the next start tries again
     */
    public static Path take(Path data, String build, Clock clock) throws IOException {
        if (recorded(data, build)) return null;
        Path kept = null;
        if (holdsData(data)) {
            Path directory = Files.createDirectories(data.resolve(DIRECTORY));
            Path partial = directory.resolve(".partial");
            delete(partial);
            copy(data, partial);
            kept = directory.resolve(STAMP.format(clock.instant().atZone(ZoneId.systemDefault())));
            Files.move(partial, kept, StandardCopyOption.ATOMIC_MOVE);
            try (var copies = Files.list(directory)) {
                for (Path old : copies.filter(p -> !p.equals(partial)).sorted(Comparator.reverseOrder())
                        .skip(KEPT).toList()) {
                    delete(old);
                }
            }
        }
        AtomicFiles.write(data.resolve(MARKER), build + "\n");
        return kept;
    }

    /** Whether this build has run on this data before, that is, whether any copy it needed was made. */
    public static boolean recorded(Path data, String build) throws IOException {
        Path marker = data.resolve(MARKER);
        return Files.isRegularFile(marker)
                && new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).strip().equals(build);
    }

    private static boolean holdsData(Path data) {
        return Set.of("admin-token", "managed.tsv", "devices.txt", "settings.properties", "snapshot.tsv")
                .stream().anyMatch(f -> Files.exists(data.resolve(f)));
    }

    /** The data files and the imported lists; not caches, logs or certificates. */
    private static void copy(Path data, Path to) throws IOException {
        Files.walkFileTree(data, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                if (!dir.equals(data) && !dir.equals(data.resolve("imports"))) return FileVisitResult.SKIP_SUBTREE;
                Files.createDirectories(to.resolve(data.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                String name = file.getFileName().toString();
                if (attributes.isRegularFile() && !SKIPPED.contains(name) && !name.endsWith(".log")
                        && !name.endsWith(".tmp")) {
                    Files.copy(file, to.resolve(data.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void delete(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var files = Files.walk(path)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
}
