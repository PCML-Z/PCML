package com.pmcl.core.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.LauncherConfig;
import com.pmcl.core.download.DownloadManager;
import com.pmcl.core.launch.JavaRuntimeFinder;
import com.pmcl.core.version.McVersion;
import com.pmcl.core.version.VersionManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 在启动器里安装并运行专用服务器。同意 Minecraft EULA 之前不能启动。
 */
public final class DedicatedServerManager {

    private final LauncherConfig config;
    private final DownloadManager downloads;
    private final VersionManager versions;
    private final ConcurrentHashMap<String, Process> running = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, StringBuilder> logs = new ConcurrentHashMap<>();
    /** 安装、删除和启动串行，避免两个安装选中同一个目录，或删除掉正在启动的那一个。 */
    private final Object lifecycle = new Object();

    public DedicatedServerManager(LauncherConfig config, DownloadManager downloads, VersionManager versions) {
        this.config = config;
        this.downloads = downloads;
        this.versions = versions;
    }

    public Path root() {
        return config.getWorkDir().resolve("servers");
    }

    public List<Installed> list() {
        List<Installed> found = new ArrayList<>();
        Path root = root();
        if (!Files.isDirectory(root)) return found;
        try (var stream = Files.list(root)) {
            for (Path dir : stream.filter(Files::isDirectory).toList()) {
                Installed server = read(dir);
                if (server != null) found.add(server);
            }
        } catch (IOException ignored) {
        }
        found.sort(Comparator.comparing(server -> server.name.toLowerCase(Locale.ROOT)));
        return found;
    }

    public Installed install(String name, String gameVersion, String loader, String loaderVersion,
                             int memoryMb, boolean acceptEula) throws IOException {
        synchronized (lifecycle) {
            String kind = loader == null ? "vanilla" : loader.toLowerCase(Locale.ROOT);
            String id = freshId(name);
            Path dir = root().resolve(id);
            Files.createDirectories(dir);
            try {
                switch (kind) {
                    case "fabric" -> installFabric(dir, gameVersion, loaderVersion);
                    case "forge", "neoforge" -> installForge(dir, gameVersion, loaderVersion, "neoforge".equals(kind));
                    default -> installVanilla(dir, gameVersion);
                }
                if (acceptEula) writeEula(dir);
                writeMemory(dir, memoryMb);
                writeMeta(dir, id, name, gameVersion, kind, loaderVersion, memoryMb);
                return read(dir);
            } catch (IOException e) {
                deleteTree(dir);
                throw e;
            }
        }
    }

    public void acceptEula(String id) throws IOException {
        synchronized (lifecycle) {
            writeEula(dir(id));
        }
    }

    public void delete(String id) throws IOException {
        synchronized (lifecycle) {
            stop(id);
            deleteTree(dir(id));
        }
    }

    public boolean running(String id) {
        Process process = running.get(id);
        return process != null && process.isAlive();
    }

    public String log(String id) {
        StringBuilder buffer = logs.get(id);
        return buffer == null ? "" : buffer.toString();
    }

    public void start(String id, Consumer<String> listener) throws IOException {
        synchronized (lifecycle) {
            if (running(id)) throw new IOException("服务器已经在运行");
            Path dir = dir(id);
            if (!eulaAccepted(dir)) throw new IOException("需要先同意 Minecraft EULA");
            Installed meta = read(dir);
            int memory = meta == null ? 2048 : meta.memoryMb;
            String java = JavaRuntimeFinder.findJavaExecutable(config.getRuntimesDir());
            if (java == null || java.isBlank()) throw new IOException("找不到 Java");
            List<String> command = startCommand(dir, memory, java);
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(dir.toFile());
            builder.redirectErrorStream(true);
            Process process = builder.start();
            running.put(id, process);
            logs.put(id, new StringBuilder());
            Thread reader = new Thread(() -> drain(id, process, listener), "pmcl-server-" + id);
            reader.setDaemon(true);
            reader.start();
        }
    }

