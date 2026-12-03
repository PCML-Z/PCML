package com.pmcl.core.mods;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModTagStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void corruptTagsAreNotReplaced() throws Exception {
        Path file = tempDir.resolve("mod_tags.json");
        String original = "{\"sodium.jar\":";
        Files.writeString(file, original);
        ModTagStore store = new ModTagStore(file);
        store.setTags("sodium.jar", List.of("性能"));
        assertEquals(original, Files.readString(file));
        assertTrue(store.getTags("sodium.jar").isEmpty());
    }
}
