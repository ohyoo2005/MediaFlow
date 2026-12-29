package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Channel logos the household keeps in one directory. Lookups compare against what is listed
 * in the directory; a requested name is never turned into a path.
 */
public final class LogoLibrary {

    // no SVG: it can carry script
    private static final Set<String> EXTENSIONS = Set.of("png", "jpg", "jpeg", "webp");

    private final Path directory;

    public LogoLibrary(Path directory) {
        this.directory = directory;
    }

    public Optional<Path> find(String channelName) {
        if (directory == null) return Optional.empty();
        String wanted = ChannelCatalog.normalize(channelName);
        try (var files = Files.list(directory)) {
            var root = directory.toRealPath();
            return files.sorted().filter(file -> matches(file, wanted)).filter(file -> inside(file, root)).findFirst();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static boolean matches(Path file, String wanted) {
        String name = String.valueOf(file.getFileName());
        int dot = name.lastIndexOf('.');
        return dot > 0 && EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT))
                && ChannelCatalog.normalize(name.substring(0, dot)).equals(wanted);
    }

    /** A symbolic link must not publish a file from elsewhere. */
    private static boolean inside(Path file, Path root) {
        try {
            var real = file.toRealPath();
            return real.startsWith(root) && Files.isRegularFile(real);
        } catch (IOException e) {
            return false;
        }
    }
}
