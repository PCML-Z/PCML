package com.pmcl.core.kernel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class KernelManagerTest {

    @TempDir
    Path tempDir;

    @Test
    void launchCommandUsesDotnetForDllAndTheFileItselfOtherwise() {
        Path dll = tempDir.resolve("Demo.dll");
        Path exe = tempDir.resolve("demo.exe");
        Path bin = tempDir.resolve("demo-bin");
        assertEquals(List.of("dotnet", dll.toAbsolutePath().normalize().toString()),
                KernelManager.launchCommand("csharp", dll));
        assertEquals(List.of(exe.toAbsolutePath().normalize().toString()),
                KernelManager.launchCommand("csharp", exe));
        assertEquals(List.of(bin.toAbsolutePath().normalize().toString()),
                KernelManager.launchCommand("rust", bin));
    }

    @Test
    void rejectsUnknownRuntimeAndZipSlip() throws Exception {
        Path folder = tempDir.resolve("bad-runtime");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"bad-runtime","name":"Bad","version":"1.0.0","runtime":"go","entry":"a","artifact":"a"}
                """);
        Files.writeString(folder.resolve("a"), "x");
        KernelManager manager = new KernelManager(tempDir.resolve("kernels"));
        KernelException rejected = assertThrows(KernelException.class, () -> manager.install(folder));
        assertEquals("invalid_runtime", rejected.code());

        Path zip = tempDir.resolve("slip.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("../escaped.txt"));
            out.write("nope".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("pmcl-kernel.json"));
            out.write("""
                    {"id":"slip","name":"Slip","version":"1.0.0","runtime":"rust","artifact":"demo"}
                    """.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        KernelException slip = assertThrows(KernelException.class, () -> manager.install(zip));
        assertEquals("invalid_entry", slip.code());
        assertFalse(Files.exists(tempDir.resolve("escaped.txt")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rustKernelStaysRunningAfterHello() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "测试需要 JDK 的 javac");
        Path classes = tempDir.resolve("hello-classes");
        Files.createDirectories(classes);
        Path hello = tempDir.resolve("HelloProcess.java");
        Files.writeString(hello, """
                public class HelloProcess {
                    public static void main(String[] args) throws Exception {
                        System.out.println("{\\"ok\\":true}");
                        System.out.flush();
                        Thread.sleep(60000);
                    }
                }
                """);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), hello.toString()));
        Path folder = tempDir.resolve("rust-src");
        Files.createDirectories(folder);
        Path script = folder.resolve("hello.sh");
        Files.writeString(script, "#!/bin/sh\nexec java -cp '" + classes + "' HelloProcess\n");
        Files.setPosixFilePermissions(script, EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"hello-rust","name":"Hello","version":"1.0.0","runtime":"rust","artifact":"hello.sh"}
                """);
        KernelManager manager = new KernelManager(tempDir.resolve("kernels"));
        try {
            manager.install(folder);
            KernelManager.Installed enabled = manager.setEnabled("hello-rust", true);
            assertEquals(KernelManager.HEALTH_READY, enabled.getHealth(), enabled.getDetail());
            assertTrue(enabled.isEnabled());
        } finally {
            if (!manager.list().isEmpty()) manager.remove("hello-rust");
        }
        assertTrue(manager.list().isEmpty());
    }

    @Test
    void javaKernelStartsAndStopsInsideTheLauncher() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "测试需要 JDK 的 javac");
        Path classes = tempDir.resolve("classes");
        Files.createDirectories(classes);
        Path source = tempDir.resolve("DemoKernel.java");
        Files.writeString(source, """
                package demo;
                import com.pmcl.plugin.kernel.KernelHost;
                import com.pmcl.plugin.kernel.LauncherKernel;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                public class DemoKernel implements LauncherKernel {
                    private KernelHost host;
                    public String id() { return "demo-kernel"; }
                    public void start(KernelHost host) {
                        this.host = host;
                        try {
                            Files.writeString(host.dataDirectory().resolve("started.txt"), "ok", StandardCharsets.UTF_8);
                        } catch (Exception e) { throw new RuntimeException(e); }
                    }
                    public void stop() {
                        try {
                            Files.writeString(host.dataDirectory().resolve("stopped.txt"), "ok", StandardCharsets.UTF_8);
                        } catch (Exception ignored) {}
                    }
                }
                """);
        int compiled = compiler.run(null, null, null, "-d", classes.toString(),
                "-cp", System.getProperty("java.class.path"), source.toString());
        assertEquals(0, compiled, "示例内核应能和 PMCL 的接口一起编译");

        Path jar = tempDir.resolve("demo-kernel.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("pmcl-kernel.json"));
            out.write("""
                    {"id":"demo-kernel","name":"Demo","version":"1.0.0","runtime":"java","entry":"demo.DemoKernel"}
                    """.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            Path classFile = classes.resolve("demo").resolve("DemoKernel.class");
            out.putNextEntry(new JarEntry("demo/DemoKernel.class"));
            out.write(Files.readAllBytes(classFile));
            out.closeEntry();
        }

        KernelManager manager = new KernelManager(tempDir.resolve("kernels"));
        KernelManager.Installed installed = manager.install(jar);
        assertEquals("demo-kernel.jar", installed.getManifest().getArtifact());
        KernelManager.Installed enabled = manager.setEnabled("demo-kernel", true);
        assertEquals(KernelManager.HEALTH_READY, enabled.getHealth());
        Path data = tempDir.resolve("kernels").resolve("demo-kernel").resolve("data");
        assertEquals("ok", Files.readString(data.resolve("started.txt")).strip());
        manager.setEnabled("demo-kernel", false);
        assertEquals("ok", Files.readString(data.resolve("stopped.txt")).strip());
        assertEquals(KernelManager.HEALTH_DISABLED, manager.list().get(0).getHealth());
    }

    @Test
    void javaKernelStartsTheGameWithoutStayingEnabled() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "测试需要 JDK 的 javac");
        Path classes = tempDir.resolve("launch-classes");
        Files.createDirectories(classes);
        Path source = tempDir.resolve("LaunchKernel.java");
        Files.writeString(source, """
                package demo;
                import com.pmcl.plugin.kernel.KernelHost;
                import com.pmcl.plugin.kernel.LauncherKernel;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import java.util.Map;
                public class LaunchKernel implements LauncherKernel {
                    public String id() { return "launch-kernel"; }
                    public Process launch(KernelHost host, List<String> command, Path directory,
                                          Map<String, String> environment, Path appendLog,
                                          boolean discardOutput) throws Exception {
                        Files.writeString(host.dataDirectory().resolve("launched.txt"),
                                String.join("\\n", command), StandardCharsets.UTF_8);
                        return LauncherKernel.super.launch(host, command, directory, environment, appendLog, discardOutput);
                    }
                }
                """);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(),
                "-cp", System.getProperty("java.class.path"), source.toString()));
        Path echo = tempDir.resolve("EchoGame.java");
        Files.writeString(echo, """
                import java.nio.file.Files;
                import java.nio.file.Path;
                public class EchoGame {
                    public static void main(String[] args) throws Exception {
                        Files.writeString(Path.of(args[0]), System.getenv().getOrDefault("PMCL_KERNEL_MARK", ""));
                        System.out.println("game-ready");
                    }
                }
                """);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), echo.toString()));

        Path jar = tempDir.resolve("launch-kernel.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("pmcl-kernel.json"));
            out.write("""
                    {"id":"launch-kernel","name":"Launch","version":"1.0.0","runtime":"java","entry":"demo.LaunchKernel"}
                    """.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new JarEntry("demo/LaunchKernel.class"));
            out.write(Files.readAllBytes(classes.resolve("demo").resolve("LaunchKernel.class")));
            out.closeEntry();
        }
        Path marker = tempDir.resolve("played.txt");
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        KernelManager manager = new KernelManager(tempDir.resolve("kernels"));
        manager.install(jar);
        Process game = manager.launchGame("launch-kernel",
                List.of(javaBin, "-cp", classes.toString(), "EchoGame", marker.toString()),
                tempDir, Map.of("PMCL_KERNEL_MARK", "from-kernel"), null, false);
        String output = new String(game.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, game.waitFor());
        assertTrue(output.contains("game-ready"));
        assertEquals("from-kernel", Files.readString(marker).strip());
        assertTrue(Files.readString(tempDir.resolve("kernels/launch-kernel/data/launched.txt")).contains("EchoGame"));
        assertFalse(manager.list().get(0).isEnabled());
        assertFalse(Files.exists(tempDir.resolve("kernels/state.json")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void nativeKernelTakesTheLaunchAndCanRefuseIt() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "测试需要 JDK 的 javac");
        Path classes = tempDir.resolve("native-classes");
        Files.createDirectories(classes);
        Path shim = tempDir.resolve("LaunchShim.java");
        Files.writeString(shim, """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Path;
                import java.util.ArrayList;
                import java.util.List;
                public class LaunchShim {
                    public static void main(String[] args) throws Exception {
                        String line = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
                        if (line == null || !line.contains("\\"op\\":\\"launch\\"")) {
                            System.err.println("{\\"ok\\":false,\\"error\\":\\"missing launch\\"}");
                            System.err.flush();
                            System.exit(2);
                        }
                        List<String> command = commandOf(line);
                        String directory = field(line, "directory");
                        String mark = field(line, "PMCL_KERNEL_MARK");
                        System.err.println("{\\"ok\\":true}");
                        System.err.flush();
                        ProcessBuilder builder = new ProcessBuilder(command);
                        if (!directory.isEmpty()) builder.directory(Path.of(directory).toFile());
                        if (!mark.isEmpty()) builder.environment().put("PMCL_KERNEL_MARK", mark);
                        builder.redirectErrorStream(true);
                        builder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        System.exit(builder.start().waitFor());
                    }
                    static String field(String json, String name) {
                        String key = "\\"" + name + "\\":\\"";
                        int start = json.indexOf(key);
                        if (start < 0) return "";
                        StringBuilder out = new StringBuilder();
                        boolean escape = false;
                        for (int i = start + key.length(); i < json.length(); i++) {
                            char c = json.charAt(i);
                            if (escape) { out.append(c); escape = false; continue; }
                            if (c == '\\\\') { escape = true; continue; }
                            if (c == '"') break;
                            out.append(c);
                        }
                        return out.toString();
                    }
                    static List<String> commandOf(String json) {
                        int key = json.indexOf("\\"command\\"");
                        int left = json.indexOf('[', key);
                        int right = json.indexOf(']', left);
                        List<String> command = new ArrayList<>();
                        if (left < 0 || right < 0) return command;
                        StringBuilder current = null;
                        boolean escape = false;
                        for (int i = left + 1; i < right; i++) {
                            char c = json.charAt(i);
                            if (current == null) {
                                if (c == '"') current = new StringBuilder();
                                continue;
                            }
                            if (escape) { current.append(c); escape = false; continue; }
                            if (c == '\\\\') { escape = true; continue; }
                            if (c == '"') { command.add(current.toString()); current = null; continue; }
                            current.append(c);
                        }
                        return command;
                    }
                }
                """);
        Path refuse = tempDir.resolve("RefuseLaunch.java");
        Files.writeString(refuse, """
                public class RefuseLaunch {
                    public static void main(String[] args) {
                        System.err.println("{\\"ok\\":false,\\"error\\":\\"refused\\"}");
                        System.err.flush();
                    }
                }
                """);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), shim.toString(), refuse.toString()));
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path folder = tempDir.resolve("native-src");
        Files.createDirectories(folder);
        Path script = folder.resolve("launch.sh");
        Files.writeString(script, "#!/bin/sh\nexec '" + javaBin + "' -cp '" + classes + "' LaunchShim\n");
        Files.setPosixFilePermissions(script, EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"launch-rust","name":"LaunchRust","version":"1.0.0","runtime":"rust","artifact":"launch.sh"}
                """);
        Path echo = tempDir.resolve("EchoGame.java");
        if (!Files.exists(echo)) {
            Files.writeString(echo, """
                    import java.nio.file.Files;
                    import java.nio.file.Path;
                    public class EchoGame {
                        public static void main(String[] args) throws Exception {
                            Files.writeString(Path.of(args[0]), System.getenv().getOrDefault("PMCL_KERNEL_MARK", ""));
                            System.out.println("game-ready");
                        }
                    }
                    """);
            assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), echo.toString()));
        } else {
            assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), echo.toString()));
        }
        KernelManager manager = new KernelManager(tempDir.resolve("native-kernels"));
        manager.install(folder);
        Path marker = tempDir.resolve("native-played.txt");
        Process game = manager.launchGame("launch-rust",
                List.of(javaBin, "-cp", classes.toString(), "EchoGame", marker.toString()),
                tempDir, Map.of("PMCL_KERNEL_MARK", "from-native"), null, false);
        String output = new String(game.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, game.waitFor(), output);
        assertTrue(output.contains("game-ready"), output);
        assertEquals("from-native", Files.readString(marker).strip());
        assertFalse(manager.list().get(0).isEnabled());

        Path refusedDir = tempDir.resolve("refused-src");
        Files.createDirectories(refusedDir);
        Path refusedScript = refusedDir.resolve("refuse.sh");
        Files.writeString(refusedScript, "#!/bin/sh\nexec '" + javaBin + "' -cp '" + classes + "' RefuseLaunch\n");
        Files.setPosixFilePermissions(refusedScript, EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        Files.writeString(refusedDir.resolve("pmcl-kernel.json"), """
                {"id":"refuse-rust","name":"Refuse","version":"1.0.0","runtime":"rust","artifact":"refuse.sh"}
                """);
        manager.install(refusedDir);
        KernelException rejected = assertThrows(KernelException.class, () -> manager.launchGame(
                "refuse-rust", List.of(javaBin, "-version"), tempDir, Map.of(), null, false));
        assertEquals("launch_failed", rejected.code());
        assertTrue(rejected.detail().contains("refused"), rejected.detail());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void helloOnlyKernelDoesNotCountAsTakingTheLaunch() throws Exception {
        Path dir = tempDir.resolve("hello-only");
        Files.createDirectories(dir);
        Path script = dir.resolve("hello.sh");
        Files.writeString(script, "#!/bin/sh\nread line\necho '{\"ok\":true}'\nexec sleep 60\n");
        Files.setPosixFilePermissions(script, EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        Files.writeString(dir.resolve("pmcl-kernel.json"), """
                {"id":"hello-only","name":"Hello","version":"1.0.0","runtime":"rust","artifact":"hello.sh"}
                """);
        KernelManager manager = new KernelManager(tempDir.resolve("hello-kernels"));
        manager.install(dir);
        long start = System.nanoTime();
        KernelException rejected = assertThrows(KernelException.class, () -> manager.launchGame(
                "hello-only", List.of("/usr/bin/true"), tempDir, Map.of(), null, false));
        long elapsedMillis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertEquals("launch_unsupported", rejected.code());
        assertTrue(elapsedMillis < 5000, "waited " + elapsedMillis + "ms");
    }

    @Test
    void corruptStateIsNotReplacedWhenEnabled() throws Exception {
        Path root = tempDir.resolve("corrupt-kernels");
        Files.createDirectories(root);
        String original = "{\"enabled\":[";
        Files.writeString(root.resolve("state.json"), original);
        Path folder = tempDir.resolve("corrupt-pkg");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"demo","name":"Demo","version":"1.0.0","runtime":"java","entry":"demo.Kernel","artifact":"demo.jar"}
                """);
        Files.write(folder.resolve("demo.jar"), new byte[] {1, 2, 3});
        KernelManager manager = new KernelManager(root);
        manager.install(folder);
        manager.setEnabled("demo", true);
        assertEquals(original, Files.readString(root.resolve("state.json")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void reinstallKeepsDataAndAFailedCopyLeavesTheOldKernel() throws Exception {
        Path root = tempDir.resolve("swap-kernels");
        KernelManager manager = new KernelManager(root);
        manager.install(rustPackage(tempDir.resolve("v1"), "demo", "1.0.0"));
        Path data = root.resolve("demo").resolve("data");
        Files.createDirectories(data);
        Files.writeString(data.resolve("keep.txt"), "safe");

        Path broken = tempDir.resolve("v2");
        Files.createDirectories(broken);
        Files.writeString(broken.resolve("pmcl-kernel.json"), """
                {"id":"demo","name":"Demo","version":"2.0.0","runtime":"rust","artifact":"run.sh"}
                """);
        Files.writeString(broken.resolve("run.sh"), "#!/bin/sh\nexit 0\n");
        executable(broken.resolve("run.sh"));
        Path secret = broken.resolve("secret.bin");
        Files.write(secret, new byte[] {1});
        Files.setPosixFilePermissions(secret, EnumSet.noneOf(PosixFilePermission.class));
        assertThrows(IOException.class, () -> manager.install(broken));
        assertEquals("1.0.0", manager.list().get(0).getManifest().getVersion());
        assertEquals("safe", Files.readString(data.resolve("keep.txt")));

        Files.delete(secret);
        manager.install(rustPackage(tempDir.resolve("v3"), "demo", "3.0.0"));
        assertEquals("3.0.0", manager.list().get(0).getManifest().getVersion());
        assertEquals("safe", Files.readString(data.resolve("keep.txt")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void listingStaysResponsiveWhileAKernelIsStillAnswering() throws Exception {
        Path folder = tempDir.resolve("slow-src");
        Files.createDirectories(folder);
        Path script = folder.resolve("slow.sh");
        Files.writeString(script, "#!/bin/sh\nsleep 2\necho '{\"ok\":true}' >&2\ncat >/dev/null\n");
        executable(script);
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"slow-rust","name":"Slow","version":"1.0.0","runtime":"rust","artifact":"slow.sh"}
                """);
        KernelManager manager = new KernelManager(tempDir.resolve("slow-kernels"));
        manager.install(folder);
        Thread launch = new Thread(() -> {
            try {
                Process game = manager.launchGame("slow-rust", List.of("/usr/bin/true"), tempDir, Map.of(), null, false);
                game.destroyForcibly();
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        launch.start();
        Thread.sleep(200);
        long started = System.nanoTime();
        assertFalse(manager.list().isEmpty());
        long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsed < 1000, "list waited " + elapsed + "ms");
        launch.join(5000);
    }

    @Test
    void leftoverStageDirectoryIsRemoved() throws Exception {
        Path root = tempDir.resolve("stage-kernels");
        Files.createDirectories(root.resolve(".pmcl-stage-old"));
        Files.writeString(root.resolve(".pmcl-stage-old/pmcl-kernel.json"), """
                {"id":"ghost","name":"Ghost","version":"1.0.0","runtime":"rust","artifact":"run.sh"}
                """);
        KernelManager manager = new KernelManager(root);
        assertTrue(manager.list().isEmpty());
        assertFalse(Files.exists(root.resolve(".pmcl-stage-old")));
    }

    @Test
    void interruptedReplaceIsRestoredOnNextStart() throws Exception {
        Path root = tempDir.resolve("recover-kernels");
        KernelManager manager = new KernelManager(root);
        manager.install(rustPackage(tempDir.resolve("recover-pkg"), "demo", "1.0.0"));
        Path data = root.resolve("demo").resolve("data");
        Files.createDirectories(data);
        Files.writeString(data.resolve("keep.txt"), "safe");
        Path retired = root.resolve(".pmcl-retired-demo-10");
        Files.move(root.resolve("demo"), retired);
        Files.createDirectories(root.resolve("demo"));
        Files.writeString(root.resolve("demo").resolve("broken.txt"), "partial");

        KernelManager again = new KernelManager(root);
        assertEquals("1.0.0", again.list().get(0).getManifest().getVersion());
        assertEquals("safe", Files.readString(root.resolve("demo").resolve("data").resolve("keep.txt")));
        assertFalse(Files.exists(retired));
        assertFalse(Files.exists(root.resolve("demo").resolve("broken.txt")));
    }

    @Test
    void retiredDataIsCopiedBackWhenTheNewTreeHasNoCopy() throws Exception {
        Path root = tempDir.resolve("merge-kernels");
        KernelManager manager = new KernelManager(root);
        manager.install(rustPackage(tempDir.resolve("merge-pkg"), "demo", "1.0.0"));
        Path data = root.resolve("demo").resolve("data");
        Files.createDirectories(data);
        Files.writeString(data.resolve("keep.txt"), "safe");
        Path retired = root.resolve(".pmcl-retired-demo-4");
        Files.move(root.resolve("demo"), retired);
        manager.install(rustPackage(tempDir.resolve("merge-pkg-2"), "demo", "2.0.0"));

        KernelManager again = new KernelManager(root);
        assertEquals("2.0.0", again.list().get(0).getManifest().getVersion());
        assertEquals("safe", Files.readString(root.resolve("demo").resolve("data").resolve("keep.txt")));
        assertFalse(Files.exists(retired));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void failedProbeKeepsTheKernelThatIsAlreadyRunning() throws Exception {
        Path root = tempDir.resolve("probe-kernels");
        KernelManager manager = new KernelManager(root);
        try {
            manager.install(sleeperPackage(tempDir.resolve("sleeper"), "stay"));
            assertEquals(KernelManager.HEALTH_READY, manager.setEnabled("stay", true).getHealth());
            long pid = Long.parseLong(Files.readString(root.resolve("stay").resolve("data").resolve("pid")).strip());
            assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
            Files.writeString(root.resolve("stay").resolve("data").resolve("fail-next"), "1");
            KernelManager.Installed again = manager.setEnabled("stay", true);
            assertEquals(KernelManager.HEALTH_READY, again.getHealth());
            assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        } finally {
            manager.stopAll();
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void failedReinstallRestartsTheKernelThatWasAlreadyRunning() throws Exception {
        Path root = tempDir.resolve("restart-kernels");
        KernelManager manager = new KernelManager(root);
        Path secret = root.resolve("stay").resolve("data").resolve("secret.bin");
        try {
            manager.install(sleeperPackage(tempDir.resolve("sleeper-restart"), "stay"));
            assertEquals(KernelManager.HEALTH_READY, manager.setEnabled("stay", true).getHealth());
            Path data = root.resolve("stay").resolve("data");
            Files.writeString(data.resolve("keep.txt"), "safe");
            Files.write(secret, new byte[] {1});
            Files.setPosixFilePermissions(secret, EnumSet.noneOf(PosixFilePermission.class));
            assertThrows(IOException.class,
                    () -> manager.install(rustPackage(tempDir.resolve("next"), "stay", "2.0.0")));
            assertEquals("1.0.0", manager.list().get(0).getManifest().getVersion());
            assertEquals("safe", Files.readString(data.resolve("keep.txt")));
            assertEquals(KernelManager.HEALTH_READY, manager.list().get(0).getHealth());
            long pid = Long.parseLong(Files.readString(data.resolve("pid")).strip());
            assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        } finally {
            manager.stopAll();
            if (Files.exists(secret)) {
                Files.setPosixFilePermissions(secret, EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            }
        }
    }

    @Test
    void disablingDuringLaunchDoesNotCloseTheKernelLoader() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "测试需要 JDK 的 javac");
        Path classes = tempDir.resolve("hold-classes");
        Files.createDirectories(classes);
        Path source = tempDir.resolve("HoldKernel.java");
        Files.writeString(source, """
                package demo;
                import com.pmcl.plugin.kernel.KernelHost;
                import com.pmcl.plugin.kernel.LauncherKernel;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import java.util.Map;
                public class HoldKernel implements LauncherKernel {
                    public String id() { return "hold-kernel"; }
                    public Process launch(KernelHost host, List<String> command, Path directory,
                                          Map<String, String> environment, Path appendLog,
                                          boolean discardOutput) throws Exception {
                        Files.writeString(host.dataDirectory().resolve("entered.txt"), "1", StandardCharsets.UTF_8);
                        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
                        while (!Files.exists(host.dataDirectory().resolve("release"))) {
                            if (System.nanoTime() > deadline) throw new IllegalStateException("release");
                            Thread.sleep(20);
                        }
                        Class.forName("demo.Helper", true, HoldKernel.class.getClassLoader());
                        Files.writeString(host.dataDirectory().resolve("helper.txt"),
                                Helper.token(), StandardCharsets.UTF_8);
                        return LauncherKernel.super.launch(host, command, directory, environment, appendLog, discardOutput);
                    }
                }
                """);
        Path helper = tempDir.resolve("Helper.java");
        Files.writeString(helper, """
                package demo;
                public class Helper {
                    public static String token() { return "held"; }
                }
                """);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(),
                "-cp", System.getProperty("java.class.path"), source.toString(), helper.toString()));
        Path jar = tempDir.resolve("hold-kernel.jar");
        try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.jar.JarEntry("pmcl-kernel.json"));
            out.write("""
                    {"id":"hold-kernel","name":"Hold","version":"1.0.0","runtime":"java","entry":"demo.HoldKernel"}
                    """.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            for (String name : List.of("demo/HoldKernel.class", "demo/Helper.class")) {
                out.putNextEntry(new java.util.jar.JarEntry(name));
                out.write(Files.readAllBytes(classes.resolve(name)));
                out.closeEntry();
            }
        }
        KernelManager manager = new KernelManager(tempDir.resolve("kernels-hold"));
        manager.install(jar);
        assertEquals(KernelManager.HEALTH_READY, manager.setEnabled("hold-kernel", true).getHealth());
        Path data = tempDir.resolve("kernels-hold").resolve("hold-kernel").resolve("data");
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread launch = new Thread(() -> {
            try {
                Process game = manager.launchGame("hold-kernel", List.of(javaBin, "-version"),
                        tempDir, Map.of(), null, true);
                game.waitFor();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        try {
            launch.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(data.resolve("entered.txt"))) {
                if (System.nanoTime() > deadline) fail("启动没有进入内核");
                Thread.sleep(20);
            }
            manager.setEnabled("hold-kernel", false);
            Files.writeString(data.resolve("release"), "1");
            launch.join(10000);
            assertNull(error.get());
            assertEquals("held", Files.readString(data.resolve("helper.txt")).strip());
        } finally {
            manager.stopAll();
        }
    }

    @Test
    void olderRetiredCopyIsUsedWhenTheNewestIsNotThatKernel() throws Exception {
        Path root = tempDir.resolve("older-retired");
        KernelManager manager = new KernelManager(root);
        manager.install(rustPackage(tempDir.resolve("older-pkg"), "demo", "1.0.0"));
        Path data = root.resolve("demo").resolve("data");
        Files.createDirectories(data);
        Files.writeString(data.resolve("keep.txt"), "safe");
        Path retired = root.resolve(".pmcl-retired-demo-10");
        Files.move(root.resolve("demo"), retired);
        Path junk = root.resolve(".pmcl-retired-demo-99");
        Files.createDirectories(junk);
        Files.writeString(junk.resolve("pmcl-kernel.json"), """
                {"id":"other","name":"Other","version":"9.0.0","runtime":"rust","artifact":"run.sh"}
                """);
        Files.createDirectories(root.resolve("demo"));
        Files.writeString(root.resolve("demo").resolve("broken.txt"), "partial");

        KernelManager again = new KernelManager(root);
        assertEquals("1.0.0", again.list().get(0).getManifest().getVersion());
        assertEquals("safe", Files.readString(root.resolve("demo").resolve("data").resolve("keep.txt")));
        assertFalse(Files.exists(retired));
        assertFalse(Files.exists(junk));
        assertFalse(Files.exists(root.resolve("demo").resolve("broken.txt")));
    }

    @Test
    void retiredNameThatDoesNotFitInALongDoesNotBlockStartup() throws Exception {
        Path root = tempDir.resolve("huge-retired");
        Files.createDirectories(root.resolve("demo"));
        Files.writeString(root.resolve("demo").resolve("pmcl-kernel.json"), """
                {"id":"demo","name":"Demo","version":"1.0.0","runtime":"rust","artifact":"run.sh"}
                """);
        Files.createDirectories(root.resolve(".pmcl-retired-demo-" + "9".repeat(80)));
        KernelManager manager = new KernelManager(root);
        assertEquals("demo", manager.list().get(0).getManifest().getId());
        assertEquals("1.0.0", manager.list().get(0).getManifest().getVersion());
    }

    @Test
    void reinstallWaitsForTheLaunchThatIsStillWriting() throws Exception {
        String source = """
                package demo;
                import com.pmcl.plugin.kernel.KernelHost;
                import com.pmcl.plugin.kernel.LauncherKernel;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import java.util.Map;
                public class SwapKernel implements LauncherKernel {
                    public String id() { return "swap-kernel"; }
                    public Process launch(KernelHost host, List<String> command, Path directory,
                                          Map<String, String> environment, Path appendLog,
                                          boolean discardOutput) throws Exception {
                        Path manifest = host.dataDirectory().getParent().resolve("pmcl-kernel.json");
                        Files.writeString(host.dataDirectory().resolve("entered.txt"), "1", StandardCharsets.UTF_8);
                        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
                        while (!Files.exists(host.dataDirectory().resolve("release"))) {
                            if (System.nanoTime() > deadline) throw new IllegalStateException("release");
                            Thread.sleep(20);
                        }
                        Files.writeString(host.dataDirectory().resolve("seen.txt"),
                                Files.readString(manifest), StandardCharsets.UTF_8);
                        return LauncherKernel.super.launch(host, command, directory, environment, appendLog, discardOutput);
                    }
                }
                """;
        Path jar = compiledKernelJar("swap-kernel.jar", "swap-kernel", "1.0.0", "SwapKernel", source);
        Path next = compiledKernelJar("swap-kernel-2.jar", "swap-kernel", "2.0.0", "SwapKernel", source);
        KernelManager manager = new KernelManager(tempDir.resolve("swap-kernels"));
        manager.install(jar);
        assertEquals(KernelManager.HEALTH_READY, manager.setEnabled("swap-kernel", true).getHealth());
        Path data = tempDir.resolve("swap-kernels").resolve("swap-kernel").resolve("data");
        Path release = data.resolve("release");
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread launch = new Thread(() -> {
            try {
                Process game = manager.launchGame("swap-kernel", List.of(javaBin, "-version"),
                        tempDir, Map.of(), null, true);
                game.waitFor();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        AtomicReference<Throwable> installError = new AtomicReference<>();
        Thread install = new Thread(() -> {
            try {
                manager.install(next);
            } catch (Throwable t) {
                installError.set(t);
            }
        });
        try {
            launch.start();
            long entered = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(data.resolve("entered.txt"))) {
                if (System.nanoTime() > entered) fail("启动没有进入内核");
                Thread.sleep(20);
            }
            install.start();
            long blocked = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (System.nanoTime() < blocked) {
                assertEquals("1.0.0", manager.list().get(0).getManifest().getVersion());
                Thread.sleep(40);
            }
            Files.writeString(release, "1");
            launch.join(15000);
            install.join(15000);
            assertFalse(launch.isAlive());
            assertFalse(install.isAlive());
            assertNull(error.get());
            assertNull(installError.get());
            assertEquals("2.0.0", manager.list().get(0).getManifest().getVersion());
            String seen = Files.readString(data.resolve("seen.txt"));
            assertTrue(seen.contains("1.0.0"), seen);
            assertFalse(seen.contains("2.0.0"), seen);
        } finally {
            try {
                Files.writeString(release, "1");
            } catch (IOException ignored) {
            }
            launch.join(5000);
            install.join(5000);
            manager.stopAll();
        }
    }

    @Test
    void removeWaitsForTheLaunchThatIsStillReading() throws Exception {
        Path seen = tempDir.resolve("remove-seen.txt");
        String source = """
                package demo;
                import com.pmcl.plugin.kernel.KernelHost;
                import com.pmcl.plugin.kernel.LauncherKernel;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import java.util.Map;
                public class RemoveKernel implements LauncherKernel {
                    public String id() { return "remove-kernel"; }
                    public Process launch(KernelHost host, List<String> command, Path directory,
                                          Map<String, String> environment, Path appendLog,
                                          boolean discardOutput) throws Exception {
                        Path manifest = host.dataDirectory().getParent().resolve("pmcl-kernel.json");
                        Files.writeString(host.dataDirectory().resolve("entered.txt"), "1", StandardCharsets.UTF_8);
                        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
                        while (!Files.exists(host.dataDirectory().resolve("release"))) {
                            if (System.nanoTime() > deadline) throw new IllegalStateException("release");
                            Thread.sleep(20);
                        }
                        Files.writeString(Path.of("%s"), Files.readString(manifest), StandardCharsets.UTF_8);
                        return LauncherKernel.super.launch(host, command, directory, environment, appendLog, discardOutput);
                    }
                }
                """.formatted(seen.toAbsolutePath().toString().replace("\\", "\\\\").replace("\"", "\\\""));
        Path jar = compiledKernelJar("remove-kernel.jar", "remove-kernel", "1.0.0", "RemoveKernel", source);
        KernelManager manager = new KernelManager(tempDir.resolve("remove-kernels"));
        manager.install(jar);
        assertEquals(KernelManager.HEALTH_READY, manager.setEnabled("remove-kernel", true).getHealth());
        Path dir = tempDir.resolve("remove-kernels").resolve("remove-kernel");
        Path release = dir.resolve("data").resolve("release");
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread launch = new Thread(() -> {
            try {
                Process game = manager.launchGame("remove-kernel", List.of(javaBin, "-version"),
                        tempDir, Map.of(), null, true);
                game.waitFor();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        AtomicReference<Throwable> removeError = new AtomicReference<>();
        Thread remove = new Thread(() -> {
            try {
                manager.remove("remove-kernel");
            } catch (Throwable t) {
                removeError.set(t);
            }
        });
        try {
            launch.start();
            long entered = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(dir.resolve("data").resolve("entered.txt"))) {
                if (System.nanoTime() > entered) fail("启动没有进入内核");
                Thread.sleep(20);
            }
            remove.start();
            long blocked = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (System.nanoTime() < blocked) {
                assertTrue(Files.isDirectory(dir));
                Thread.sleep(40);
            }
            Files.writeString(release, "1");
            launch.join(15000);
            remove.join(15000);
            assertFalse(launch.isAlive());
            assertFalse(remove.isAlive());
            assertNull(error.get());
            assertNull(removeError.get());
            assertFalse(Files.exists(dir));
            assertTrue(Files.readString(seen).contains("1.0.0"));
        } finally {
            try {
                Files.writeString(release, "1");
            } catch (IOException ignored) {
            }
            launch.join(5000);
            remove.join(5000);
            manager.stopAll();
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void kernelCanKeepWritingAfterHello() throws Exception {
        Path root = tempDir.resolve("flood-kernels");
        Path folder = tempDir.resolve("flood-src");
        Files.createDirectories(folder);
        Path script = folder.resolve("flood.sh");
        Files.writeString(script, """
                #!/bin/sh
                mkdir -p data
                printf '%s\\n' '{"ok":true}'
                dd if=/dev/zero bs=1024 count=2048 2>/dev/null
                echo $$ > data/after
                exec sleep 60
                """);
        executable(script);
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"flood","name":"Flood","version":"1.0.0","runtime":"rust","artifact":"flood.sh"}
                """);
        KernelManager manager = new KernelManager(root);
        try {
            manager.install(folder);
            assertEquals(KernelManager.HEALTH_READY, manager.setEnabled("flood", true).getHealth());
            Path after = root.resolve("flood").resolve("data").resolve("after");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Files.exists(after)) {
                if (System.nanoTime() > deadline) fail("内核写满标准输出后没有继续执行");
                Thread.sleep(20);
            }
            long pid = Long.parseLong(Files.readString(after).strip());
            assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        } finally {
            manager.stopAll();
        }
    }

    private Path compiledKernelJar(String jarName, String id, String version, String className,
                                   String source) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "测试需要 JDK 的 javac");
        Path classes = tempDir.resolve(jarName + "-classes");
        Files.createDirectories(classes);
        Path file = classes.resolve(className + ".java");
        Files.writeString(file, source);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(),
                "-cp", System.getProperty("java.class.path"), file.toString()));
        Path jar = tempDir.resolve(jarName);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("pmcl-kernel.json"));
            out.write("""
                    {"id":"%s","name":"Swap","version":"%s","runtime":"java","entry":"demo.%s"}
                    """.formatted(id, version, className).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new JarEntry("demo/" + className + ".class"));
            out.write(Files.readAllBytes(classes.resolve("demo").resolve(className + ".class")));
            out.closeEntry();
        }
        return jar;
    }

    private Path rustPackage(Path folder, String id, String version) throws Exception {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"%s","name":"Demo","version":"%s","runtime":"rust","artifact":"run.sh"}
                """.formatted(id, version));
        Files.writeString(folder.resolve("run.sh"), "#!/bin/sh\nexit 0\n");
        executable(folder.resolve("run.sh"));
        return folder;
    }

    private Path sleeperPackage(Path folder, String id) throws Exception {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("pmcl-kernel.json"), """
                {"id":"%s","name":"Demo","version":"1.0.0","runtime":"rust","artifact":"run.sh"}
                """.formatted(id));
        Files.writeString(folder.resolve("run.sh"), """
                #!/bin/sh
                mkdir -p data
                if [ -f data/fail-next ]; then
                  exit 1
                fi
                echo $$ > data/pid
                printf '%s\\n' '{"ok":true}'
                exec sleep 60
                """);
        executable(folder.resolve("run.sh"));
        return folder;
    }

    private static void executable(Path script) throws Exception {
        Files.setPosixFilePermissions(script, EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
    }
}
