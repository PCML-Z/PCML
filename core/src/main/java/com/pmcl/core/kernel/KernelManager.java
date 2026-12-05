package com.pmcl.core.kernel;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.plugin.kernel.KernelHost;
import com.pmcl.core.util.FileUtils;
import com.pmcl.plugin.kernel.LauncherKernel;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 安装、启用和停用启动器内核。清单、JAR、ZIP 或文件夹都放在 workDir/kernels/&lt;id&gt;。
 * Java 内核在本进程加载；C# 用 dotnet 启动 dll，或直接运行 exe；Rust 运行可执行文件。
 */
public final class KernelManager {

    public static final String HEALTH_READY = "ready";
    public static final String HEALTH_DISABLED = "disabled";
    public static final String HEALTH_MISSING_RUNTIME = "missing_runtime";
    public static final String HEALTH_FAILED = "failed";
    public static final String HEALTH_INSTALLED = "installed";

    private static final long MAX_BYTES = 256L * 1024 * 1024;
    private static final int MAX_FILES = 4000;
    private static final Gson GSON = new Gson();

    private final Path root;
    private final Path stateFile;
    private final Set<String> enabled = new HashSet<>();
    /** 状态文件解析失败后为 false，启用或删除不能把空状态写回去。 */
    private boolean stateWritable = true;
    private final Map<String, Running> running = new LinkedHashMap<>();
    private final Map<String, Health> health = new LinkedHashMap<>();
    /** 只串行化进程探测，不挡住列表、停用和另一次启动。 */
    private final Object bootLock = new Object();
    /** 同一个内核的替换、删除和启用串行进行，不同内核互不等待。 */
    private final Map<String, Object> treeLocks = new HashMap<>();
    /** 正在执行 launch 的次数。替换或删除要等它归零，避免把目录从写入中的启动底下抽走。 */
    private final Object flightLock = new Object();
    private final Map<String, Integer> flights = new HashMap<>();
    private final Set<String> frozen = new HashSet<>();

    public KernelManager(Path root) {
        this.root = root;
        this.stateFile = root.resolve("state.json");
        loadState();
        recoverInterruptedInstalls();
    }

    public synchronized List<Installed> list() {
        List<Installed> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        try (var stream = Files.list(root)) {
            List<Path> dirs = stream.filter(Files::isDirectory).sorted().toList();
            for (Path dir : dirs) {
                String dirname = dir.getFileName().toString();
                if (dirname.startsWith(".")) continue;
                Path manifestFile = dir.resolve(KernelManifest.FILE_NAME);
                if (!Files.isRegularFile(manifestFile)) continue;
                try {
                    KernelManifest manifest = KernelManifest.read(manifestFile);
                    boolean on = enabled.contains(manifest.getId());
                    Health known = health.get(manifest.getId());
                    String code = known != null ? known.code : (on ? HEALTH_INSTALLED : HEALTH_DISABLED);
                    String detail = known != null ? known.detail : "";
                    out.add(new Installed(manifest, on, code, detail));
                } catch (IOException | KernelException ignored) {
                    // 坏清单留在磁盘上，但不挡其他内核
                }
            }
        } catch (IOException e) {
            System.err.println("[Kernel] 读取内核目录失败: " + e.getMessage());
        }
        return out;
    }

