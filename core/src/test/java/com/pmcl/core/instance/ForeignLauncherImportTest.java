package com.pmcl.core.instance;

import com.pmcl.core.LauncherConfig;
import com.pmcl.core.auth.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForeignLauncherImportTest {

    @TempDir
    Path temp;

    @Test
    void copiesGameplayFilesFromOtherLaunchersAndLeavesMicrosoftTokensBehind() throws Exception {
        Path prism = temp.resolve("PrismLauncher");
        write(prism.resolve("accounts.json"), """
                {"accounts":[
                  {"type":"offline","username":"Steve"},
                  {"type":"microsoft","username":"Alex","accessToken":"secret-token","refreshToken":"refresh-secret"},
                  {"type":"yggdrasil","username":"Skin","uuid":"11111111-1111-1111-1111-111111111111",
                   "authServerUrl":"https://skin.example","accessToken":"skin-token"}
                ]}
                """);
        Path pack = prism.resolve("instances/pack");
        write(pack.resolve("instance.cfg"), "name=My Pack\n");
        write(pack.resolve("mmc-pack.json"), """
                {"components":[
                  {"uid":"net.minecraft","version":"1.20.1"},
                  {"uid":"net.fabricmc.fabric-loader","version":"0.15.7"}
                ]}
                """);
        write(pack.resolve("minecraft/mods/keep.txt"), "keep");
        write(pack.resolve("minecraft/logs/nope.txt"), "secret-log");
        write(pack.resolve("logs/nope.txt"), "also-secret");

        Path curse = temp.resolve("curse/Instances/CF");
        write(curse.resolve("minecraftinstance.json"), """
                {"name":"CF Pack","gameVersion":"1.19.2",
                 "baseModLoader":{"name":"forge-43.2.0","minecraftVersion":"1.19.2"}}
                """);
        write(curse.resolve("mods/keep.txt"), "cf");
        write(curse.resolve("logs/nope.txt"), "cf-log");

        Path modrinth = temp.resolve("theseus/profiles/abc");
        write(modrinth.resolve("profile.json"), """
                {"name":"MR Pack","game_version":"1.20.1","loader":"fabric","loader_version":"0.15.7"}
                """);
        write(modrinth.resolve("mods/keep.txt"), "mr");
        write(modrinth.resolve("logs/nope.txt"), "mr-log");

        Path hmcl = temp.resolve("hmcl-game");
        write(hmcl.resolve("hmcl.json"), "{}");
        write(hmcl.resolve("versions/1.20.1/1.20.1.json"), "{\"id\":\"1.20.1\"}");
        write(hmcl.resolve("mods/keep.txt"), "hmcl");
        write(hmcl.resolve("logs/nope.txt"), "hmcl-log");

        Path pcl = temp.resolve("pcl/versions/MyPCL");
        write(pcl.resolve("MyPCL.json"), "{\"id\":\"1.16.5\"}");
        write(pcl.resolve("PCL/note.txt"), "pcl");
        write(pcl.resolve("mods/keep.txt"), "pcl-mod");
        write(pcl.resolve("logs/nope.txt"), "pcl-log");

        List<ForeignLauncherImport.Found> found = new ArrayList<>();
        found.addAll(ForeignLauncherImport.scan(prism));
        found.addAll(ForeignLauncherImport.scan(temp.resolve("curse")));
        found.addAll(ForeignLauncherImport.scan(temp.resolve("theseus")));
        found.addAll(ForeignLauncherImport.scan(hmcl));
        found.addAll(ForeignLauncherImport.scan(temp.resolve("pcl")));
        assertEquals(5, found.size());

        InstanceManager instances = new InstanceManager(new LauncherConfig(temp.resolve("pmcl")));
        ForeignLauncherImport.Result result = ForeignLauncherImport.importAll(found, instances);
        assertEquals(5, result.instances.size());

        ForeignLauncherImport.Found prismFound = found.stream()
                .filter(item -> "prism".equals(item.source)).findFirst().orElseThrow();
        assertEquals("My Pack", prismFound.name);
        assertEquals("1.20.1", prismFound.gameVersion);
        assertEquals("fabric", prismFound.loader);
        Path copied = result.instances.stream()
                .filter(info -> "My Pack".equals(info.getName())).findFirst().orElseThrow().getInstanceDir();
        assertEquals("keep", Files.readString(copied.resolve("mods/keep.txt")));
        assertFalse(Files.exists(copied.resolve("logs/nope.txt")));

        assertTrue(result.instances.stream().anyMatch(info ->
                "CF Pack".equals(info.getName()) && "forge".equals(info.getLoader())
                        && Files.exists(info.getInstanceDir().resolve("mods/keep.txt"))
                        && !Files.exists(info.getInstanceDir().resolve("logs/nope.txt"))));
        assertTrue(result.instances.stream().anyMatch(info ->
                "MR Pack".equals(info.getName()) && "1.20.1".equals(info.getBaseVersionId())));
        assertTrue(result.instances.stream().anyMatch(info ->
                "hmcl".equals(found.stream().filter(item -> item.name.equals(info.getName())).map(item -> item.source).findFirst().orElse(""))
                        || "hmcl-game".equals(info.getName())));
        assertTrue(result.instances.stream().anyMatch(info -> "MyPCL".equals(info.getName())
                && "1.16.5".equals(info.getBaseVersionId())));

        assertEquals(List.of("Alex"), result.microsoftNames);
        assertEquals(2, result.accounts.size());
        assertTrue(result.accounts.stream().anyMatch(account ->
                account.getType() == Account.AccountType.OFFLINE && "Steve".equals(account.getUsername())
                        && account.getAccessToken().isEmpty()));
        assertTrue(result.accounts.stream().anyMatch(account ->
                account.getType() == Account.AccountType.YGGDRASIL
                        && "https://skin.example".equals(account.getAuthServerUrl())
                        && "skin-token".equals(account.getAccessToken())));
        assertTrue(result.accounts.stream().noneMatch(account ->
                "secret-token".equals(account.getAccessToken())
                        || "refresh-secret".equals(account.getMsRefreshToken())
                        || account.getType() == Account.AccountType.MICROSOFT));
    }

    private static void write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}
