package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** The last good programme guide, so that a restart or an outage does not lose it. */
public final class GuideStore {

    private final Path file;

    public GuideStore(Path file) {
        this.file = file;
    }

    /** Empty when there is no guide or the file is damaged. */
    public Optional<String> load() {
        try {
            if (!Files.exists(file)) return Optional.empty();
            var xml = String.join("\n", AtomicFiles.readLenient(file)) + "\n";
            return xml.stripTrailing().endsWith("</tv>") ? Optional.of(xml) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public void save(String xml) throws IOException {
        AtomicFiles.write(file, xml);
    }
}
