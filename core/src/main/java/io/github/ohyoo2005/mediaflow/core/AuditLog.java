package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

public final class AuditLog {

    public record Record(Instant time, String actor, String action, String detail) {}

    public AuditLog(Path file, Clock clock) {}

    public void record(String actor, String action, String detail) throws IOException {}

    /** Newest first. */
    public List<Record> recent(int limit) {
        return List.of();
    }
}
