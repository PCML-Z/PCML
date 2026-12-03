package com.pmcl.core.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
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
