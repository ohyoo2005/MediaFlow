package io.github.ohyoo2005.mediaflow.core;

import java.time.Duration;
import java.util.OptionalLong;
import java.util.function.Consumer;

/** Runs at most one refresh at a time, with cancellation, a deadline and history. */
public final class RefreshService implements AutoCloseable {

    /** @param report null unless the refresh completed */
    public record Outcome(RunStore.Status status, IptvEngine.Report report, Duration duration) {}

    public RefreshService(IptvEngine engine, RunStore store, Duration timeout, Consumer<Outcome> listener) {
    }

    /** @return the run id (0 if history is unavailable), or empty when a refresh is already running */
    public OptionalLong start(String trigger) {
        throw new UnsupportedOperationException();
    }

    /** @return false when nothing was running */
    public boolean cancel() {
        throw new UnsupportedOperationException();
    }

    public boolean isRunning() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void close() {
    }
}
