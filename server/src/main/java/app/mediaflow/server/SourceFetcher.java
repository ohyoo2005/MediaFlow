package app.mediaflow.server;

import app.mediaflow.core.SafeFetcher;

/** A type of its own, so it is never confused with the fetcher used for streams. */
record SourceFetcher(SafeFetcher fetcher) implements AutoCloseable {
    @Override
    public void close() {
        fetcher.close();
    }
}
