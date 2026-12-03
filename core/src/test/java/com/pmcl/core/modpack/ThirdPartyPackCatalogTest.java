package com.pmcl.core.modpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThirdPartyPackCatalogTest {

    @TempDir
    Path temp;

    @Test
    void safeRelativePathRejectsEscape() {
        assertEquals("", ThirdPartyPackCatalog.safeRel("../secret"));
        assertEquals("", ThirdPartyPackCatalog.safeRel("mods/../../outside.txt"));
        assertEquals("mods/example.jar", ThirdPartyPackCatalog.safeRel("./mods/example.jar"));
    }

    @Test
    void packUrlsStayOnKnownHosts() {
        assertTrue(ThirdPartyPackCatalog.allowedPackUrl(
                "https://files.feed-the-beast.com/packs/example.jar"));
        assertTrue(ThirdPartyPackCatalog.allowedPackUrl(
                "https://download.nodecdn.net/containers/atl/file.jar"));
        assertFalse(ThirdPartyPackCatalog.allowedPackUrl("http://files.feed-the-beast.com/a.jar"));
        assertFalse(ThirdPartyPackCatalog.allowedPackUrl("https://evil.example/a.jar"));
        assertTrue(ThirdPartyPackCatalog.technicHost("https://mirror-mods.technicpack.net/a.zip"));
        assertFalse(ThirdPartyPackCatalog.technicHost("https://files.feed-the-beast.com/a.zip"));
    }

    @Test
    void indexMarksOptionalAndMapsLoaders() {
        var optional = ThirdPartyPackCatalog.fileEntry(
                "mods/opt.jar", "https://files.feed-the-beast.com/opt.jar", "abc", 12, true);
        assertEquals("optional", optional.getAsJsonObject("env").get("client").getAsString());
        var release = new ThirdPartyPackCatalog.Release("1", "1.0", "1.20.1", "forge", "47.1.0");
        var index = ThirdPartyPackCatalog.baseIndex("Pack", release);
        var deps = index.getAsJsonObject("dependencies");
        assertEquals("1.20.1", deps.get("minecraft").getAsString());
        assertEquals("47.1.0", deps.get("forge").getAsString());
        assertEquals("0.15.7", ThirdPartyPackCatalog.baseIndex("P",
                new ThirdPartyPackCatalog.Release("2", "2", "1.20.1", "fabric", "0.15.7"))
                .getAsJsonObject("dependencies").get("fabric-loader").getAsString());
        assertEquals("21.1.1", ThirdPartyPackCatalog.baseIndex("P",
                new ThirdPartyPackCatalog.Release("3", "3", "1.21", "neoforge", "21.1.1"))
                .getAsJsonObject("dependencies").get("neoforge").getAsString());
        assertEquals("0.26.0", ThirdPartyPackCatalog.baseIndex("P",
                new ThirdPartyPackCatalog.Release("4", "4", "1.20.1", "quilt", "0.26.0"))
                .getAsJsonObject("dependencies").get("quilt-loader").getAsString());
    }

    @Test
    void extractZipDoesNotEscapeDestination() throws Exception {
        Path zip = temp.resolve("mods.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("../evil.txt"));
            out.write("nope".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("mods/ok.txt"));
            out.write("yes".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Path dest = temp.resolve("overrides");
        int copied = ThirdPartyPackCatalog.extractZip(zip, dest);
        assertEquals(1, copied);
        assertTrue(Files.exists(dest.resolve("mods/ok.txt")));
        assertFalse(Files.exists(temp.resolve("evil.txt")));
    }
}
