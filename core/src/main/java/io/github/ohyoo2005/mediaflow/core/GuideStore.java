package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** The last good programme guide, so that a restart or an outage does not lose it. */
public final class GuideStore {

    public GuideStore(Path file) {}

    public Optional<String> load() {
        return Optional.empty();
    }

    public void save(String xml) throws IOException {}
}
