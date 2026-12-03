package com.pmcl.core.friend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FriendIdentityPersistenceTest {

    @TempDir
    Path tempDir;

    @Test
    void corruptIdentityIsNotReplaced() throws Exception {
        Path data = tempDir.resolve("friend-data");
        Files.createDirectories(data);
        Path file = data.resolve("identity.json");
        String original = "{";
        Files.writeString(file, original);
        FriendIdentityManager manager = new FriendIdentityManager(data);
        manager.initialize();
        manager.setDisplayName("replacement-name");
        assertEquals(original, Files.readString(file));
    }
}
