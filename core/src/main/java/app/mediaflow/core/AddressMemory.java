package app.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;

/** Notices when this machine's LAN address moves, which silently breaks what other devices have typed in. */
public final class AddressMemory {

    private static final Duration REMEMBER = Duration.ofDays(7);

    private final Path file;
    private final Clock clock;

    public AddressMemory(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    /** @return the earlier address, for a week after it changed */
    public synchronized Optional<String> observe(List<String> addresses) throws IOException {
        var lines = Files.exists(file) ? AtomicFiles.readLenient(file) : List.<String>of();
        String current = lines.isEmpty() ? "" : lines.getFirst();
        String previous = lines.size() < 3 ? "" : lines.get(1);
        Instant changed = lines.size() < 3 ? Instant.EPOCH : instant(lines.get(2));
        String seen = String.join(", ", addresses.stream().sorted().toList());
        if (!seen.isEmpty() && !seen.equals(current)) {
            if (!current.isEmpty()) {
                previous = current;
                changed = clock.instant();
            }
            current = seen;
            AtomicFiles.write(file, current + "\n" + previous + "\n" + changed + "\n");
        }
        return previous.isEmpty() || clock.instant().isAfter(changed.plus(REMEMBER))
                ? Optional.empty() : Optional.of(previous);
    }

    private static Instant instant(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            return Instant.EPOCH;
        }
    }
}
