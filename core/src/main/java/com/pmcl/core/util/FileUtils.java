package com.pmcl.core.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

/** 文件清理等小工具。 */
public final class FileUtils {

    private FileUtils() {}

    /**
     * 复制一份 {@code 原名.corrupt.时间戳}，原文件留在原地。
     * 解析失败时调用：随后的保存不能把空内容写回原文件。
     */
    public static void copyCorruptSibling(Path file) {
        if (file == null || !Files.isRegularFile(file)) return;
        Path backup = file.resolveSibling(file.getFileName() + ".corrupt." + System.currentTimeMillis());
        try {
            Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
            System.err.println("[FileUtils] 可疑文件已复制至: " + backup);
        } catch (IOException e) {
            System.err.println("[FileUtils] 备份可疑文件失败: " + e.getMessage());
        }
    }

    /** 与目标同目录的临时文件名。每次调用都不同，避免两路写入抢同一个 .tmp。 */
    public static Path tempSibling(Path file) {
        return file.resolveSibling(file.getFileName() + ".tmp." + UUID.randomUUID());
    }

    /**
     * 把已经写完的临时文件换成目标。换名失败时目标文件保持原样。
     */
    public static void atomicMove(Path tmp, Path dest) throws IOException {
        try {
            Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 先写完临时文件再换名。进程在写入中途退出时，原来的文件还在。
     */
    public static void atomicWriteString(Path file, String content) throws IOException {
        atomicWriteBytes(file, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
    }

    /** 先写完临时文件再换名。写入中断时，原来的文件还在。 */
    public static void atomicWriteBytes(Path file, byte[] content) throws IOException {
        byte[] bytes = content == null ? new byte[0] : content;
        replaceAtomically(file, tmp -> Files.write(tmp, bytes));
    }

    /**
     * 把完整内容写到临时文件，成功后再换成目标。
     * {@code writer} 抛错或没写完时，目标文件保持原样，临时文件会被删掉。
     */
    public static void replaceAtomically(Path file, AtomicWriter writer) throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = tempSibling(file);
        try {
            writer.write(tmp);
            atomicMove(tmp, file);
        } catch (Exception e) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            if (e instanceof IOException io) throw io;
            if (e instanceof RuntimeException runtime) throw runtime;
            throw new IOException(e);
        }
    }

    @FunctionalInterface
    public interface AtomicWriter {
        void write(Path tempFile) throws IOException;
    }

    /** 递归删除目录（或单文件）；不存在则忽略。 */
    public static void deleteRecursively(Path path) {
        if (path == null || !Files.exists(path)) return;
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {}
            });
        } catch (IOException e) {
            System.err.println("[FileUtils] 删除失败 " + path + ": " + e.getMessage());
        }
    }
}
