package io.github.ohyoo2005.mediaflow.core;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/** Best-effort run history. No method throws: failures turn into "history unavailable". */
public final class RunStore {

    public enum Status { RUNNING, SUCCESS, DEGRADED, FAILED, CANCELLED, INTERRUPTED }

    /** @param finishedAt epoch millis, or 0 while running */
    public record Run(long id, String trigger, Status status, long startedAt, long finishedAt,
                      int candidates, int published, String detail) {}

    public RunStore(Path database, Clock clock) {
    }

    public boolean available() {
        throw new UnsupportedOperationException();
    }

    /** @return the new id, or 0 when history is unavailable */
    public long start(String trigger) {
        throw new UnsupportedOperationException();
    }

    public void finish(long id, Status status, int candidates, int published, String detail) {
        throw new UnsupportedOperationException();
    }

    public List<Run> recent(int limit) {
        throw new UnsupportedOperationException();
    }

    public Optional<Run> find(long id) {
        throw new UnsupportedOperationException();
    }
}
