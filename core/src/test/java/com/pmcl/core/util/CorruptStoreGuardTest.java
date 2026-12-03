package com.pmcl.core.util;

import com.pmcl.core.auth.ExternalAuthServerStore;
import com.pmcl.core.friend.FriendStore;
import com.pmcl.core.mail.MailAccountStore;
import com.pmcl.core.stats.PlayTimeTracker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 解析失败时原文件必须留在原地，下一次保存不能写成空列表。 */
class CorruptStoreGuardTest {

    @TempDir
    Path tempDir;

    @Test
    void mailDeleteDoesNotReplaceCorruptAccounts() throws Exception {
        Path file = tempDir.resolve("accounts.json");
        String original = "{\"accounts\":[";
        Files.writeString(file, original);
        MailAccountStore store = new MailAccountStore(tempDir);
        store.delete("any");
        assertEquals(original, Files.readString(file));
        assertSibling(tempDir, "accounts.json.corrupt.");
    }

    @Test
    void mailDeleteDraftDoesNotReplaceCorruptDrafts() throws Exception {
        Path file = tempDir.resolve("mail-drafts.json");
        String original = "[";
        Files.writeString(file, original);
        MailAccountStore store = new MailAccountStore(tempDir);
        store.deleteDraft("any");
        assertEquals(original, Files.readString(file));
        assertSibling(tempDir, "mail-drafts.json.corrupt.");
    }

    @Test
    void externalAuthLoadThrowsAndKeepsFile() throws Exception {
        Path file = tempDir.resolve("auth-servers.json");
        String original = "[";
        Files.writeString(file, original);
        ExternalAuthServerStore store = new ExternalAuthServerStore();
        assertThrows(IOException.class, () -> store.load(file));
        assertEquals(original, Files.readString(file));
        assertSibling(tempDir, "auth-servers.json.corrupt.");
    }

    @Test
    void friendAddDoesNotReplaceCorruptList() throws Exception {
        Path file = tempDir.resolve("friends.json");
        String original = "[";
        Files.writeString(file, original);
        FriendStore store = new FriendStore(tempDir);
        store.load();
        store.addFriend("AAAAA-AAAAA-AAAAA-AAAAA-AAAAA", "测试", "", 0);
        assertEquals(original, Files.readString(file));
        assertTrue(store.getAllFriends().isEmpty());
        assertSibling(tempDir, "friends.json.corrupt.");
    }

    @Test
    void playTimeRecordStartDoesNotReplaceCorruptFile() throws Exception {
        Path file = tempDir.resolve("playtime.json");
        String original = "{";
        Files.writeString(file, original);
        PlayTimeTracker tracker = new PlayTimeTracker(file);
        tracker.recordStart("1.20.1");
        assertEquals(original, Files.readString(file));
        assertEquals(0, tracker.getSessionCount());
        assertSibling(tempDir, "playtime.json.corrupt.");
    }

    private static void assertSibling(Path dir, String prefix) throws IOException {
        try (Stream<Path> siblings = Files.list(dir)) {
            assertTrue(siblings.anyMatch(path -> path.getFileName().toString().startsWith(prefix)));
        }
    }
}
