package com.pmcl.core.realms;

import com.pmcl.core.auth.Account;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealmsClientTest {

    @Test
    void cookieCarriesTheSessionWithoutUuidDashes() {
        Account account = new Account("Alex", "11111111-2222-3333-4444-555555555555",
                "token-value", Account.AccountType.MICROSOFT);
        String cookie = RealmsClient.cookie(account, "1.20.1");
        assertTrue(cookie.contains("sid=token:token-value:11111111222233334444555555555555"));
        assertFalse(cookie.contains("11111111-2222"));
        assertTrue(cookie.contains("user=Alex"));
        assertTrue(cookie.contains("version=1.20.1"));
    }

    @Test
    void parsesWorldsBackupsAndInvites() {
        var worlds = RealmsClient.parseWorlds("""
                {"servers":[{"id":12,"name":"Home","owner":"Alex","motd":"hi","state":"OPEN",
                "expired":false,"daysLeft":3,"maxPlayers":10,"activeSlot":2}]}
                """);
        assertEquals(1, worlds.size());
        assertEquals(12, worlds.get(0).id);
        assertEquals("Home", worlds.get(0).name);
        assertEquals(2, worlds.get(0).activeSlot);

        var backups = RealmsClient.parseBackups("""
                {"backups":[{"backupId":"b1","size":40,"lastModifiedDate":9,
                "metadata":{"name":"Before update"}}]}
                """);
        assertEquals("Before update", backups.get(0).name);
        assertEquals("b1", backups.get(0).id);

        var invites = RealmsClient.parseInvites("""
                {"invites":[{"invitationId":"88","worldName":"Home","worldOwnerName":"Alex"}]}
                """);
        assertEquals("88", invites.get(0).id);
        assertEquals("Home", invites.get(0).worldName);
    }
}
