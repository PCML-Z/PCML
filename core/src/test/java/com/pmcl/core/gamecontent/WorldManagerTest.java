package com.pmcl.core.gamecontent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldManagerTest {

    @TempDir
    Path tempDir;

    @Test
    void zipNamedDotZipDoesNotReplaceTheSavesFolder() throws IOException {
        WorldManager worlds = new WorldManager(tempDir);
        Path keep = worlds.getSavesDir().resolve("Keep");
        Files.createDirectories(keep);
        Files.writeString(keep.resolve("level.dat"), "ok");
        Path zip = tempDir.resolve(".zip");
        try (ZipOutputStream ignored = new ZipOutputStream(Files.newOutputStream(zip))) {
            // 空压缩包。名字去掉 .zip 后是空字符串。
        }
        assertThrows(IOException.class, () -> worlds.importWorld(zip));
        assertTrue(Files.isRegularFile(keep.resolve("level.dat")));
    }

    @Test
    void restoreReplacesTheWorldWithoutDeletingAnOlderBak() throws IOException {
        WorldManager worlds = new WorldManager(tempDir);
        Path world = worlds.getSavesDir().resolve("Home");
        Files.createDirectories(world);
        Files.writeString(world.resolve("level.dat"), "old");
        Path stale = worlds.getSavesDir().resolve("Home.bak");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("level.dat"), "stale");
        Path zip = tempDir.resolve("home.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("level.dat"));
            zos.write("new".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        worlds.restore(zip, "Home");
        assertEquals("new", Files.readString(world.resolve("level.dat")));
        assertEquals("stale", Files.readString(stale.resolve("level.dat")));
    }

    @Test
    void backupIsAFinishedZip() throws IOException {
        WorldManager worlds = new WorldManager(tempDir);
        Path world = worlds.getSavesDir().resolve("Home");
        Files.createDirectories(world);
        Files.writeString(world.resolve("level.dat"), "save");
        Path zip = worlds.backup(new WorldManager.WorldInfo("Home", world, 0, 4));
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            assertNotNull(archive.getEntry("level.dat"));
        }
        try (Stream<Path> leftover = Files.list(zip.getParent())) {
            assertTrue(leftover.noneMatch(p -> p.getFileName().toString().endsWith(".partial")));
        }
    }
}
