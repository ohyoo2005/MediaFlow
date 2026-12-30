package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.SafeFetcher;

/** A type of its own, so it is never confused with the fetcher used for streams. */
record SourceFetcher(SafeFetcher fetcher) implements AutoCloseable {
    @Override
    public void close() {
        fetcher.close();
    }
}
