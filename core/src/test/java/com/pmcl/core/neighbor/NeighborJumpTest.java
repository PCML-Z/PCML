package com.pmcl.core.neighbor;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.backup.TimeMachine;
import com.pmcl.core.friend.FriendProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeighborJumpTest {

    @TempDir
    Path temp;

    @Test
    void onlyModrinthCdnJarsAreTrusted() {
        assertTrue(NeighborJump.trustedModUrl(
                "https://cdn.modrinth.com/data/abc/versions/def/mod.jar"));
        assertFalse(NeighborJump.trustedModUrl("http://cdn.modrinth.com/data/a/mod.jar"));
        assertFalse(NeighborJump.trustedModUrl("https://evil.example/mod.jar"));
        assertFalse(NeighborJump.trustedModUrl(
                "https://cdn.modrinth.com/data/../secret.jar"));
    }

    @Test
    void sanitizeDropsUntrustedUrlsAndPaths() {
        FriendProtocol.NeighborJump raw = new FriendProtocol.NeighborJump();
        raw.world = "Home\nworld";
        raw.folder = "New World";
        raw.game = "1.20.1";
        raw.loader = "Fabric";
        raw.loaderVersion = "0.15.7";
        raw.versionId = "1.20.1-fabric";
        raw.backend = "easytier";
        raw.invitation = "invite-1";
        FriendProtocol.NeighborJump.Mod good = new FriendProtocol.NeighborJump.Mod();
        good.name = "ok.jar";
        good.sha1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        good.url = "https://cdn.modrinth.com/data/p/versions/v/ok.jar";
        FriendProtocol.NeighborJump.Mod evil = new FriendProtocol.NeighborJump.Mod();
        evil.name = "../no.jar";
        evil.sha1 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        evil.url = "https://evil.example/no.jar";
        FriendProtocol.NeighborJump.Mod manual = new FriendProtocol.NeighborJump.Mod();
        manual.name = "local.jar";
        manual.sha1 = "cccccccccccccccccccccccccccccccccccccccc";
        manual.url = "https://evil.example/local.jar";
        raw.mods = List.of(good, evil, manual);

        FriendProtocol.NeighborJump clean = NeighborJump.sanitize(raw, "friend-1");
        assertEquals("friend-1", clean.from);
        assertEquals("Home world", clean.world);
        assertEquals("fabric", clean.loader);
        assertEquals("EASYTIER", clean.backend);
        assertEquals(2, clean.mods.size());
        assertEquals("https://cdn.modrinth.com/data/p/versions/v/ok.jar", clean.mods.get(0).url);
        assertEquals("", clean.mods.get(1).url);
    }

    @Test
    void diffIsSameOnlyWhenHashesMatch() {
        FriendProtocol.NeighborJump.Mod a = mod("a.jar", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        FriendProtocol.NeighborJump.Mod b = mod("b.jar", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        NeighborJump.Diff same = NeighborJump.diff(List.of(a), List.of(a));
        assertTrue(same.same());
        NeighborJump.Diff missing = NeighborJump.diff(List.of(a, b), List.of(a));
        assertEquals(1, missing.missing.size());
        assertFalse(missing.same());
    }

    @Test
    void detectLoaderReadsMavenCoordinates() {
        String json = "net.fabricmc:fabric-loader:0.15.7";
        assertEquals("fabric", NeighborJump.detectLoader("1.20.1-fabric", json)[0]);
        assertEquals("0.15.7", NeighborJump.detectLoader("1.20.1-fabric", json)[1]);
        assertEquals("forge", NeighborJump.detectLoader(
                "forge", "net.minecraftforge:forge:1.20.1-47.2.0")[0]);
        assertEquals("47.2.0", NeighborJump.detectLoader(
                "forge", "net.minecraftforge:forge:1.20.1-47.2.0")[1]);
    }

    @Test
    void mrpackKeepsOnlyTrustedFiles() throws Exception {
        FriendProtocol.NeighborJump card = new FriendProtocol.NeighborJump();
        card.world = "Home";
        card.game = "1.20.1";
        card.loader = "fabric";
        card.loaderVersion = "0.15.7";
        card.mods = List.of(
                mod("ok.jar", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        "https://cdn.modrinth.com/data/p/versions/v/ok.jar"),
                mod("local.jar", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                        "https://evil.example/local.jar"));
        Path pack = temp.resolve("jump.mrpack");
        NeighborJump.writeMrpack(card, pack);
        try (ZipFile zip = new ZipFile(pack.toFile())) {
            String index = new String(zip.getInputStream(zip.getEntry("modrinth.index.json"))
                    .readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(index.contains("ok.jar"));
            assertFalse(index.contains("evil.example"));
            assertTrue(index.contains("\"fabric-loader\":\"0.15.7\""));
        }
    }

    @Test
    void modrinthUrlRequiresMatchingSha1() {
        JsonObject version = JsonParser.parseString("""
                {"files":[
                  {"url":"https://cdn.modrinth.com/data/p/versions/v/ok.jar","primary":true,
                   "hashes":{"sha1":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}},
                  {"url":"https://evil.example/no.jar","hashes":{"sha1":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}}
                ]}
                """).getAsJsonObject();
        assertEquals("https://cdn.modrinth.com/data/p/versions/v/ok.jar",
                NeighborJump.modrinthUrl(version, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
        assertEquals("", NeighborJump.modrinthUrl(version, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"));
    }

    @Test
    void guardExpiresAndRoomMemoryRoundTrips() throws Exception {
        NeighborJump.Memory memory = new NeighborJump.Memory();
        memory.instanceId = "inst";
        memory.versionId = "1.20.1-fabric";
        memory.folder = "New World";
        memory.world = "Home";
        NeighborJump.rememberRoom(temp, "room-1", memory);
        assertEquals("New World", NeighborJump.room(temp, "room-1").folder);
        NeighborJump.writeGuard(temp, "snap-1");
        assertEquals("snap-1", NeighborJump.guardSnapshot(temp, System.currentTimeMillis()));
        assertEquals("", NeighborJump.guardSnapshot(temp, System.currentTimeMillis() + NeighborJump.GUARD_WINDOW_MS + 1000));
    }

    @Test
    void corruptStoreIsNotReplacedByTheNextRoom() throws Exception {
        Path file = temp.resolve("neighbor-jump.json");
        String broken = "{ \"rooms\": ";
        Files.writeString(file, broken);
        NeighborJump.Memory memory = new NeighborJump.Memory();
        memory.folder = "Home";
        assertThrows(java.io.IOException.class, () -> NeighborJump.rememberRoom(temp, "room-1", memory));
        assertThrows(java.io.IOException.class, () -> NeighborJump.writeGuard(temp, "snap-1"));
        assertThrows(java.io.IOException.class, () -> NeighborJump.clearGuard(temp));
        assertEquals(broken, Files.readString(file));
        assertEquals("", NeighborJump.guardSnapshot(temp, System.currentTimeMillis()));
    }

    @Test
    void pinBeforeChangeDoesNotRequireWorlds() throws Exception {
        Files.createDirectories(temp.resolve("mods"));
        Files.writeString(temp.resolve("mods").resolve("one.jar"), "jar");
        TimeMachine machine = new TimeMachine(temp);
        String id = NeighborJump.pinBeforeChange(machine);
        assertFalse(id.isBlank());
        assertTrue(machine.listSnapshots().get(0).pinned());
    }

    private static FriendProtocol.NeighborJump.Mod mod(String name, String sha1) {
        return mod(name, sha1, "");
    }

    private static FriendProtocol.NeighborJump.Mod mod(String name, String sha1, String url) {
        FriendProtocol.NeighborJump.Mod mod = new FriendProtocol.NeighborJump.Mod();
        mod.name = name;
        mod.sha1 = sha1;
        mod.url = url;
        return mod;
    }
}
