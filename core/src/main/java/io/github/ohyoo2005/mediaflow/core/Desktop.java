package io.github.ohyoo2005.mediaflow.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/** The decisions behind "double-click the jar and it works". */
public final class Desktop {

    private Desktop() {}

    /** The jar's own directory if it can be written to, else a directory in the user's home. */
    public static Path home(String classPath, Path userHome) {
        if (!classPath.contains(File.pathSeparator) && classPath.endsWith(".jar")) {
            Path directory = Path.of(classPath).toAbsolutePath().getParent();
            if (Files.isWritable(directory)) return directory;
        }
        return userHome.resolve(".mediaflow");
    }

    /**
     * A double-click passes no arguments and has no terminal; services have no screen.
     *
     * @param override "true" or "false" to decide explicitly, else null
     */
    public static boolean wanted(String override, boolean headless, boolean terminal, String[] args) {
        if (override != null) return Boolean.parseBoolean(override);
        return !headless && !terminal && args.length == 0;
    }

    private static Path tokenFile(Path data) {
        return data.resolve("admin-token");
    }

    public static Optional<String> readToken(Path data) {
        try {
            String token = Files.readString(tokenFile(data), StandardCharsets.UTF_8).strip();
            // a damaged or hand-emptied file must not become a weak password
            return Pattern.matches("[A-Za-z0-9._~-]{16,}", token) ? Optional.of(token) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** @return the stored token, creating a random one on the first start */
    public static String adminToken(Path data) throws IOException {
        var existing = readToken(data);
        if (existing.isPresent()) return existing.get();
        var bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        AtomicFiles.writePrivate(tokenFile(data), token);
        return token;
    }
}
