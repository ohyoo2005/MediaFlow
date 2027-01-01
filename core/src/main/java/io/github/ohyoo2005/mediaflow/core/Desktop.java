package io.github.ohyoo2005.mediaflow.core;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** The decisions behind "double-click the jar and it works". */
public final class Desktop {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Desktop() {}

    /** Where the application jar is, if this process was started from a single jar. */
    public static Optional<Path> jarDirectory(String classPath) {
        return !classPath.contains(File.pathSeparator) && classPath.endsWith(".jar")
                ? Optional.of(Path.of(classPath).toAbsolutePath().getParent()) : Optional.empty();
    }

    /**
     * A double-click passes no arguments and has no terminal; services have no screen.
     * {@code --background} is how the sign-in entry starts it.
     *
     * @param override "true" or "false" to decide explicitly, else null
     */
    public static boolean wanted(String override, boolean headless, boolean terminal, String[] args) {
        if (override != null) return Boolean.parseBoolean(override);
        boolean plain = args.length == 0 || (args.length == 1 && args[0].equals("--background"));
        return !headless && !terminal && plain;
    }

    /** @param appPath the launcher of an application package, or null when a Java runtime runs the jar */
    public static List<String> startCommand(String appPath, String java, String jar) {
        return appPath != null ? List.of(appPath, "--background") : List.of(java, "-jar", jar, "--background");
    }

    /** The preferred port, or the next free one; remembered so that devices keep a working address. */
    public static int port(Path data, int preferred) throws IOException {
        Path file = data.resolve("port");
        int first = preferred;
        if (Files.exists(file)) {
            String text = Files.readString(file, StandardCharsets.UTF_8).strip();
            try {
                int stored = Integer.parseInt(text);
                if (stored > 0 && stored <= 65535) first = stored;
            } catch (NumberFormatException damaged) {
                // the preferred port again
            }
        }
        for (int candidate : new int[] {first, preferred, preferred + 1, preferred + 2, preferred + 3, preferred + 4, 0}) {
            if (candidate > 65535) continue;
            try (var socket = new ServerSocket(candidate)) {
                int chosen = socket.getLocalPort();
                AtomicFiles.write(file, Integer.toString(chosen));
                return chosen;
            } catch (IOException busy) {
                // try the next one
            }
        }
        throw new IOException("no free port");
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
        return existing.isPresent() ? existing.get() : replaceAdminToken(data);
    }

    /** A new random token in place of the stored one, which stops working. */
    public static String replaceAdminToken(Path data) throws IOException {
        var bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        AtomicFiles.writePrivate(tokenFile(data), token);
        return token;
    }
}
