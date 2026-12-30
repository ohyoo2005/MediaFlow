package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.SettingsStore;
import io.github.ohyoo2005.mediaflow.core.UserSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** The settings in force; changes apply without a restart. */
class RuntimeSettings {

    private final Path file;
    private final SettingsStore store;
    private volatile UserSettings current;

    RuntimeSettings(Path file) {
        this.file = file;
        this.store = new SettingsStore(file);
        this.current = store.load();
    }

    UserSettings current() {
        return current;
    }

    boolean damaged() {
        return store.damaged();
    }

    /** Until something is saved in the web page, the configuration file decides the period. */
    Duration refreshInterval(Duration configured) {
        return Files.exists(file) && !store.damaged() ? Duration.ofHours(current.refreshHours()) : configured;
    }

    synchronized void save(UserSettings next) throws IOException {
        store.save(next);
        current = next;
    }
}
