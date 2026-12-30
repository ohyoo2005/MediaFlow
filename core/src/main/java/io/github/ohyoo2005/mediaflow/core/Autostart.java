package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Starts the application when the user signs in; a per-user entry, so no administrator is needed. */
public final class Autostart {

    private final Path entry;
    private final String os;

    public Autostart(String os, Map<String, String> environment, Path userHome) {
        this.os = os.toLowerCase(Locale.ROOT);
        if (this.os.startsWith("windows")) {
            String roaming = environment.getOrDefault("APPDATA", "");
            entry = (roaming.isBlank() ? userHome.resolve("AppData/Roaming") : Path.of(roaming))
                    .resolve("Microsoft/Windows/Start Menu/Programs/Startup/MediaFlow.cmd");
        } else if (this.os.startsWith("mac")) {
            entry = userHome.resolve("Library/LaunchAgents/io.github.ohyoo2005.mediaflow.plist");
        } else {
            entry = userHome.resolve(".config/autostart/mediaflow.desktop");
        }
    }

    public boolean enabled() {
        return Files.exists(entry);
    }

    public void disable() throws IOException {
        Files.deleteIfExists(entry);
    }

    /** @param command the program and its arguments, not quoted */
    public void enable(List<String> command) throws IOException {
        if (command.isEmpty() || command.stream().anyMatch(a -> a.chars().anyMatch(Character::isISOControl))) {
            throw new IOException("the start command cannot be stored");
        }
        AtomicFiles.write(entry, os.startsWith("windows") ? windows(command)
                : os.startsWith("mac") ? mac(command) : linux(command));
    }

    private static String windows(List<String> command) throws IOException {
        if (command.stream().anyMatch(a -> a.contains("\""))) throw new IOException("the start command has a quote");
        return "@echo off\r\nchcp 65001 >nul\r\nstart \"\" " + command.stream()
                .map(a -> "\"" + a.replace("%", "%%") + "\"").collect(Collectors.joining(" ")) + "\r\n";
    }

    private static String mac(List<String> command) {
        String arguments = command.stream()
                .map(a -> "<string>" + a.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</string>")
                .collect(Collectors.joining());
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0"><dict>
                <key>Label</key><string>io.github.ohyoo2005.mediaflow</string>
                <key>ProgramArguments</key><array>%s</array>
                <key>RunAtLoad</key><true/>
                </dict></plist>
                """.formatted(arguments);
    }

    /** The desktop entry format escapes twice: once inside the quotes, then every backslash again. */
    private static String linux(List<String> command) {
        String exec = command.stream().map(a -> "\"" + a.replace("\\", "\\\\\\\\").replace("\"", "\\\\\"")
                .replace("`", "\\\\`").replace("$", "\\\\$").replace("%", "%%") + "\"")
                .collect(Collectors.joining(" "));
        return "[Desktop Entry]\nType=Application\nName=MediaFlow\nExec=" + exec + "\nTerminal=false\n";
    }
}
