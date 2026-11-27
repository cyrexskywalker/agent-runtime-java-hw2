package ru.mas.agent;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

final class RunStore {
    final Path directory;

    RunStore(Path directory) throws IOException {
        Files.createDirectories(directory);
        this.directory = directory.toRealPath();
    }

    private Path file(String id) {
        // CLI input cannot escape the state directory.
        UUID.fromString(id);

        return directory.resolve(id + ".json");
    }

    RunState load(String id) throws IOException {
        RunState state = Json.MAPPER.readValue(file(id).toFile(), RunState.class);

        if ((state.version != 1 && state.version != 2) || !id.equals(state.runId)) {
            throw new IOException("Unsupported or corrupt run state");
        }

        return state;
    }

    void save(RunState state) throws IOException {
        Path target = file(state.runId);
        Path temp = Files.createTempFile(directory, state.runId, ".tmp");

        try {
            byte[] bytes = Json.MAPPER.writeValueAsBytes(state);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);

                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }

                channel.force(true);
            }

            // Fail closed if the filesystem cannot support an atomic replacement.
            Files.move(
                    temp,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            try (FileChannel directoryChannel =
                    FileChannel.open(directory, StandardOpenOption.READ)) {
                directoryChannel.force(true);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    Lock lock(String id) throws IOException {
        file(id);
        FileChannel channel =
                FileChannel.open(
                        directory.resolve(id + ".lock"),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();

            if (lock == null) {
                throw new IOException("Run is already active in another process");
            }

            return new Lock(channel, lock);
        } catch (Exception e) {
            channel.close();
            throw e;
        }
    }

    record Lock(FileChannel channel, FileLock lock) implements AutoCloseable {
        public void close() throws IOException {
            lock.release();
            channel.close();
        }
    }
}
