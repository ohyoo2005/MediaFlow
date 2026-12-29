package io.github.ohyoo2005.mediaflow.core;

import java.time.Duration;
import java.util.OptionalLong;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Runs at most one refresh at a time, with cancellation, a deadline and history. */
public final class RefreshService implements AutoCloseable {

    /** @param report null unless the refresh completed */
    public record Outcome(RunStore.Status status, IptvEngine.Report report, Duration duration) {}

    private static final System.Logger LOG = System.getLogger(RefreshService.class.getName());

    private static final class Job {
        Thread thread;
        boolean cancelled;
        boolean timedOut;
    }

    private final IptvEngine engine;
    private final RunStore store;
    private final Duration timeout;
    private final Consumer<Outcome> listener;
    private final ScheduledExecutorService watchdog =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("refresh-watchdog").factory());
    private Job current;
    private boolean closed;

    public RefreshService(IptvEngine engine, RunStore store, Duration timeout, Consumer<Outcome> listener) {
        this.engine = engine;
        this.store = store;
        this.timeout = timeout;
        this.listener = listener;
    }

    /** @return the run id (0 if history is unavailable), or empty when a refresh is already running */
    public synchronized OptionalLong start(String trigger) {
        if (current != null || closed) return OptionalLong.empty();
        long id = store.start(trigger);
        var job = new Job();
        job.thread = Thread.ofVirtual().name("refresh").unstarted(() -> run(job, id));
        current = job;
        job.thread.start();
        return OptionalLong.of(id);
    }

    private void run(Job job, long id) {
        long started = System.nanoTime();
        var deadline = watchdog.schedule(() -> expire(job), timeout.toMillis(), TimeUnit.MILLISECONDS);
        IptvEngine.Report report = null;
        String failure = null;
        try {
            report = engine.refresh();
        } catch (InterruptedException e) {
            failure = "interrupted";
        } catch (Exception e) {
            failure = e.getClass().getSimpleName() + ": " + e.getMessage();
            LOG.log(System.Logger.Level.ERROR, "refresh failed", e);
        } finally {
            deadline.cancel(false);
        }
        RunStore.Status status;
        String detail;
        synchronized (this) {
            if (report != null) {
                boolean degraded = report.keptPrevious() || !report.sourceErrors().isEmpty();
                status = degraded ? RunStore.Status.DEGRADED : RunStore.Status.SUCCESS;
                detail = "rejected=" + report.rejected() + " sourceErrors=" + report.sourceErrors();
            } else if (job.timedOut) {
                status = RunStore.Status.FAILED;
                detail = "timeout";
            } else if (job.cancelled) {
                status = RunStore.Status.CANCELLED;
                detail = "";
            } else {
                status = RunStore.Status.FAILED;
                detail = failure == null ? "engine busy" : failure;
            }
            Thread.interrupted();   // history must still be written after a cancel
            store.finish(id, status, report == null ? 0 : report.candidates(),
                    report == null ? 0 : report.published(), detail);
            current = null;
        }
        try {
            listener.accept(new Outcome(status, report, Duration.ofNanos(System.nanoTime() - started)));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "refresh listener failed", e);
        }
    }

    private synchronized void expire(Job job) {
        if (current != job) return;
        job.timedOut = true;
        job.thread.interrupt();
    }

    /** @return false when nothing was running */
    public synchronized boolean cancel() {
        if (current == null) return false;
        current.cancelled = true;
        current.thread.interrupt();
        return true;
    }

    public synchronized boolean isRunning() {
        return current != null;
    }

    @Override
    public void close() {
        Thread running;
        synchronized (this) {
            closed = true;
            running = current == null ? null : current.thread;
            cancel();
        }
        if (running != null) {
            try {
                running.join(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        watchdog.shutdownNow();
    }
}
