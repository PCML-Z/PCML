package com.pmcl.core.instance;

import com.pmcl.core.LauncherConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceManagerTest {

    @TempDir
    Path temp;

    @Test
    void missingInstanceIdStaysStableAcrossScans() throws Exception {
        Path dir = temp.resolve("instances").resolve("Home");
        Files.createDirectories(dir.resolve("mods"));
        Files.writeString(dir.resolve("instance.json"), "{\"name\":\"家里的世界\",\"baseVersionId\":\"1.20.1\"}");
        InstanceManager instances = new InstanceManager(new LauncherConfig(temp));

        List<InstanceInfo> first = instances.listInstances();
        List<InstanceInfo> second = instances.listInstances();
        assertEquals(1, first.size());
        assertEquals(first.get(0).getInstanceId(), second.get(0).getInstanceId());
        assertEquals(InstanceInfo.stableIdFor(dir), first.get(0).getInstanceId());
        assertEquals("1.20.1", first.get(0).getBaseVersionId());
    }

    @Test
    void corruptInstanceJsonStaysOnDiskAndTheInstanceRemainsVisible() throws Exception {
        Path dir = temp.resolve("instances").resolve("Home");
        Files.createDirectories(dir.resolve("mods"));
        String raw = "{\"instanceId\":";
        Files.writeString(dir.resolve("instance.json"), raw);
        InstanceManager instances = new InstanceManager(new LauncherConfig(temp));

        List<InstanceInfo> listed = instances.listInstances();
        assertEquals(1, listed.size());
        assertEquals("Home", listed.get(0).getName());
        assertEquals(raw, Files.readString(dir.resolve("instance.json")));
        try (var backups = Files.list(dir)) {
            assertTrue(backups.anyMatch(p -> p.getFileName().toString().startsWith("instance.json.corrupt.")));
        }
    }
}
