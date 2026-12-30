package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

public final class Desktop {
    private Desktop() {}
    public static Path home(String classPath, Path userHome) { return userHome; }
    public static boolean wanted(String override, boolean headless, boolean terminal, String[] args) { return false; }
    public static Optional<String> readToken(Path data) { return Optional.empty(); }
    public static String adminToken(Path data) throws IOException { return ""; }
}
