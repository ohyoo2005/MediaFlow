package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Path;

public final class ManagedConfigStore {

    public enum Status { NONE, OK, DAMAGED }

    public record Loaded(ManagedConfig config, Status status) {}

    public ManagedConfigStore(Path file) {}

    public Loaded load() {
        return new Loaded(ManagedConfig.empty(), Status.NONE);
    }

    public void save(ManagedConfig config) throws IOException {}
}
