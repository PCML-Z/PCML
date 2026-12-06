package com.pmcl.core.gamecontent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptionsTxtWriterTest {

    @TempDir
    Path tempDir;

    @Test
    void updatingLanguageKeepsTheOtherLines() throws Exception {
        Path file = tempDir.resolve("options.txt");
        Files.writeString(file, "lang:en_us\nkey_key.forward:W\n");
        OptionsTxtWriter.writeOption(file, "lang", "zh_cn");
        String text = Files.readString(file);
        assertTrue(text.contains("lang:zh_cn"));
        assertTrue(text.contains("key_key.forward:W"));
        try (Stream<Path> leftover = Files.list(tempDir)) {
            assertFalse(leftover.anyMatch(p -> p.getFileName().toString().contains(".tmp.")));
        }
    }

    @Test
    void replacingTheWholeFileKeepsAConcurrentKey() throws Exception {
        Path file = tempDir.resolve("options.txt");
        Files.writeString(file, "lang:en_us\nkey_key.forward:W\n");
        OptionsTxtWriter.updateAll(file, text -> text + "pauseOnLostFocus:false\n");
        String text = Files.readString(file);
        assertTrue(text.contains("lang:en_us"));
        assertTrue(text.contains("key_key.forward:W"));
        assertTrue(text.contains("pauseOnLostFocus:false"));
        OptionsTxtWriter.writeOption(file, "lang", "zh_cn");
        text = Files.readString(file);
        assertTrue(text.contains("lang:zh_cn"));
        assertTrue(text.contains("pauseOnLostFocus:false"));
        assertTrue(text.contains("key_key.forward:W"));
    }
}
