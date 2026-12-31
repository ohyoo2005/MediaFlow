package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Where a desktop installation keeps the user's data: outside the program, so upgrades cannot touch it. */
public final class AppData {

    private static final Set<String> NOT_DATA = Set.of("instance.lock", "admin-url", "hls");

    private AppData() {}

    public static Path directory(String os, Map<String, String> environment, Path userHome) {
        String name = os.toLowerCase(Locale.ROOT);
        if (name.startsWith("windows")) {
            String local = environment.getOrDefault("LOCALAPPDATA", "");
            return (local.isBlank() ? userHome.resolve("AppData/Local") : Path.of(local)).resolve("MediaFlow");
        }
        if (name.startsWith("mac")) return userHome.resolve("Library/Application Support/MediaFlow");
        String xdg = environment.getOrDefault("XDG_DATA_HOME", "");
        return (xdg.startsWith("/") ? Path.of(xdg) : userHome.resolve(".local/share")).resolve("mediaflow");
    }

    /**
     * Copies data from where an earlier version kept it, unless there already is data. The old files
     * stay, and a copy that did not finish is never used.
     *
     * @return true if something was copied
     */
    public static boolean migrate(List<Path> earlier, Path data) throws IOException {
        if (holdsData(data)) return false;
        var source = earlier.stream().filter(AppData::holdsData).findFirst();
        if (source.isEmpty()) return false;
        Path partial = data.resolveSibling(data.getFileName() + ".migrating");
        delete(partial);
        copy(source.get(), partial);
        if (Files.exists(data)) {
            copy(data, partial); // what is already in the new place wins
            retire(data);
        }
        Files.move(partial, data, StandardCopyOption.ATOMIC_MOVE);
        return true;
    }

    private static boolean holdsData(Path directory) {
        return Set.of("admin-token", "managed.tsv", "settings.properties", "snapshot.tsv").stream()
                .anyMatch(f -> Files.exists(directory.resolve(f)));
    }

    private static void copy(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                if (!dir.equals(from) && NOT_DATA.contains(dir.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Files.createDirectories(to.resolve(from.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (!NOT_DATA.contains(file.getFileName().toString())) {
                    Files.copy(file, to.resolve(from.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES,
                            StandardCopyOption.REPLACE_EXISTING);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Removes an empty directory tree; anything holding a file is kept under another name. */
    private static void retire(Path directory) throws IOException {
        try (var files = Files.walk(directory)) {
            if (files.allMatch(Files::isDirectory)) {
                delete(directory);
                return;
            }
        }
        int n = 1;
        while (Files.exists(directory.resolveSibling(directory.getFileName() + ".previous-" + n))) n++;
        Files.move(directory, directory.resolveSibling(directory.getFileName() + ".previous-" + n),
                StandardCopyOption.ATOMIC_MOVE);
    }

    private static void delete(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var files = Files.walk(path)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
}
