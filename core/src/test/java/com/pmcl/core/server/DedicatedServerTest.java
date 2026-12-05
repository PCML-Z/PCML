package com.pmcl.core.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.pmcl.core.LauncherConfig;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DedicatedServerTest {

    @TempDir
    Path temp;

    @Test
    void eulaIsAcceptedOnlyAfterAnExplicitFile() throws Exception {
        assertFalse(DedicatedServerManager.eulaAccepted(temp));
        Files.writeString(temp.resolve("eula.txt"), "# eula=true\neula=false\n");
        assertFalse(DedicatedServerManager.eulaAccepted(temp));
        DedicatedServerManager.writeEula(temp);
        assertTrue(DedicatedServerManager.eulaAccepted(temp));
        assertTrue(Files.readString(temp.resolve("eula.txt")).contains("https://aka.ms/MinecraftEULA"));
    }

    @Test
    void startCommandPrefersForgeScriptThenServerJar() throws Exception {
        Files.writeString(temp.resolve("server.jar"), "jar");
        var jar = DedicatedServerManager.startCommand(temp, 1024, "java");
        assertTrue(jar.contains("-jar"));
        assertTrue(jar.contains("nogui"));
        assertTrue(jar.contains("-Xmx1024M"));
        Files.writeString(temp.resolve("run.sh"), "echo hi\n");
        var script = DedicatedServerManager.startCommand(temp, 1024, "java");
        assertTrue(script.get(0).equals("sh") || script.get(0).equals("cmd"));
        assertFalse(script.contains("-jar"));
    }

    @Test
    void aThrowingLogListenerDoesNotLoseTheProcess() throws Exception {
        Path work = temp.resolve("work");
        Path dir = work.resolve("servers").resolve("hold");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("eula.txt"), "eula=true\n");
        Files.writeString(dir.resolve("run.sh"), "echo hello\nsleep 30\n");
        DedicatedServerManager manager = new DedicatedServerManager(new LauncherConfig(work), null, null);
        try {
            manager.start("hold", line -> { throw new IllegalStateException("listener"); });
            assertTrue(manager.running("hold"));
            assertThrows(java.io.IOException.class, () -> manager.start("hold", line -> { }));
            assertTrue(manager.running("hold"));
        } finally {
            manager.stop("hold");
        }
        assertFalse(manager.running("hold"));
    }
}