    public void stop(String id) {
        Process process;
        synchronized (lifecycle) {
            process = running.remove(id);
        }
        if (process == null) return;
        process.destroy();
        try {
            if (!process.waitFor(4, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    public void stopAll() {
        for (String id : List.copyOf(running.keySet())) stop(id);
    }

    static boolean eulaAccepted(Path dir) {
        Path file = dir.resolve("eula.txt");
        if (!Files.isRegularFile(file)) return false;
        try {
            for (String line : Files.readString(file).split("\\R")) {
                String trimmed = line.strip();
                if (trimmed.startsWith("#")) continue;
                if (trimmed.equalsIgnoreCase("eula=true")) return true;
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    static void writeEula(Path dir) throws IOException {
        com.pmcl.core.util.FileUtils.atomicWriteString(dir.resolve("eula.txt"),
                "# https://aka.ms/MinecraftEULA\neula=true\n");
    }

    static List<String> startCommand(Path dir, int memoryMb, String javaExe) throws IOException {
        int memory = Math.max(512, memoryMb);
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path shell = dir.resolve(windows ? "run.bat" : "run.sh");
        if (Files.isRegularFile(shell)) {
            return windows
                    ? List.of("cmd", "/c", shell.toAbsolutePath().toString())
                    : List.of("sh", shell.toAbsolutePath().toString());
        }
        Path jar = serverJar(dir);
        if (jar == null) throw new IOException("找不到服务端 jar");
        return List.of(javaExe, "-Xms512M", "-Xmx" + memory + "M", "-jar",
                jar.toAbsolutePath().toString(), "nogui");
    }

    private void installVanilla(Path dir, String gameVersion) throws IOException {
        McVersion version = findVersion(gameVersion);
        String json = downloads.downloadString(version.getUrl());
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        if (!root.has("downloads") || !root.getAsJsonObject("downloads").has("server")) {
            throw new IOException(gameVersion + " 没有官方服务端");
        }
        JsonObject server = root.getAsJsonObject("downloads").getAsJsonObject("server");
        String url = server.get("url").getAsString();
        String sha1 = server.has("sha1") ? server.get("sha1").getAsString() : "";
        Path jar = dir.resolve("server.jar");
        if (sha1.isBlank()) downloads.downloadTo(url, jar);
        else downloads.downloadToVerified(url, jar, sha1, "");
    }

    private void installFabric(Path dir, String gameVersion, String loaderVersion) throws IOException {
        String loader = loaderVersion == null ? "" : loaderVersion.strip();
        if (loader.isBlank()) loader = latestFabricLoader(gameVersion);
        String url = "https://meta.fabricmc.net/v2/versions/loader/"
                + encode(gameVersion) + "/" + encode(loader) + "/stable/server/jar";
        downloads.downloadTo(url, dir.resolve("server.jar"));
    }

    private void installForge(Path dir, String gameVersion, String loaderVersion, boolean neo) throws IOException {
        if (loaderVersion == null || loaderVersion.isBlank()) {
            throw new IOException("需要填写 " + (neo ? "NeoForge" : "Forge") + " 版本");
        }
        String url = neo
                ? "https://bmclapi2.bangbang93.com/maven/net/neoforged/neoforge/" + encode(loaderVersion)
                    + "/neoforge-" + encode(loaderVersion) + "-installer.jar"
                : "https://bmclapi2.bangbang93.com/maven/net/minecraftforge/forge/"
                    + encode(gameVersion + "-" + loaderVersion)
                    + "/forge-" + encode(gameVersion + "-" + loaderVersion) + "-installer.jar";
        Path installer = dir.resolve("installer.jar");
        downloads.downloadTo(url, installer);
        String java = JavaRuntimeFinder.findJavaExecutable(config.getRuntimesDir());
        if (java == null || java.isBlank()) throw new IOException("找不到 Java，无法运行安装器");
        ProcessBuilder builder = new ProcessBuilder(java, "-jar", installer.toAbsolutePath().toString(), "--installServer");
        builder.directory(dir.toFile());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output;
        try (var in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        boolean finished;
        try {
            finished = process.waitFor(15, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("安装器被中断");
        }
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("安装器超时");
        }
        if (process.exitValue() != 0) {
            throw new IOException("安装器失败: " + tail(output));
        }
        Files.deleteIfExists(installer);
    }

    private String latestFabricLoader(String gameVersion) throws IOException {
        String json = downloads.downloadString(
                "https://meta.fabricmc.net/v2/versions/loader/" + encode(gameVersion));
        JsonArray list = JsonParser.parseString(json).getAsJsonArray();
        for (var element : list) {
            if (!element.isJsonObject()) continue;
            JsonObject loader = element.getAsJsonObject().getAsJsonObject("loader");
            if (loader != null && loader.has("stable") && loader.get("stable").getAsBoolean()) {
                return loader.get("version").getAsString();
            }
        }
        throw new IOException("找不到 Fabric Loader");
    }

    private McVersion findVersion(String gameVersion) throws IOException {
        List<McVersion> all;
        try {
            all = versions.fetchRemoteVersions().join();
        } catch (RuntimeException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IOException("读取版本列表失败: " + cause.getMessage(), cause);
        }
        for (McVersion version : all) {
            if (version.getId().equals(gameVersion)) return version;
        }
        throw new IOException("找不到 Minecraft 版本 " + gameVersion);
    }

    private void drain(String id, Process process, Consumer<String> listener) {
        try (var reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                StringBuilder buffer = logs.computeIfAbsent(id, key -> new StringBuilder());
                synchronized (buffer) {
                    if (buffer.length() > 200_000) buffer.delete(0, 100_000);
                    buffer.append(line).append('\n');
                }
                if (listener != null) {
                    try {
                        listener.accept(line);
                    } catch (RuntimeException ignored) {
                        // 界面回调出错不能丢掉进程，否则停不掉，再启动还会再开一个
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (!process.isAlive()) running.remove(id, process);
        }
    }

    private Installed read(Path dir) {
        Path meta = dir.resolve("server.json");
        if (!Files.isRegularFile(meta)) return null;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(meta)).getAsJsonObject();
            String id = text(root, "id");
            return new Installed(id, text(root, "name"), text(root, "gameVersion"),
                    text(root, "loader"), text(root, "loaderVersion"),
                    root.has("memoryMb") ? root.get("memoryMb").getAsInt() : 2048,
                    dir, eulaAccepted(dir), running(id));
        } catch (RuntimeException | IOException e) {
            return null;
        }
    }

    private Path dir(String id) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9._-]{1,64}")) throw new IOException("服务器不存在");
        Path dir = root().resolve(id).normalize();
        if (!dir.startsWith(root().normalize()) || !Files.isDirectory(dir)) throw new IOException("服务器不存在");
        return dir;
    }

    private String freshId(String name) throws IOException {
        String base = name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
        base = base.replaceAll("^-+|-+$", "");
        if (base.isBlank()) base = "server";
        if (base.length() > 40) base = base.substring(0, 40);
        String id = base;
        int n = 2;
        while (Files.exists(root().resolve(id))) {
            id = base + "-" + n++;
        }
        return id;
    }

    private static void writeMeta(Path dir, String id, String name, String gameVersion, String loader,
                                  String loaderVersion, int memoryMb) throws IOException {
        JsonObject meta = new JsonObject();
        meta.addProperty("id", id);
        meta.addProperty("name", name == null || name.isBlank() ? id : name);
        meta.addProperty("gameVersion", gameVersion == null ? "" : gameVersion);
        meta.addProperty("loader", loader == null ? "vanilla" : loader);
        meta.addProperty("loaderVersion", loaderVersion == null ? "" : loaderVersion);
        meta.addProperty("memoryMb", Math.max(512, memoryMb));
        com.pmcl.core.util.FileUtils.atomicWriteString(dir.resolve("server.json"), meta.toString());
    }

    private static void writeMemory(Path dir, int memoryMb) throws IOException {
        int memory = Math.max(512, memoryMb);
        com.pmcl.core.util.FileUtils.atomicWriteString(dir.resolve("user_jvm_args.txt"),
                "-Xms512M\n-Xmx" + memory + "M\n");
        String script = "java -Xms512M -Xmx" + memory + "M -jar server.jar nogui\n";
        com.pmcl.core.util.FileUtils.atomicWriteString(dir.resolve("start.sh"), "#!/bin/sh\n" + script);
        com.pmcl.core.util.FileUtils.atomicWriteString(dir.resolve("start.bat"),
                "@echo off\r\n" + script.replace("\n", "\r\n"));
    }

    private static Path serverJar(Path dir) throws IOException {
        if (Files.isRegularFile(dir.resolve("server.jar"))) return dir.resolve("server.jar");
        try (var stream = Files.list(dir)) {
            return stream.filter(path -> {
                String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                return Files.isRegularFile(path) && name.endsWith(".jar") && !name.contains("installer");
            }).findFirst().orElse(null);
        }
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try { return object.get(key).getAsString(); } catch (RuntimeException e) { return ""; }
    }

    private static String tail(String text) {
        if (text == null) return "";
        return text.length() <= 400 ? text : text.substring(text.length() - 400);
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {
        }
    }

    public static final class Installed {
        public final String id;
        public final String name;
        public final String gameVersion;
        public final String loader;
        public final String loaderVersion;
        public final int memoryMb;
        public final Path directory;
        public final boolean eulaAccepted;
        public final boolean running;

        Installed(String id, String name, String gameVersion, String loader, String loaderVersion,
                  int memoryMb, Path directory, boolean eulaAccepted, boolean running) {
            this.id = id;
            this.name = name == null || name.isBlank() ? id : name;
            this.gameVersion = gameVersion == null ? "" : gameVersion;
            this.loader = loader == null ? "" : loader;
            this.loaderVersion = loaderVersion == null ? "" : loaderVersion;
            this.memoryMb = memoryMb;
            this.directory = directory;
            this.eulaAccepted = eulaAccepted;
            this.running = running;
        }
    }
}
