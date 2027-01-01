package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/** Append-only record of administrative changes; the previous file is kept after rotation. */
public final class AuditLog {

    public record Change(Instant time, String actor, String action, String detail) {}

    private static final long ROTATE_AT = 1024 * 1024;
    private static final int FIELD_LIMIT = 2000;

    private final Path file;
    private final Clock clock;

    private final LogCipher cipher;

    public AuditLog(Path file, Clock clock, LogCipher cipher) {
        this.cipher = cipher;
        this.file = file;
        this.clock = clock;
    }

    public synchronized void record(String actor, String action, String detail) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        if (Files.isRegularFile(file) && Files.size(file) > ROTATE_AT) {
            Files.move(file, previous(), StandardCopyOption.REPLACE_EXISTING);
        }
        String line = cipher.seal(LogCipher.redact(
                String.join("\t", clock.instant().toString(), field(actor), field(action), field(detail)))) + "\n";
        Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** Newest first. */
    public synchronized List<Change> recent(int limit) {
        var records = new ArrayList<Change>();
        boolean encrypted = false;
        for (Path path : List.of(previous(), file)) {
            if (!Files.isRegularFile(path)) continue;
            try {
                for (String stored : AtomicFiles.readLenient(path)) {
                    boolean sealed = stored.startsWith(LogCipher.PREFIX);
                    encrypted |= sealed;
                    // plain lines are history from before encryption; one that follows it was planted
                    String line = sealed ? cipher.open(stored).orElse("") : encrypted ? "" : stored;
                    var p = line.split("\t", -1);
                    if (p.length != 4) continue;
                    try {
                        records.add(new Change(Instant.parse(p[0]), p[1], p[2], p[3]));
                    } catch (DateTimeParseException ignored) {
                        // a damaged line is skipped
                    }
                }
            } catch (IOException ignored) {
                // show what can be read
            }
        }
        return records.reversed().stream().limit(limit).toList();
    }

    private Path previous() {
        return file.resolveSibling(file.getFileName() + ".1");
    }

    private static String field(String value) {
        String clean = value.replaceAll("\\p{Cntrl}", " ");
        return clean.length() > FIELD_LIMIT ? clean.substring(0, FIELD_LIMIT) : clean;
    }
}
