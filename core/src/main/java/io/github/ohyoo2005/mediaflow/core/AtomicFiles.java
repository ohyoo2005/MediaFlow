package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;

/** Readers see the old file or the new one, never a partial write. */
public final class AtomicFiles {

    private AtomicFiles() {}

    static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        writeDurably(temp, content);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Readable by the owner only, from the moment the file exists. */
    public static void writePrivate(Path file, String content) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(temp);
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(temp,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        writeDurably(temp, content);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    /** On disk before the rename, so a power cut cannot leave an empty file under the real name. */
    private static void writeDurably(Path file, String content) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            var bytes = ByteBuffer.wrap(content.getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
    }

    private static final int BACKUPS = 10;

    /** Keeps a copy of the current content, with its permissions, before it is replaced. */
    static void backup(Path file) throws IOException {
        if (!Files.exists(file)) return;
        Path directory = Files.createDirectories(file.toAbsolutePath().resolveSibling("backups"));
        var existing = backups(file);
        long next = existing.isEmpty() ? 1 : sequence(existing.getFirst()) + 1;
        Files.copy(file, directory.resolve(file.getFileName() + "." + next), StandardCopyOption.COPY_ATTRIBUTES);
        for (Path old : backups(file).stream().skip(BACKUPS).toList()) Files.delete(old);
    }

    /** Newest first. */
    static List<Path> backups(Path file) throws IOException {
        Path directory = file.toAbsolutePath().resolveSibling("backups");
        if (!Files.isDirectory(directory)) return List.of();
        String prefix = file.getFileName() + ".";
        try (var files = Files.list(directory)) {
            return files.filter(p -> p.getFileName().toString().startsWith(prefix) && sequence(p) > 0)
                    .sorted(Comparator.comparingLong(AtomicFiles::sequence).reversed()).toList();
        }
    }

    private static long sequence(Path backup) {
        String name = backup.getFileName().toString();
        String number = name.substring(name.lastIndexOf('.') + 1);
        try {
            return Long.parseLong(number);
        } catch (NumberFormatException notOurs) {
            return -1;
        }
    }

    /** Moves an unreadable file out of the way without losing it. */
    static void setAside(Path file) throws IOException {
        Files.move(file, file.resolveSibling(file.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Damaged bytes become replacement characters instead of an exception. */
    static List<String> readLenient(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().toList();
    }
}