    public Installed install(Path source) throws KernelException, IOException {
        if (source == null || !Files.exists(source)) throw new KernelException("invalid_package");
        Files.createDirectories(root);
        Path absolute = source.toAbsolutePath().normalize();
        Staged staged;
        if (Files.isDirectory(absolute)) {
            staged = stageDirectory(absolute);
        } else {
            String name = absolute.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".jar")) staged = stageJar(absolute);
            else if (name.endsWith(".zip")) staged = stageZip(absolute);
            else throw new KernelException("invalid_package");
        }
        try {
            publishInstall(staged);
        } finally {
            if (staged.directory != null) deleteTree(staged.directory);
        }
        if (staged.start) activate(staged.manifest);
        synchronized (this) {
            return find(staged.manifest.getId());
        }
    }

    public Installed setEnabled(String id, boolean on) throws KernelException {
        KernelManifest manifest;
        synchronized (this) {
            manifest = require(id);
            if (!on) {
                enabled.remove(manifest.getId());
                saveState();
                stopLocked(manifest.getId());
                health.put(manifest.getId(), new Health(HEALTH_DISABLED, ""));
                return find(manifest.getId());
            }
            enabled.add(manifest.getId());
            saveState();
        }
        activate(manifest);
        synchronized (this) {
            return find(manifest.getId());
        }
    }

    public void remove(String id) throws KernelException, IOException {
        if (id == null || id.isBlank()) throw new KernelException("unknown_kernel");
        synchronized (lockFor(id)) {
            freeze(id);
            try {
                awaitFlights(id);
                synchronized (this) {
                    KernelManifest manifest = require(id);
                    stopLocked(manifest.getId());
                    enabled.remove(manifest.getId());
                    health.remove(manifest.getId());
                    saveState();
                }
                deleteTree(kernelDir(id));
            } finally {
                thaw(id);
            }
        }
    }

    /** 启动已启用的内核。单个失败不影响其余内核。探测进程时不占着管理器锁。 */
    public void activateEnabled() {
        List<KernelManifest> pending = new ArrayList<>();
        synchronized (this) {
            for (Installed installed : list()) {
                if (installed.isEnabled()) pending.add(installed.getManifest());
            }
        }
        for (KernelManifest manifest : pending) {
            try {
                activate(manifest);
            } catch (RuntimeException e) {
                synchronized (this) {
                    health.put(manifest.getId(), new Health(HEALTH_FAILED, shortText(e.getMessage())));
                }
            }
        }
    }

    public synchronized void stopAll() {
        for (String id : new ArrayList<>(running.keySet())) {
            stopLocked(id);
        }
    }

    /**
     * 把这一次游戏交给指定内核启动。不改变设置里的启用开关。
     * Java 内核在本进程里执行 {@link LauncherKernel#launch}。
     * C# / Rust 另起一个进程，写入同一份 launch 请求，确认标准错误上的 {@code {"ok":true}} 后返回该进程。
     * 标准输出上的 hello 应答会立刻失败。返回之后，进程的标准输出才是游戏日志。
     *
     * @param appendLog 非空时内核标准输出追加到这个文件
     * @param discardOutput 为真时丢弃内核标准输出
     */
    public Process launchGame(String id, List<String> command, Path directory,
                              Map<String, String> env, Path appendLog,
                              boolean discardOutput) throws KernelException, IOException {
        KernelManifest manifest;
        synchronized (this) {
            if (command == null || command.isEmpty() || command.get(0) == null || command.get(0).isBlank()) {
                throw new KernelException("launch_failed", "empty command");
            }
            manifest = require(id);
        }
        Path work = directory == null ? kernelDir(manifest.getId()) : directory;
        return switch (manifest.getRuntime()) {
            case "java" -> launchJavaGame(manifest, command, work, env, appendLog, discardOutput);
            case "csharp", "rust" -> launchNativeGame(manifest, command, work, env, appendLog, discardOutput);
            default -> throw new KernelException("invalid_runtime");
        };
    }

    /** 测试用来核对 C# / Rust 的启动命令，不真正执行。 */
    public static List<String> launchCommand(String runtime, Path artifact) {
        String kind = runtime == null ? "" : runtime.toLowerCase(Locale.ROOT);
        if ("csharp".equals(kind) && artifact.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dll")) {
            return List.of("dotnet", artifact.toAbsolutePath().normalize().toString());
        }
        return List.of(artifact.toAbsolutePath().normalize().toString());
    }

    private Staged stageDirectory(Path source) throws KernelException, IOException {
        KernelManifest manifest = KernelManifest.read(source.resolve(KernelManifest.FILE_NAME));
        if (manifest.getArtifact().isEmpty()) throw new KernelException("missing_artifact");
        if (!Files.isRegularFile(resolveInside(source, manifest.getArtifact()))) {
            throw new KernelException("missing_artifact");
        }
        Path dest = kernelDir(manifest.getId());
        Path sourceNormal = source.normalize();
        Path destNormal = dest.normalize();
        if (destNormal.startsWith(sourceNormal) || sourceNormal.startsWith(destNormal)) {
            throw new KernelException("invalid_package");
        }
        Path staging = Files.createTempDirectory(root, ".pmcl-stage-");
        try {
            copyRegularFiles(source, staging);
            ensureArtifact(staging, manifest);
            markExecutable(staging, manifest);
            return new Staged(manifest, staging, enabledContains(manifest.getId()));
        } catch (IOException | KernelException | RuntimeException e) {
            deleteTree(staging);
            throw e;
        }
    }

    private Staged stageJar(Path jar) throws KernelException, IOException {
        String json;
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry entry = file.getJarEntry(KernelManifest.FILE_NAME);
            if (entry == null) entry = file.getJarEntry("META-INF/" + KernelManifest.FILE_NAME);
            if (entry == null) throw new KernelException("missing_manifest");
            json = new String(file.getInputStream(entry).readNBytes(64 * 1024), StandardCharsets.UTF_8);
        }
        KernelManifest manifest = KernelManifest.parse(json);
        manifest.bindJarName(jar.getFileName().toString());
        Path staging = Files.createTempDirectory(root, ".pmcl-stage-");
        try {
            Files.copy(jar, staging.resolve(manifest.getArtifact()), StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(staging.resolve(KernelManifest.FILE_NAME), manifest.toJson(), StandardCharsets.UTF_8);
            return new Staged(manifest, staging, enabledContains(manifest.getId()));
        } catch (IOException | RuntimeException e) {
            deleteTree(staging);
            throw e;
        }
    }

    private Staged stageZip(Path zip) throws KernelException, IOException {
        Path temp = Files.createTempDirectory("pmcl-kernel-import-");
        try {
            KernelManifest manifest = readZipManifest(zip);
            if (manifest.getArtifact().isEmpty()) throw new KernelException("missing_artifact");
            extractZip(zip, temp);
            if (!Files.isRegularFile(temp.resolve(KernelManifest.FILE_NAME))) {
                Files.writeString(temp.resolve(KernelManifest.FILE_NAME), manifest.toJson(), StandardCharsets.UTF_8);
            }
            return stageDirectory(temp);
        } finally {
            deleteTree(temp);
        }
    }

    /**
     * 先等这次内核上还没返回的启动写完，再停掉旧进程，把正在使用的 data 放进新目录，然后改名换上。
     * 拷贝失败时旧目录还在原处。改名失败时只把旧目录移回去，不删除它。
     */
    private void publishInstall(Staged staged) throws IOException {
        String id = staged.manifest.getId();
        Path dest = kernelDir(id);
        synchronized (lockFor(id)) {
            freeze(id);
            boolean wasRunning = false;
            try {
                synchronized (this) {
                    wasRunning = running.containsKey(id);
                }
                awaitFlights(id);
                synchronized (this) {
                    wasRunning = running.containsKey(id) || wasRunning;
                    stopLocked(id);
                }
                adoptData(dest, staged.directory);
                swapRenames(dest, staged, id);
            } catch (IOException | RuntimeException e) {
                if (wasRunning) restartStopped(id);
                if (e instanceof IOException io) throw io;
                throw new IOException(e.getMessage() == null ? "kernel replace failed" : e.getMessage(), e);
            } finally {
                thaw(id);
            }
        }
    }

    /** 用户数据盖过安装包里的同名文件。符号链接不跟着走。 */
    private static void adoptData(Path installed, Path staging) throws IOException {
        Path data = installed.resolve("data");
        if (!Files.isDirectory(data) || Files.isSymbolicLink(data)) return;
        copyQuiet(data, staging.resolve("data"));
    }

    private void swapRenames(Path dest, Staged staged, String id) throws IOException {
        Path staging = staged.directory;
        Path retired = null;
        if (Files.exists(dest)) {
            retired = root.resolve(".pmcl-retired-" + id + "-" + Long.toUnsignedString(System.nanoTime()));
            Files.move(dest, retired);
        }
        try {
            Files.move(staging, dest);
        } catch (IOException | RuntimeException e) {
            if (retired != null && !readableManifest(dest) && readableManifest(retired)) {
                try {
                    restoreRetired(dest, retired);
                } catch (IOException ignored) {
                }
            }
            if (e instanceof IOException io) throw io;
            throw new IOException(e.getMessage() == null ? "kernel replace failed" : e.getMessage(), e);
        }
        staged.directory = null;
        if (retired != null) {
            try {
                deleteTree(retired);
            } catch (IOException e) {
                System.err.println("[Kernel] 旧内核目录还留着: " + e.getMessage());
            }
        }
    }

    /** 替换没有完成时，把刚才停掉的旧内核再拉起来。 */
    private void restartStopped(String id) {
        Path dir = kernelDir(id);
        if (!readableManifest(dir)) return;
        try {
            KernelManifest current = KernelManifest.read(dir.resolve(KernelManifest.FILE_NAME));
            Running restarted = boot(current);
            synchronized (this) {
                if (!enabled.contains(id) || running.containsKey(id)) {
                    discard(restarted);
                    return;
                }
                running.put(id, restarted);
                health.put(id, new Health(HEALTH_READY, ""));
            }
        } catch (IOException | KernelException | RuntimeException e) {
            System.err.println("[Kernel] 安装失败后没能恢复正在运行的内核: " + e.getMessage());
        }
    }

    private boolean enabledContains(String id) {
        synchronized (this) {
            return enabled.contains(id);
        }
    }

    private void activate(KernelManifest manifest) {
        Running started = null;
        KernelException failure = null;
        synchronized (lockFor(manifest.getId())) {
            synchronized (bootLock) {
                try {
                    started = boot(manifest);
                } catch (KernelException e) {
                    failure = e;
                }
            }
            synchronized (this) {
                String id = manifest.getId();
                if (!enabled.contains(id) || failure != null || started == null) {
                    discard(started);
                    if (!enabled.contains(id)) {
                        stopLocked(id);
                        health.put(id, new Health(HEALTH_DISABLED, ""));
                    } else if (!running.containsKey(id)) {
                        String code = failure != null && HEALTH_MISSING_RUNTIME.equals(failure.code())
                                ? HEALTH_MISSING_RUNTIME : HEALTH_FAILED;
                        String detail = failure == null ? "" : (failure.detail().isEmpty() ? failure.code() : failure.detail());
                        health.put(id, new Health(code, detail));
                    }
                    return;
                }
                Running previous = running.put(id, started);
                health.put(id, new Health(HEALTH_READY, ""));
                if (previous != null && previous != started) release(previous);
            }
        }
    }

    private Running boot(KernelManifest manifest) throws KernelException {
        return switch (manifest.getRuntime()) {
            case "java" -> startJava(manifest);
            case "csharp", "rust" -> startProcess(manifest);
            default -> throw new KernelException("invalid_runtime");
        };
    }

    private void discard(Running started) {
        if (started == null) return;
        try {
            if (started.kernel != null) started.kernel.stop();
        } catch (RuntimeException e) {
            System.err.println("[Kernel] 丢弃未发布的内核失败: " + e.getMessage());
        }
        if (started.process != null) started.process.destroyForcibly();
        started.closeLoader();
    }

    private Running startJava(KernelManifest manifest) throws KernelException {
        Path dir = kernelDir(manifest.getId());
        Path artifact = resolveInside(dir, manifest.getArtifact());
        if (!Files.isRegularFile(artifact)) throw new KernelException("missing_artifact");
        List<URL> urls = new ArrayList<>();
        try {
            urls.add(artifact.toUri().toURL());
            Path lib = dir.resolve("lib");
            if (Files.isDirectory(lib)) {
                try (var stream = Files.list(lib)) {
                    for (Path jar : stream.filter(p -> p.getFileName().toString().endsWith(".jar")).toList()) {
                        urls.add(jar.toUri().toURL());
                    }
                }
            }
            URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), LauncherKernel.class.getClassLoader());
            try {
                Class<?> type = Class.forName(manifest.getEntry(), true, loader);
                if (!LauncherKernel.class.isAssignableFrom(type)) {
                    throw new KernelException("not_a_kernel");
                }
                LauncherKernel kernel = (LauncherKernel) type.getConstructor().newInstance();
                Path data = dir.resolve("data");
                Files.createDirectories(data);
                kernel.start(new DefaultHost(manifest.getId(), data));
                Running started = Running.java(kernel, loader);
                loader = null;
                return started;
            } catch (KernelException e) {
                throw e;
            } catch (ClassNotFoundException e) {
                throw new KernelException("load_failed", e.toString());
            } catch (ReflectiveOperationException e) {
                throw new KernelException("not_a_kernel", e.toString());
            } catch (Exception e) {
                throw new KernelException("load_failed", e.toString());
            } finally {
                if (loader != null) loader.close();
            }
        } catch (KernelException e) {
            throw e;
        } catch (Exception e) {
            throw new KernelException("load_failed", e.toString());
        }
    }

    private Running startProcess(KernelManifest manifest) throws KernelException {
        Path dir = kernelDir(manifest.getId());
        Path artifact = resolveInside(dir, manifest.getArtifact());
        if (!Files.isRegularFile(artifact)) throw new KernelException("missing_artifact");
        markExecutable(dir, manifest);
        List<String> command = launchCommand(manifest.getRuntime(), artifact);
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(dir.toFile());
            builder.redirectError(ProcessBuilder.Redirect.INHERIT);
            process = builder.start();
            String request = "{\"op\":\"hello\",\"id\":" + quote(manifest.getId()) + "}\n";
            OutputStream out = process.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            String line = readLine(process.getInputStream(), process, 5);
            if (!helloOk(line)) {
                throw new KernelException("probe_failed", shortText(line));
            }
            drainLater(process.getInputStream());
            Running started = Running.process(process);
            process = null;
            return started;
        } catch (KernelException e) {
            throw e;
        } catch (IOException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (command.get(0).equals("dotnet") && (message.contains("error=2")
                    || message.contains("No such file") || message.contains("Cannot run program"))) {
                throw new KernelException("missing_runtime");
            }
            throw new KernelException("probe_failed", shortText(message));
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }

    private Process launchJavaGame(KernelManifest manifest, List<String> command, Path directory,
                                   Map<String, String> env, Path appendLog,
                                   boolean discardOutput) throws KernelException {
        beginFlight(manifest.getId());
        try {
            return launchJavaGameHeld(manifest, command, directory, env, appendLog, discardOutput);
        } finally {
            endFlight(manifest.getId());
        }
    }

    private Process launchJavaGameHeld(KernelManifest manifest, List<String> command, Path directory,
                                       Map<String, String> env, Path appendLog,
                                       boolean discardOutput) throws KernelException {
        Running current;
        synchronized (this) {
            current = running.get(manifest.getId());
            if (current != null && current.kernel != null && !current.stopping) current.launches++;
            else current = null;
        }
        if (current != null) {
            try {
                return invokeLaunch(current.kernel, manifest, command, directory, env, appendLog, discardOutput);
            } finally {
                finishLaunch(current);
            }
        }
        Path dir = kernelDir(manifest.getId());
        Path artifact = resolveInside(dir, manifest.getArtifact());
        if (!Files.isRegularFile(artifact)) throw new KernelException("missing_artifact");
        URLClassLoader loader = null;
        try {
            loader = javaLoader(dir, artifact);
            Class<?> type = Class.forName(manifest.getEntry(), true, loader);
            if (!LauncherKernel.class.isAssignableFrom(type)) throw new KernelException("not_a_kernel");
            LauncherKernel kernel = (LauncherKernel) type.getConstructor().newInstance();
            Process process = invokeLaunch(kernel, manifest, command, directory, env, appendLog, discardOutput);
            URLClassLoader owned = loader;
            loader = null;
            Thread waiter = new Thread(() -> {
                try {
                    process.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    try {
                        owned.close();
                    } catch (IOException ignored) {
                    }
                }
            }, "pmcl-kernel-launch-" + manifest.getId());
            waiter.setDaemon(true);
            waiter.start();
            return process;
        } catch (KernelException e) {
            throw e;
        } catch (ClassNotFoundException e) {
            throw new KernelException("load_failed", shortText(e.toString()));
        } catch (ReflectiveOperationException e) {
            throw new KernelException("not_a_kernel", shortText(e.toString()));
        } catch (Exception e) {
            throw new KernelException("launch_failed", shortText(e.getMessage()));
        } finally {
            if (loader != null) {
                try {
                    loader.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private Process launchNativeGame(KernelManifest manifest, List<String> command, Path directory,
                                     Map<String, String> env, Path appendLog,
                                     boolean discardOutput) throws KernelException, IOException {
        beginFlight(manifest.getId());
        try {
            return launchNativeGameHeld(manifest, command, directory, env, appendLog, discardOutput);
        } finally {
            endFlight(manifest.getId());
        }
    }

    private Process launchNativeGameHeld(KernelManifest manifest, List<String> command, Path directory,
                                         Map<String, String> env, Path appendLog,
                                         boolean discardOutput) throws KernelException, IOException {
        Path dir = kernelDir(manifest.getId());
        Path artifact = resolveInside(dir, manifest.getArtifact());
        if (!Files.isRegularFile(artifact)) throw new KernelException("missing_artifact");
        markExecutable(dir, manifest);
        List<String> host = launchCommand(manifest.getRuntime(), artifact);
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(host);
            builder.directory(dir.toFile());
            if (discardOutput) builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            else if (appendLog != null) builder.redirectOutput(ProcessBuilder.Redirect.appendTo(appendLog.toFile()));
            process = builder.start();
            byte[] request = launchRequest(manifest.getId(), command, directory, env);
            Process writing = process;
            Thread writer = new Thread(() -> {
                try {
                    OutputStream out = writing.getOutputStream();
                    out.write(request);
                    out.flush();
                } catch (IOException ignored) {
                    // 内核可以先拒绝再退出，此时写入会碰到已关闭的管道
                }
            }, "pmcl-kernel-launch-write");
            writer.setDaemon(true);
            writer.start();
            String ack = readLaunchAck(process, 30);
            try {
                writer.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (!helloOk(ack)) {
                throw new KernelException("launch_failed", ackDetail(ack));
            }
            drainLater(process.getErrorStream());
            Process started = process;
            process = null;
            return started;
        } catch (KernelException e) {
            throw e;
        } catch (IOException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (host.get(0).equals("dotnet") && (message.contains("error=2")
                    || message.contains("No such file") || message.contains("Cannot run program"))) {
                throw new KernelException("missing_runtime");
            }
            throw new KernelException("launch_failed", shortText(message));
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }

    private Process invokeLaunch(LauncherKernel kernel, KernelManifest manifest, List<String> command,
                                 Path directory, Map<String, String> env, Path appendLog,
                                 boolean discardOutput) throws KernelException {
        try {
            return kernel.launch(hostForLaunch(manifest), command, directory, env, appendLog, discardOutput);
        } catch (KernelException e) {
            throw e;
        } catch (Exception e) {
            throw new KernelException("launch_failed", shortText(e.getMessage()));
        }
    }

    private URLClassLoader javaLoader(Path dir, Path artifact) throws IOException {
        List<URL> urls = new ArrayList<>();
        urls.add(artifact.toUri().toURL());
        Path lib = dir.resolve("lib");
        if (Files.isDirectory(lib)) {
            try (var stream = Files.list(lib)) {
                for (Path jar : stream.filter(p -> p.getFileName().toString().endsWith(".jar")).toList()) {
                    urls.add(jar.toUri().toURL());
                }
            }
        }
        return new URLClassLoader(urls.toArray(URL[]::new), LauncherKernel.class.getClassLoader());
    }

    private KernelHost hostForLaunch(KernelManifest manifest) throws IOException {
        Path data = kernelDir(manifest.getId()).resolve("data");
        Files.createDirectories(data);
        return new DefaultHost(manifest.getId(), data);
    }

    private static byte[] launchRequest(String id, List<String> command, Path directory,
                                        Map<String, String> env) {
        JsonObject req = new JsonObject();
        req.addProperty("op", "launch");
        req.addProperty("id", id);
        req.addProperty("directory", directory.toAbsolutePath().normalize().toString());
        JsonArray cmd = new JsonArray();
        for (String part : command) cmd.add(part);
        req.add("command", cmd);
        JsonObject envJson = new JsonObject();
        if (env != null) {
            for (Map.Entry<String, String> entry : env.entrySet()) {
                if (entry.getKey() == null) continue;
                envJson.addProperty(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        }
        req.add("env", envJson);
        return (GSON.toJson(req) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static String ackDetail(String line) {
        if (line == null || line.isBlank()) return "";
        try {
            JsonObject obj = JsonParser.parseString(line.strip()).getAsJsonObject();
            if (obj.has("error") && obj.get("error").isJsonPrimitive()) {
                return shortText(obj.get("error").getAsString());
            }
        } catch (RuntimeException ignored) {
        }
        return shortText(line);
    }

    private static void drainLater(InputStream stream) {
        Thread drain = new Thread(() -> {
            try (stream) {
                stream.transferTo(OutputStream.nullOutputStream());
            } catch (IOException ignored) {
            }
        }, "pmcl-kernel-err");
        drain.setDaemon(true);
        drain.start();
    }

    private static boolean helloOk(String line) {
        if (line == null || line.isBlank() || !line.strip().startsWith("{")) return false;
        try {
            JsonObject obj = JsonParser.parseString(line.strip()).getAsJsonObject();
            return obj.has("ok") && obj.get("ok").getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 等启动应答。应答只认标准错误上的一行。
     * 若内核把 hello 的 {@code {"ok":true}} 写到标准输出，说明它没有实现启动标准，立即失败。
     */
    private static String readLaunchAck(Process process, int seconds) throws IOException, KernelException {
        InputStream err = process.getErrorStream();
        InputStream out = process.getInputStream();
        StringBuilder errBuf = new StringBuilder();
        StringBuilder outBuf = new StringBuilder();
        boolean stdoutClosed = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline && errBuf.length() < 4096) {
            if (err.available() > 0) {
                int value = err.read();
                if (value < 0 || value == '\n') return errBuf.toString();
                if (value != '\r') errBuf.append((char) value);
                continue;
            }
            if (!stdoutClosed && out.available() > 0 && outBuf.length() < 4096) {
                int value = out.read();
                if (value < 0) {
                    stdoutClosed = true;
                } else if (value == '\n') {
                    if (helloOk(outBuf.toString())) {
                        throw new KernelException("launch_unsupported");
                    }
                    outBuf.setLength(0);
                } else if (value != '\r') {
                    outBuf.append((char) value);
                }
                continue;
            }
            if (!process.isAlive()) {
                while (err.available() > 0 && errBuf.length() < 4096) {
                    int value = err.read();
                    if (value < 0 || value == '\n') return errBuf.toString();
                    if (value != '\r') errBuf.append((char) value);
                }
                break;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return errBuf.toString();
    }

    private static String readLine(InputStream in, Process process, int seconds) throws IOException {
        StringBuilder builder = new StringBuilder();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline && builder.length() < 4096) {
            if (in.available() > 0) {
                int value = in.read();
                if (value < 0 || value == '\n') break;
                if (value != '\r') builder.append((char) value);
            } else if (!process.isAlive()) {
                while (in.available() > 0 && builder.length() < 4096) {
                    int value = in.read();
                    if (value < 0 || value == '\n') return builder.toString();
                    if (value != '\r') builder.append((char) value);
                }
                break;
            } else {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return builder.toString();
    }

    private Object lockFor(String id) {
        synchronized (this) {
            return treeLocks.computeIfAbsent(id, key -> new Object());
        }
    }

    /** 替换或删除开始后，新的启动直接失败，已经进入 launch 的那次可以写完。 */
    private void freeze(String id) {
        synchronized (flightLock) {
            frozen.add(id);
        }
    }

    private void thaw(String id) {
        synchronized (flightLock) {
            frozen.remove(id);
            flightLock.notifyAll();
        }
    }

    private void beginFlight(String id) throws KernelException {
        synchronized (flightLock) {
            if (frozen.contains(id)) throw new KernelException("launch_failed", "stopping");
            flights.merge(id, 1, Integer::sum);
        }
    }

    private void endFlight(String id) {
        synchronized (flightLock) {
            Integer left = flights.computeIfPresent(id, (key, value) -> value - 1);
            if (left == null || left <= 0) flights.remove(id);
            flightLock.notifyAll();
        }
    }

    private void awaitFlights(String id) throws IOException {
        synchronized (flightLock) {
            while (flights.getOrDefault(id, 0) > 0) {
                try {
                    flightLock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("kernel launch interrupted");
                }
            }
        }
    }

    private void stopLocked(String id) {
        Running current = running.remove(id);
        if (current != null) release(current);
    }

    /** 还有游戏正在从这个内核启动时，不关掉它的类加载器。 */
    private void release(Running current) {
        current.stopping = true;
        try {
            if (current.kernel != null) current.kernel.stop();
        } catch (RuntimeException e) {
            System.err.println("[Kernel] 停止内核失败: " + e.getMessage());
        }
        if (current.process != null) current.process.destroyForcibly();
        if (current.launches == 0) current.closeLoader();
    }

    private void finishLaunch(Running current) {
        synchronized (this) {
            current.launches--;
            if (current.stopping && current.launches == 0) current.closeLoader();
        }
    }

    private KernelManifest require(String id) throws KernelException {
        if (id == null || id.isBlank()) throw new KernelException("unknown_kernel");
        Path manifestFile = kernelDir(id).resolve(KernelManifest.FILE_NAME);
        if (!Files.isRegularFile(manifestFile)) throw new KernelException("unknown_kernel");
        try {
            return KernelManifest.read(manifestFile);
        } catch (IOException e) {
            throw new KernelException("invalid_package", e);
        }
    }

    private Installed find(String id) throws KernelException {
        for (Installed installed : list()) {
            if (installed.getManifest().getId().equals(id)) return installed;
        }
        throw new KernelException("unknown_kernel");
    }

    private Installed snapshot(KernelManifest manifest) {
        boolean on = enabled.contains(manifest.getId());
        Health known = health.get(manifest.getId());
        String code = known != null ? known.code : (on ? HEALTH_INSTALLED : HEALTH_DISABLED);
        String detail = known != null ? known.detail : "";
        return new Installed(manifest, on, code, detail);
    }

    private Path kernelDir(String id) {
        return root.resolve(id);
    }

    private void ensureArtifact(Path dest, KernelManifest manifest) throws KernelException {
        Path artifact = resolveInside(dest, manifest.getArtifact());
        if (!Files.isRegularFile(artifact)) throw new KernelException("missing_artifact");
    }

    private static void markExecutable(Path dest, KernelManifest manifest) {
        if (!"rust".equals(manifest.getRuntime())
                && !manifest.getArtifact().toLowerCase(Locale.ROOT).endsWith(".exe")) {
            return;
        }
        try {
            Path artifact = resolveInside(dest, manifest.getArtifact());
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(artifact);
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(artifact, permissions);
        } catch (UnsupportedOperationException | IOException | KernelException ignored) {
        }
    }

    private static Path resolveInside(Path root, String relative) throws KernelException {
        if (KernelManifest.isUnsafeRelative(relative)) throw new KernelException("invalid_entry");
        Path resolved = root.resolve(relative).normalize();
        if (!resolved.startsWith(root.normalize())) throw new KernelException("invalid_entry");
        return resolved;
    }

    private void copyRegularFiles(Path source, Path dest) throws IOException, KernelException {
        Files.createDirectories(dest);
        int[] count = {0};
        long[] bytes = {0};
        try (var walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                if (Files.isSymbolicLink(path)) continue;
                Path rel = source.relativize(path);
                if (rel.toString().isEmpty()) continue;
                if (KernelManifest.isUnsafeRelative(rel.toString().replace('\\', '/'))) {
                    throw new KernelException("invalid_entry");
                }
                Path target = dest.resolve(rel).normalize();
                if (!target.startsWith(dest.normalize())) throw new KernelException("invalid_entry");
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                    continue;
                }
                if (!Files.isRegularFile(path)) continue;
                count[0]++;
                bytes[0] += Files.size(path);
                if (count[0] > MAX_FILES || bytes[0] > MAX_BYTES) throw new KernelException("too_large");
                Files.createDirectories(target.getParent());
                Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static KernelManifest readZipManifest(Path zip) throws KernelException, IOException {
        try (ZipFile file = new ZipFile(zip.toFile())) {
            ZipEntry entry = file.getEntry(KernelManifest.FILE_NAME);
            if (entry == null) throw new KernelException("missing_manifest");
            String json = new String(file.getInputStream(entry).readNBytes(64 * 1024), StandardCharsets.UTF_8);
            return KernelManifest.parse(json);
        }
    }

    private static void extractZip(Path zip, Path dest) throws KernelException, IOException {
        Files.createDirectories(dest);
        int count = 0;
        long bytes = 0;
        try (ZipFile file = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> entries = file.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                if (name.isBlank() || KernelManifest.isUnsafeRelative(name)) {
                    throw new KernelException("invalid_entry");
                }
                Path target = dest.resolve(name).normalize();
                if (!target.startsWith(dest.normalize())) throw new KernelException("invalid_entry");
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                count++;
                long size = entry.getSize();
                if (size > MAX_BYTES) throw new KernelException("too_large");
                if (count > MAX_FILES || bytes >= MAX_BYTES) throw new KernelException("too_large");
                Files.createDirectories(target.getParent());
                try (InputStream in = file.getInputStream(entry)) {
                    bytes += com.pmcl.core.util.SafeZipExtractor.copyLimited(in, target, MAX_BYTES - bytes);
                } catch (IOException e) {
                    String message = e.getMessage() == null ? "" : e.getMessage();
                    if (message.contains("exceeds size limit")) throw new KernelException("too_large");
                    throw e;
                }
                if (bytes > MAX_BYTES) throw new KernelException("too_large");
            }
        }
    }

    private static void copyQuiet(Path source, Path dest) throws IOException {
        try (var walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                if (Files.isSymbolicLink(path)) continue;
                Path rel = source.relativize(path);
                if (rel.toString().isEmpty()) {
                    if (Files.isDirectory(path)) Files.createDirectories(dest);
                    continue;
                }
                if (KernelManifest.isUnsafeRelative(rel.toString().replace('\\', '/'))) continue;
                Path target = dest.resolve(rel).normalize();
                if (!target.startsWith(dest.normalize())) continue;
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else if (Files.isRegularFile(path)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** 上次替换改到一半时，把还完整的旧目录放回去，并清掉临时目录。 */
    private void recoverInterruptedInstalls() {
        if (!Files.isDirectory(root)) return;
        List<Path> children;
        try (var stream = Files.list(root)) {
            children = stream.filter(Files::isDirectory).toList();
        } catch (IOException e) {
            System.err.println("[Kernel] 读取内核目录失败: " + e.getMessage());
            return;
        }
        for (Path dir : children) {
            if (!dir.getFileName().toString().startsWith(".pmcl-stage-")) continue;
            try {
                deleteTree(dir);
            } catch (IOException e) {
                System.err.println("[Kernel] 清掉未完成的安装目录失败: " + e.getMessage());
            }
        }
        Map<String, List<Path>> retiredById = new HashMap<>();
        for (Path dir : children) {
            if (!Files.exists(dir)) continue;
            String id = dottedKernelId(dir.getFileName().toString(), ".pmcl-retired-");
            if (id == null) continue;
            retiredById.computeIfAbsent(id, key -> new ArrayList<>()).add(dir);
        }
        for (Map.Entry<String, List<Path>> entry : retiredById.entrySet()) {
            String id = entry.getKey();
            List<Path> dirs = entry.getValue();
            dirs.sort((a, b) -> Long.compareUnsigned(retiredNano(b), retiredNano(a)));
            Path chosen = null;
            for (Path dir : dirs) {
                if (sameKernel(dir, id)) {
                    chosen = dir;
                    break;
                }
            }
            if (chosen == null) continue;
            Path live = kernelDir(id);
            try {
                if (!readableManifest(live)) {
                    restoreRetired(live, chosen);
                } else {
                    mergeMissing(chosen.resolve("data"), live.resolve("data"));
                    deleteTree(chosen);
                }
                if (!readableManifest(live)) continue;
                for (Path other : dirs) {
                    if (!Files.exists(other)) continue;
                    deleteTree(other);
                }
            } catch (IOException e) {
                System.err.println("[Kernel] 恢复中断的内核安装失败: " + e.getMessage());
            }
        }
        for (Path dir : children) {
            if (!Files.exists(dir)) continue;
            String id = dottedKernelId(dir.getFileName().toString(), ".pmcl-broken-");
            if (id != null && readableManifest(kernelDir(id))) {
                try {
                    deleteTree(dir);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void restoreRetired(Path live, Path retired) throws IOException {
        Path broken = null;
        if (Files.exists(live)) {
            broken = root.resolve(".pmcl-broken-" + live.getFileName() + "-"
                    + Long.toUnsignedString(System.nanoTime()));
            Files.move(live, broken);
        }
        try {
            Files.move(retired, live);
        } catch (IOException e) {
            if (broken != null && !Files.exists(live)) {
                try {
                    Files.move(broken, live);
                } catch (IOException ignored) {
                }
            }
            throw e;
        }
        if (broken != null) {
            try {
                deleteTree(broken);
            } catch (IOException ignored) {
            }
        }
    }

    private static void mergeMissing(Path source, Path dest) throws IOException {
        if (!Files.isDirectory(source) || Files.isSymbolicLink(source)) return;
        try (var walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                if (Files.isSymbolicLink(path)) continue;
                Path rel = source.relativize(path);
                if (rel.toString().isEmpty()) continue;
                if (KernelManifest.isUnsafeRelative(rel.toString().replace('\\', '/'))) continue;
                Path target = dest.resolve(rel).normalize();
                if (!target.startsWith(dest.normalize())) continue;
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(path) && !Files.exists(target)) {
                    if (target.getParent() != null) Files.createDirectories(target.getParent());
                    Files.copy(path, target);
                }
            }
        }
    }

    private static boolean readableManifest(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return false;
        try {
            KernelManifest.read(dir.resolve(KernelManifest.FILE_NAME));
            return true;
        } catch (IOException | KernelException e) {
            return false;
        }
    }

    private static boolean sameKernel(Path dir, String id) {
        try {
            return id.equals(KernelManifest.read(dir.resolve(KernelManifest.FILE_NAME)).getId());
        } catch (IOException | KernelException e) {
            return false;
        }
    }

    /** {@code .pmcl-retired-<id>-<数字>} 的数字后缀。解析不了时当成最旧的一份。 */
    private static long retiredNano(Path dir) {
        String name = dir.getFileName().toString();
        int dash = name.lastIndexOf('-');
        if (dash < 0 || dash >= name.length() - 1) return 0L;
        try {
            return Long.parseUnsignedLong(name.substring(dash + 1));
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** {@code .pmcl-retired-<id>-<数字>} 或 {@code .pmcl-broken-<id>-<数字>}。 */
    private static String dottedKernelId(String dirname, String prefix) {
        if (dirname == null || !dirname.startsWith(prefix)) return null;
        String rest = dirname.substring(prefix.length());
        int dash = rest.lastIndexOf('-');
        if (dash <= 0) return null;
        String nano = rest.substring(dash + 1);
        if (nano.isEmpty() || !nano.chars().allMatch(Character::isDigit)) return null;
        String id = rest.substring(0, dash);
        if (id.length() < 2 || id.length() > 32 || id.charAt(0) == '-' || id.charAt(id.length() - 1) == '-') {
            return null;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c != '-' && (c < 'a' || c > 'z') && (c < '0' || c > '9')) return null;
        }
        return id;
    }

    private void loadState() {
        if (!Files.isRegularFile(stateFile)) return;
        try {
            JsonObject obj = JsonParser.parseString(Files.readString(stateFile, StandardCharsets.UTF_8)).getAsJsonObject();
            Set<String> next = new HashSet<>();
            if (obj.has("enabled") && obj.get("enabled").isJsonArray()) {
                obj.getAsJsonArray("enabled").forEach(item -> {
                    if (item.isJsonPrimitive()) next.add(item.getAsString());
                });
            }
            enabled.clear();
            enabled.addAll(next);
            stateWritable = true;
        } catch (RuntimeException | IOException e) {
            stateWritable = false;
            FileUtils.copyCorruptSibling(stateFile);
            System.err.println("[Kernel] 启用状态无法解析，已保留原文件: " + e.getMessage());
        }
    }

    private void saveState() {
        if (!stateWritable) {
            System.err.println("[Kernel] 启用状态无法解析，拒绝覆盖");
            return;
        }
        try {
            Files.createDirectories(root);
            JsonObject obj = new JsonObject();
            var array = new com.google.gson.JsonArray();
            for (String id : enabled) array.add(id);
            obj.add("enabled", array);
            Path tmp = stateFile.resolveSibling("state.json.tmp");
            Files.writeString(tmp, GSON.toJson(obj), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("[Kernel] 写入启用状态失败: " + e.getMessage());
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) Files.deleteIfExists(path);
        }
    }

    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static String shortText(String value) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cntrl}&&[^\n]]", " ").strip();
        return cleaned.length() > 180 ? cleaned.substring(0, 180) : cleaned;
    }

    private static final class Staged {
        final KernelManifest manifest;
        Path directory;
        final boolean start;

        Staged(KernelManifest manifest, Path directory, boolean start) {
            this.manifest = manifest;
            this.directory = directory;
            this.start = start;
        }
    }

    private static final class Health {
        final String code;
        final String detail;

        Health(String code, String detail) {
            this.code = code;
            this.detail = detail == null ? "" : detail;
        }
    }

    private static final class Running {
        final LauncherKernel kernel;
        final URLClassLoader loader;
        final Process process;
        int launches;
        boolean stopping;
        boolean loaderClosed;

        private Running(LauncherKernel kernel, URLClassLoader loader, Process process) {
            this.kernel = kernel;
            this.loader = loader;
            this.process = process;
        }

        static Running java(LauncherKernel kernel, URLClassLoader loader) {
            return new Running(kernel, loader, null);
        }

        static Running process(Process process) {
            return new Running(null, null, process);
        }

        void closeLoader() {
            if (loaderClosed || loader == null) return;
            loaderClosed = true;
            try {
                loader.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class DefaultHost implements KernelHost {
        private final String id;
        private final Path data;

        DefaultHost(String id, Path data) {
            this.id = id;
            this.data = data;
        }

        @Override public Path dataDirectory() { return data; }

        @Override public void info(String message) {
            System.err.println("[kernel:" + id + "] " + (message == null ? "" : message));
        }
    }

    /** 已安装内核的清单、开关和最近一次启动结果。 */
    public static final class Installed {
        private final KernelManifest manifest;
        private final boolean active;
        private final String health;
        private final String detail;

        Installed(KernelManifest manifest, boolean active, String health, String detail) {
            this.manifest = manifest;
            this.active = active;
            this.health = health;
            this.detail = detail == null ? "" : detail;
        }

        public KernelManifest getManifest() { return manifest; }
        public boolean isEnabled() { return active; }
        public String getHealth() { return health; }
        public String getDetail() { return detail; }
    }
}
