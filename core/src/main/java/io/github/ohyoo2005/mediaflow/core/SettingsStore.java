package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.Properties;

/** Keeps {@link UserSettings} in a file only the owner can read: it holds a DNS provider secret. */
public final class SettingsStore {

    private final Path file;
    private volatile boolean damaged;

    public SettingsStore(Path file) {
        this.file = file;
    }

    /**
     * Never fails: an unreadable file is kept aside and replaced by the newest readable backup, else
     * defaults apply; {@link #damaged()} says that this happened.
     */
    public UserSettings load() {
        damaged = false;
        if (!Files.exists(file)) return UserSettings.defaults();
        var current = read(file);
        if (current.isPresent()) return current.get();
        damaged = true;
        try {
            AtomicFiles.setAside(file);
            for (Path backup : AtomicFiles.backups(file)) {
                var old = read(backup);
                if (old.isEmpty()) continue;
                Files.copy(backup, file, StandardCopyOption.COPY_ATTRIBUTES);
                return old.get();
            }
        } catch (IOException ignored) {
            // defaults apply
        }
        return UserSettings.defaults();
    }

    private static Optional<UserSettings> read(Path file) {
        try {
            var p = new Properties();
            p.load(new StringReader(String.join("\n", AtomicFiles.readLenient(file))));
            var d = UserSettings.defaults();
            var settings = new UserSettings(
                    Integer.parseInt(p.getProperty("refreshHours", Integer.toString(d.refreshHours()))),
                    p.getProperty("fetchProxy", ""), Boolean.parseBoolean(p.getProperty("https")),
                    p.getProperty("domain", ""), p.getProperty("email", ""),
                    p.getProperty("challenge", d.challenge()), p.getProperty("dnsProvider", ""),
                    p.getProperty("dnsKeyId", ""), p.getProperty("dnsSecret", ""));
            settings.validate();
            return Optional.of(settings);
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public boolean damaged() {
        return damaged;
    }

    public synchronized void save(UserSettings settings) throws IOException {
        settings.validate();
        var p = new Properties();
        p.setProperty("refreshHours", Integer.toString(settings.refreshHours()));
        p.setProperty("fetchProxy", settings.fetchProxy());
        p.setProperty("https", Boolean.toString(settings.https()));
        p.setProperty("domain", settings.domain());
        p.setProperty("email", settings.email());
        p.setProperty("challenge", settings.challenge());
        p.setProperty("dnsProvider", settings.dnsProvider());
        p.setProperty("dnsKeyId", settings.dnsKeyId());
        p.setProperty("dnsSecret", settings.dnsSecret());
        var text = new StringWriter();
        p.store(text, null);
        if (Files.exists(file) && read(file).isPresent()) AtomicFiles.backup(file);
        AtomicFiles.writePrivate(file, text.toString());
        damaged = false;
    }
}
