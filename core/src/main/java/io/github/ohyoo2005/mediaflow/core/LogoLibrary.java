package io.github.ohyoo2005.mediaflow.core;

import java.nio.file.Path;
import java.util.Optional;

/** Channel logos the household keeps in one directory. */
public final class LogoLibrary {

    public LogoLibrary(Path directory) {}

    public Optional<Path> find(String channelName) {
        return Optional.empty();
    }
}
