package com.pmcl.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileUtilsAtomicTest {

    @TempDir
    Path dir;

    @Test
    void failedReplaceKeepsTheOriginalFile() throws IOException {
        Path file = dir.resolve("save.json");
        Files.writeString(file, "{\"ok\":true}");

        assertThrows(IOException.class, () -> FileUtils.replaceAtomically(file, tmp -> {
            Files.writeString(tmp, "{\"ok\":false");
            throw new IOException("interrupted");
        }));

        assertEquals("{\"ok\":true}", Files.readString(file));
        try (var list = Files.list(dir)) {
            assertFalse(list.anyMatch(p -> p.getFileName().toString().contains(".tmp.")));
        }
    }

    @Test
    void successfulReplaceSwapsTheWholeFile() throws IOException {
        Path file = dir.resolve("save.json");
        Files.writeString(file, "old");
        FileUtils.atomicWriteString(file, "new");
        assertEquals("new", Files.readString(file));
        assertTrue(Files.isRegularFile(file));
    }
}
