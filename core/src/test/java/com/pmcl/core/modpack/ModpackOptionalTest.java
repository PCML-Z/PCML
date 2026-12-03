package com.pmcl.core.modpack;

import com.pmcl.core.LauncherConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModpackOptionalTest {

    @TempDir
    Path temp;

    @Test
    void optionalModrinthFileCanBeSkippedAndRequiredStays() throws Exception {
        String json = """
                {
                  "formatVersion": 1,
                  "name": "Demo",
                  "dependencies": {"minecraft": "1.20.1", "fabric-loader": "0.15.7"},
                  "files": [
                    {"path": "mods/need.jar", "downloads": ["https://cdn.modrinth.com/data/need.jar"],
                     "env": {"client": "required"}},
                    {"path": "mods/maybe.jar", "downloads": ["https://cdn.modrinth.com/data/maybe.jar"],
                     "env": {"client": "optional"}},
                    {"path": "mods/server.jar", "downloads": ["https://cdn.modrinth.com/data/server.jar"],
                     "env": {"client": "unsupported"}}
                  ]
                }
                """;
        Path pack = temp.resolve("demo.mrpack");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(pack))) {
            zip.putNextEntry(new ZipEntry("modrinth.index.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        ModpackManager manager = new ModpackManager(new LauncherConfig(temp.resolve("work")), null, null, null, null, null);
        ModpackManager.ModpackPreview preview = manager.preview(pack);
        assertEquals(2, preview.files.size());
        assertTrue(preview.hasOptional());
        assertTrue(preview.files.get(0).required);
        assertFalse(preview.files.get(1).required);
        assertEquals("mods/maybe.jar", preview.files.get(1).path);

        List<ModpackManager.ModpackFile> files = List.of(
                new ModpackManager.ModpackFile("mods/need.jar", "", 1, "https://cdn.modrinth.com/need.jar", null, null),
                new ModpackManager.ModpackFile("mods/maybe.jar", "", 1, "https://cdn.modrinth.com/maybe.jar",
                        null, null, null, false));
        List<ModpackManager.ModpackFile> installed = ModpackManager.filesToInstall(
                files, Set.of("mods/need.jar", "mods/maybe.jar"));
        assertEquals(1, installed.size());
        assertEquals("mods/need.jar", installed.get(0).path);

        manager.setOptionalChooser(shown -> null);
        CompletionException failure = assertThrows(CompletionException.class,
                () -> manager.importModpack(pack, null).join());
        Throwable cursor = failure;
        boolean cancelled = false;
        while (cursor != null) {
            if (cursor.getMessage() != null && cursor.getMessage().contains("已取消导入")) cancelled = true;
            cursor = cursor.getCause();
        }
        assertTrue(cancelled);
        assertFalse(Files.isDirectory(temp.resolve("work").resolve("instances")));
    }
}
