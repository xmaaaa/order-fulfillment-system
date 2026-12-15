package com.ofs.ai.aftersales;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;

import static java.nio.file.StandardOpenOption.*;

/**
 * 人工确认 B 的文件检查点存储：一个 task-... 对应一个 JSON 文件，进程重启后可继续读取。
 * 对照 PendingActionStore：后者保存 act-... 到内存 Map，重启即丢失。
 * 当前仅支持单进程，一个操作系统文件锁阻止两个 JVM 同时使用同一目录。
 */
@Component
public class TaskStore implements AutoCloseable {
    private final Path directory;
    private final ObjectMapper mapper;
    private final FileChannel lockChannel;
    private final FileLock lock;

    public TaskStore(@Value("${after-sales.task-directory:./data/after-sales}") String path, ObjectMapper mapper) throws IOException {
        this.directory = Path.of(path).toAbsolutePath();
        this.mapper = mapper;
        Files.createDirectories(directory);
        lockChannel = FileChannel.open(directory.resolve(".lock"), CREATE, WRITE);
        FileLock acquired;
        try {
            acquired = lockChannel.tryLock();
        } catch (RuntimeException | IOException e) {
            lockChannel.close();
            throw e;
        }
        if (acquired == null) {
            lockChannel.close();
            throw new IllegalStateException("Task directory is already in use");
        }
        lock = acquired;
    }

    public synchronized <T> T exclusive(Supplier<T> action) { return action.get(); }

    public synchronized AfterSalesTask get(String id) {
        if (id == null || !id.matches("task-[a-f0-9-]{36}")) throw new IllegalArgumentException("Invalid task ID");
        try {
            return mapper.readValue(directory.resolve(id + ".json").toFile(), AfterSalesTask.class);
        } catch (NoSuchFileException | java.io.FileNotFoundException e) {
            throw new IllegalArgumentException("Task not found");
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public synchronized void save(AfterSalesTask task) {
        Path temp = null;
        try {
            byte[] bytes = mapper.writeValueAsBytes(task);
            temp = Files.createTempFile(directory, "checkpoint-", ".tmp");
            try (FileChannel channel = FileChannel.open(temp, WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            // No non-atomic fallback: fail before invoking an external write if checkpoints cannot be persisted.
            Files.move(temp, directory.resolve(task.id() + ".json"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) { throw new UncheckedIOException(e); }
        finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
        }
    }

    @Override @PreDestroy
    public synchronized void close() throws IOException { lock.release(); lockChannel.close(); }
}

