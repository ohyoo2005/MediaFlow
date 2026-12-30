package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;

public final class SettingsStore {

    public SettingsStore(Path file) {}

    public UserSettings load() {
        return UserSettings.defaults();
    }

    public boolean damaged() {
        return false;
    }

    public void save(UserSettings settings) throws IOException {}
}
