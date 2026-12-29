package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** One instance per data directory: two writers would silently overwrite each other. */
public final class DataDirectoryLock implements AutoCloseable {

    private final FileChannel channel;

    private DataDirectoryLock(FileChannel channel) {
        this.channel = channel;
    }

    public static DataDirectoryLock acquire(Path directory) throws IOException {
        Files.createDirectories(directory);
        var channel = FileChannel.open(directory.resolve("instance.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            if (channel.tryLock() != null) return new DataDirectoryLock(channel);
        } catch (OverlappingFileLockException e) {
            // held by this JVM
        } catch (IOException e) {
            channel.close();
            throw e;
        }
        channel.close();
        throw new IllegalStateException("data directory already in use: " + directory.toAbsolutePath());
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
