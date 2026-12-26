package com.pmcl.core.auth;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {

    @Test
    void microsoftAvatarUsesMinecraftAvatarServiceWithCompactUuid() {
        Account account = new Account(
                "Notch", "069a79f4-44e9-4726-a5be-fca90e38aaf5", "token",
                Account.AccountType.MICROSOFT
        );

        assertEquals(
                "https://mc-heads.net/avatar/069a79f444e94726a5befca90e38aaf5/64",
                account.getAvatarUrl()
        );
        assertEquals(2, account.getAvatarUrls().length);
        assertEquals(
                "https://minotar.net/avatar/069a79f444e94726a5befca90e38aaf5/64",
                account.getAvatarUrls()[1]
        );
    }

    @Test
    void sameAccessTokenIsNotReusedAfter401() {
        long future = System.currentTimeMillis() + 3_600_000L;
        Account caller = ms("A2", "rt", future);
        Account cached = ms("A2", "rt", future);
        assertFalse(AuthService.canReuseMsRefreshCache(caller, cached, System.currentTimeMillis()));
    }

    @Test
    void concurrentWaiterReusesRotatedAccessToken() {
        long future = System.currentTimeMillis() + 3_600_000L;
        Account caller = ms("A1", "old-rt", future);
        Account cached = ms("A2", "new-rt", future);
        assertTrue(AuthService.canReuseMsRefreshCache(caller, cached, System.currentTimeMillis()));
    }

    @Test
    void expiredCacheIsNotReused() {
        long past = System.currentTimeMillis() - 1_000L;
        Account caller = ms("A1", "rt", past);
        Account cached = ms("A2", "rt", past);
        assertFalse(AuthService.canReuseMsRefreshCache(caller, cached, System.currentTimeMillis()));
    }

    @Test
    void corruptAccountFileIsKeptAndNotTreatedAsEmpty() throws Exception {
        Path dir = Files.createTempDirectory("pmcl-accounts-corrupt");
        Path file = dir.resolve("accounts.json");
        String raw = "{\"accounts\":[";
        Files.writeString(file, raw);
        AuthService auth = new AuthService();
        assertThrows(java.io.IOException.class, () -> auth.loadStore(file));
        assertEquals(raw, Files.readString(file));
        try (var listed = Files.list(dir)) {
            assertTrue(listed.anyMatch(p -> p.getFileName().toString().startsWith("accounts.json.corrupt.")));
        }
    }

    @Test
    void offlineAccountRoundTrip() throws Exception {
        Path dir = Files.createTempDirectory("pmcl-accounts-round");
        Path file = dir.resolve("accounts.json");
        AuthService auth = new AuthService();
        Account account = auth.offline("Steve");
        auth.saveStore(new AccountStore(List.of(account), account.getUuid()), file);
        AccountStore loaded = auth.loadStore(file);
        assertEquals(1, loaded.getAccounts().size());
        assertEquals("Steve", loaded.getAccounts().get(0).getUsername());
    }

    @Test
    void undecryptableAccountIsWrittenBackOnTheNextSave() throws Exception {
        Path dir = Files.createTempDirectory("pmcl-accounts-keep");
        Path file = dir.resolve("accounts.json");
        String raw = "{\"selected\":\"good\",\"accounts\":["
                + "{\"uuid\":\"good\",\"username\":\"Steve\",\"accessToken\":\"plain\",\"type\":\"OFFLINE\"},"
                + "{\"uuid\":\"bad\",\"username\":\"Alex\",\"accessToken\":\"enc:v1:aaaa\",\"type\":\"MICROSOFT\"}"
                + "]}";
        Files.writeString(file, raw);
        AuthService auth = new AuthService();
        AccountStore loaded = auth.loadStore(file);
        assertEquals(1, loaded.getAccounts().size());
        assertEquals("Steve", loaded.getAccounts().get(0).getUsername());
        assertTrue(loaded.hasCorruptedAccounts());

        Account extra = auth.offline("Notch");
        auth.saveStore(loaded.upsert(extra), file);
        String saved = Files.readString(file);
        assertTrue(saved.contains("enc:v1:aaaa"), saved);
        assertTrue(saved.contains("Notch"), saved);
        assertTrue(saved.contains("Steve"), saved);
    }

    @Test
    void brokenRefreshTokenIsNotDroppedOnSave() throws Exception {
        Path dir = Files.createTempDirectory("pmcl-accounts-refresh");
        Path file = dir.resolve("accounts.json");
        Files.writeString(file, "{\"accounts\":[{\"uuid\":\"s\",\"username\":\"Steve\","
                + "\"accessToken\":\"plain\",\"type\":\"OFFLINE\",\"msRefreshToken\":\"enc:v1:bbbb\"}]}");
        AuthService auth = new AuthService();
        AccountStore loaded = auth.loadStore(file);
        assertTrue(loaded.getAccounts().isEmpty());
        auth.saveStore(new AccountStore(java.util.List.of(), null), file);
        String saved = Files.readString(file);
        assertTrue(saved.contains("enc:v1:bbbb"), saved);
    }

    private static Account ms(String access, String refresh, long expiresAt) {
        return new Account("u", "uuid", access, Account.AccountType.MICROSOFT,
                "", "classic", "", "", refresh, expiresAt);
    }
}
