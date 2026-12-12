package com.pmcl.core.modpack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.LauncherConfig;
import com.pmcl.core.download.DownloadManager;
import com.pmcl.core.install.InstallInterruptedException;
import com.pmcl.core.install.InstallProgress;
import com.pmcl.core.install.VersionInstaller;
import com.pmcl.core.instance.InstanceInfo;
import com.pmcl.core.instance.InstanceManager;
import com.pmcl.core.market.CurseForgeClient;
import com.pmcl.core.market.ModMarketManager;
import com.pmcl.core.modloader.ModLoader;
import com.pmcl.core.modloader.ModLoaderManager;
import com.pmcl.core.preferences.Preferences;
import com.pmcl.core.util.Exceptions;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 整合包管理器：支持导入/导出 Modrinth (.mrpack) 和 CurseForge (.zip) 格式整合包。
 * <p>
 * 导入流程：
 * <ol>
 *   <li>解析 manifest（modrinth.index.json 或 manifest.json）</li>
 *   <li>安装原版 Minecraft（调用 VersionInstaller）</li>
 *   <li>安装模组加载器（如有，调用 ModLoaderManager）</li>
 *   <li>下载所有 mods 文件到 instances/&lt;name&gt;/mods/</li>
 *   <li>解压 overrides/ 到 instances/&lt;name&gt;/（config、resourcepacks 等）</li>
 * </ol>
 * <p>
 * 导出流程：
 * <ol>
 *   <li>收集 instances/&lt;versionId&gt;/mods/ 下的所有 jar</li>
 *   <li>生成 manifest（默认 Modrinth 格式）</li>
 *   <li>打包 overrides/（config、resourcepacks、shaderpacks 等）</li>
 *   <li>写入 zip 文件</li>
 * </ol>
 */
public final class ModpackManager {

    private final LauncherConfig config;
    private final DownloadManager downloads;
    private final VersionInstaller versionInstaller;
    private final ModLoaderManager modLoaderManager;
    private final Preferences preferences;
    private final ModMarketManager modMarketManager;
    private final InstanceManager instanceManager;

    public ModpackManager(LauncherConfig config, DownloadManager downloads,
                          VersionInstaller versionInstaller,
                          ModLoaderManager modLoaderManager,
                          Preferences preferences,
                          ModMarketManager modMarketManager) {
        this(config, downloads, versionInstaller, modLoaderManager, preferences, modMarketManager, null);
    }

    public ModpackManager(LauncherConfig config, DownloadManager downloads,
                          VersionInstaller versionInstaller,
                          ModLoaderManager modLoaderManager,
                          Preferences preferences,
                          ModMarketManager modMarketManager,
                          InstanceManager instanceManager) {
        this.config = config;
        this.downloads = downloads;
        this.versionInstaller = versionInstaller;
        this.modLoaderManager = modLoaderManager;
        this.preferences = preferences;
        this.modMarketManager = modMarketManager;
        this.instanceManager = instanceManager;
    }

    // ===== 数据类 =====

    /** 整合包清单信息（从 manifest 解析） */
    public static final class ModpackInfo {
        public final String name;
        public final String gameVersion;
        public final String loader;        // "fabric" / "forge" / "quilt" / "neoforge" / null
        public final String loaderVersion; // 加载器版本，如 "0.15.7"
        public final String format;        // "modrinth" / "curseforge"
        public final String author;        // 作者（可选）

        public ModpackInfo(String name, String gameVersion, String loader,
                           String loaderVersion, String format, String author) {
            this.name = name;
            this.gameVersion = gameVersion;
            this.loader = loader;
            this.loaderVersion = loaderVersion;
            this.format = format;
            this.author = author;
        }
    }

    /** 安装前给用户看的整合包内容。可选文件可以不装。 */
    public static final class ModpackPreview {
        public final String name;
        public final String gameVersion;
        public final String loader;
        public final String format;
        public final List<ModpackChoice> files;

        public ModpackPreview(String name, String gameVersion, String loader, String format,
                              List<ModpackChoice> files) {
            this.name = name == null ? "" : name;
            this.gameVersion = gameVersion == null ? "" : gameVersion;
            this.loader = loader == null ? "" : loader;
            this.format = format == null ? "" : format;
            this.files = files == null ? List.of() : List.copyOf(files);
        }

        public boolean hasOptional() {
            for (ModpackChoice file : files) {
                if (!file.required) return true;
            }
            return false;
        }
    }

    /** 整合包里的一个可下载文件。path 是跳过可选文件时用的稳定键。 */
    public static final class ModpackChoice {
        public final String path;
        public final String label;
        public final boolean required;

        public ModpackChoice(String path, String label, boolean required) {
            this.path = path == null ? "" : path;
            this.label = label == null || label.isBlank() ? this.path : label;
            this.required = required;
        }
    }

    /**
     * 安装前询问要跳过哪些可选文件。返回 null 表示取消整次导入。
     * 没有可选文件时不会调用。
     */
    @FunctionalInterface
    public interface OptionalChooser {
        Set<String> skip(ModpackPreview preview) throws InterruptedException;
    }

    private volatile OptionalChooser optionalChooser;

    public void setOptionalChooser(OptionalChooser chooser) {
        this.optionalChooser = chooser;
    }

    /** 整合包中的单个模组文件信息 */
    public static final class ModpackFile {
        public final String path;         // 目标路径，如 "mods/foo.jar"
        public final String hash;         // SHA1 哈希
        public final long size;           // 文件大小
        public final String downloadUrl;  // 首选下载 URL（CurseForge 可能为空，需查询 API）
        public final String projectId;    // CurseForge project ID（可选）
        public final String fileId;       // CurseForge file ID（可选）
        /** 全部候选下载地址（含 downloadUrl 本身），按顺序逐个回退。 */
        public final List<String> mirrors;
        /** 该文件是否为必需项；CurseForge required:false 的可选 mod 允许下载失败。 */
        public final boolean required;
        /** SHA-512（Modrinth 规范要求；可空）。 */
        public final String sha512;

        public ModpackFile(String path, String hash, long size, String downloadUrl,
                           String projectId, String fileId) {
            this(path, hash, size, downloadUrl, projectId, fileId, null, true, "");
        }

        public ModpackFile(String path, String hash, long size, String downloadUrl,
                           String projectId, String fileId, List<String> mirrors) {
            this(path, hash, size, downloadUrl, projectId, fileId, mirrors, true, "");
        }

        public ModpackFile(String path, String hash, long size, String downloadUrl,
                           String projectId, String fileId,
                           List<String> mirrors, boolean required) {
            this(path, hash, size, downloadUrl, projectId, fileId, mirrors, required, "");
        }

        public ModpackFile(String path, String hash, long size, String downloadUrl,
                           String projectId, String fileId,
                           List<String> mirrors, boolean required, String sha512) {
            this.path = path;
            this.hash = hash;
            this.size = size;
            this.downloadUrl = downloadUrl;
            this.projectId = projectId;
            this.fileId = fileId;
            List<String> m = new ArrayList<>();
            if (mirrors != null) {
                for (String s : mirrors) {
                    if (s != null && !s.isEmpty() && !m.contains(s)) m.add(s);
                }
            }
            if (downloadUrl != null && !downloadUrl.isEmpty() && !m.contains(downloadUrl)) {
                m.add(0, downloadUrl);
            }
            this.mirrors = java.util.Collections.unmodifiableList(m);
            this.required = required;
            this.sha512 = sha512 != null ? sha512 : "";
        }
    }

    /** 单个 mod 的更新信息 */
    public static final class ModUpdate {
        public final String fileName;
        public final String currentVersion;  // 当前版本号（可能为空）
        public final String latestVersion;   // 最新版本号
        public final String projectId;
        public final String downloadUrl;     // 最新版本下载 URL
        public final String loader;          // 加载器

        public ModUpdate(String fileName, String currentVersion, String latestVersion,
                         String projectId, String downloadUrl, String loader) {
            this.fileName = fileName;
            this.currentVersion = currentVersion != null ? currentVersion : "";
            this.latestVersion = latestVersion != null ? latestVersion : "";
            this.projectId = projectId;
            this.downloadUrl = downloadUrl;
            this.loader = loader;
        }
    }

    /** 整合包更新检查结果 */
    public static final class ModpackUpdateResult {
        public final String instanceName;
        public final List<ModUpdate> updates;  // 有更新的 mod 列表
        public final int totalChecked;         // 已检查的 mod 数
        public final String error;             // 错误信息（null 表示成功）

        public ModpackUpdateResult(String instanceName, List<ModUpdate> updates,
                                   int totalChecked, String error) {
            this.instanceName = instanceName;
            this.updates = updates != null ? updates : new ArrayList<>();
            this.totalChecked = totalChecked;
            this.error = error;
        }

        public boolean isSuccess() { return error == null; }
        public boolean hasUpdates() { return !updates.isEmpty(); }
    }

    /** 已安装的整合包实例 */
    public static final class InstalledModpack {
        public final String name;
        public final String gameVersion;
        public final String loader;
        public final String loaderVersion;
        public final Path instanceDir;
        public final long modCount;
        public final String source;         // 来源标签（"PMCL" / "外部" / 版本 ID）
        public final String directoryName;  // 实际目录名（删除/更新必须用这个，不是显示名）

        public InstalledModpack(String name, String gameVersion, String loader,
                                String loaderVersion, Path instanceDir, long modCount,
                                String source) {
            this(name, gameVersion, loader, loaderVersion, instanceDir, modCount, source,
                    instanceDir != null ? instanceDir.getFileName().toString() : "");
        }

        public InstalledModpack(String name, String gameVersion, String loader,
                                String loaderVersion, Path instanceDir, long modCount,
                                String source, String directoryName) {
            this.name = name;
            this.gameVersion = gameVersion;
            this.loader = loader;
            this.loaderVersion = loaderVersion;
            this.instanceDir = instanceDir;
            this.modCount = modCount;
            this.source = source;
            this.directoryName = directoryName != null ? directoryName : "";
        }

        public String getSource() { return source; }
    }

    // ===== 导入 =====

    /**
     * 导入整合包文件。
     * 自动识别 Modrinth (.mrpack) 或 CurseForge (.zip) 格式。
     *
     * @param file      整合包文件路径
     * @param onProgress 进度回调
     */
    public CompletableFuture<Void> importModpack(Path file, Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                doImport(file, onProgress);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "整合包导入失败: " + e.getMessage()));
                }
                throw new RuntimeException("整合包导入失败", e);
            }
        });
    }

    private void doImport(Path file, Consumer<InstallProgress> progress) throws Exception {
        if (!Files.exists(file)) {
            throw new IOException("整合包文件不存在: " + file);
        }

        // 1. 解析 manifest
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_VERSION_JSON, 0, 0, "正在解析整合包清单..."));

        ParsedManifest manifest = parseManifest(file);
        if (manifest.gameVersion == null || manifest.gameVersion.isBlank()) {
            throw new IOException("整合包未声明 Minecraft 版本"
                    + ("serverpack".equals(manifest.format)
                        ? "（服务器包不含版本信息，且无法从文件名推断，请改用带 manifest 的整合包）"
                        : "（清单缺少 gameVersion 字段，文件可能已损坏）"));
        }
        Set<String> skip = chooseSkip(manifest);

        String instanceId = java.util.UUID.randomUUID().toString();
        Path instanceDir;
        if (instanceManager != null) {
            instanceDir = instanceManager.getInstanceDir(instanceId);
        } else {
            instanceDir = config.getWorkDir().resolve("instances").resolve(instanceId);
        }

        Files.createDirectories(instanceDir);
        // P0-3: 目录一旦创建，后续任何失败都必须清理，否则重试会不断堆积
        // 半成品目录。用 try-catch 包住剩余全部步骤。
        boolean ok = false;
        try {
            doImportInto(file, instanceDir, instanceId, manifest, progress, null, null, skip);
            ok = true;
        } finally {
            if (!ok) {
                deleteRecursivelyQuietly(instanceDir);
            }
        }
    }

    /**
     * 把整合包装进已有实例。失败时保留实例目录，只留下已经写进去的文件。
     */
    public CompletableFuture<Void> importModpackIntoInstance(Path file, String instanceId,
                                                             Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (instanceId == null || instanceId.isBlank()) {
                    throw new IOException("未指定实例");
                }
                if (!Files.exists(file)) {
                    throw new IOException("整合包文件不存在: " + file);
                }
                InstanceInfo existing = null;
                if (instanceManager != null) {
                    for (InstanceInfo info : instanceManager.listInstances()) {
                        if (instanceId.equals(info.getInstanceId())) {
                            existing = info;
                            break;
                        }
                    }
                }
                if (existing == null || existing.getInstanceDir() == null
                        || !Files.isDirectory(existing.getInstanceDir())) {
                    throw new IOException("找不到实例: " + instanceId);
                }
                if (onProgress != null) onProgress.accept(new InstallProgress(
                        InstallProgress.Stage.DOWNLOAD_VERSION_JSON, 0, 0, "正在解析整合包清单..."));
                ParsedManifest manifest = parseManifest(file);
                if (manifest.gameVersion == null || manifest.gameVersion.isBlank()) {
                    throw new IOException("整合包未声明 Minecraft 版本");
                }
                Set<String> skip = chooseSkip(manifest);
                doImportInto(file, existing.getInstanceDir(), existing.getInstanceId(), manifest, onProgress,
                        existing.getName(), existing.getType(), skip);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "整合包导入失败: " + e.getMessage()));
                }
                throw new RuntimeException("整合包导入失败", e);
            }
        });
    }

    /** 实际执行导入的各阶段；新建实例时由调用方在失败后清理目录。 */
    private void doImportInto(Path file, Path instanceDir, String instanceId, ParsedManifest manifest,
                              Consumer<InstallProgress> progress, String preserveName,
                              InstanceInfo.Type preserveType, Set<String> skipOptional) throws Exception {
        List<ModpackFile> installFiles = filesToInstall(manifest.files, skipOptional);
        for (String sub : new String[]{"mods", "saves", "config", "resourcepacks",
                "shaderpacks", "screenshots", "logs"}) {
            Files.createDirectories(instanceDir.resolve(sub));
        }

        // 2. 安装原版 Minecraft
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_CLIENT, 0, 0,
                "正在安装 Minecraft " + manifest.gameVersion + "..."));

        versionInstaller.install(manifest.gameVersion, p -> {
            if (progress != null) progress.accept(p);
        }).join();

        // 3. 安装模组加载器（声明了加载器就必须装上，禁止静默跳过变成原版启动）
        installDeclaredLoaders(manifest, progress);
        // 下载模组期间实例目录已经有 mods/。先写入正确的版本，避免被扫描成
        // 「版本号等于目录 UUID」的空实例。
        saveInstanceInfo(instanceDir, instanceId, manifest, preserveName, preserveType);

        if ("curseforge".equals(manifest.format) && !installFiles.isEmpty()) {
            try {
                prefetchCurseForgeFiles(installFiles);
            } catch (RuntimeException e) {
                System.err.println("[ModpackManager] CurseForge 文件信息预取失败: " + Exceptions.rootMessage(e));
            }
        }

        // 4. 下载 mods（任一下载失败则整体失败，避免「导入成功但零模组」）
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSETS, 0, installFiles.size(),
                "正在下载模组 (0/" + installFiles.size() + ")..."));

        AtomicInteger completed = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        AtomicInteger optionalFailCount = new AtomicInteger(0);
        List<String> failSamples = java.util.Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(16, Math.max(2, Math.max(1, installFiles.size()))));
        final Path instanceDirFinal = instanceDir.toAbsolutePath().normalize();
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (ModpackFile mf : installFiles) {
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        downloadModpackFile(mf, instanceDirFinal);
                    } catch (Throwable e) {
                        if (InstallInterruptedException.isInterrupted(e)) {
                            throw e instanceof RuntimeException
                                    ? (RuntimeException) e
                                    : new InstallInterruptedException("整合包模组下载已中断", e);
                        }
                        String detail = mf.path + ": " + Exceptions.rootMessage(e);
                        // P1: 可选 mod（CF required:false）下载失败不应导致整体失败
                        if (!mf.required) {
                            optionalFailCount.incrementAndGet();
                            System.err.println("[ModpackManager] 可选模组下载失败（已跳过）: " + detail);
                        } else {
                            failCount.incrementAndGet();
                            if (failSamples.size() < 5) failSamples.add(detail);
                            System.err.println("[ModpackManager] 模组下载失败: " + detail);
                        }
                    }
                    int done = completed.incrementAndGet();
                    if (progress != null) progress.accept(new InstallProgress(
                            InstallProgress.Stage.DOWNLOAD_ASSETS, done, installFiles.size(),
                            "正在下载模组 (" + done + "/" + installFiles.size() + ")..."));
                }, pool));
            }
            try {
                CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            } catch (java.util.concurrent.CompletionException ce) {
                Throwable c = ce.getCause() != null ? ce.getCause() : ce;
                if (InstallInterruptedException.isInterrupted(c)) {
                    throw c instanceof RuntimeException
                            ? (RuntimeException) c
                            : new InstallInterruptedException("整合包导入已中断", c);
                }
                throw ce;
            }
        } finally {
            pool.shutdownNow();
            try {
                pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        if (!installFiles.isEmpty() && failCount.get() > 0) {
            String preview = String.join("; ", failSamples);
            throw new IOException("整合包必需模组下载失败 " + failCount.get() + "/"
                    + installFiles.size() + " 个（示例: " + preview + "）");
        }
        if (optionalFailCount.get() > 0) {
            System.err.println("[ModpackManager] 共跳过 " + optionalFailCount.get()
                    + " 个下载失败的可选模组");
        }

        // 5. 解压 overrides
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSET_INDEX, 0, 0,
                "正在解压配置文件..."));

        extractOverrides(file, instanceDir, manifest);

        // 6. 保存实例信息
        saveInstanceInfo(instanceDir, instanceId, manifest, preserveName, preserveType);

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DONE, 0, 0,
                "整合包 '" + manifest.name + "' 导入完成"));
    }

    /** 下载单个整合包模组文件（含 CF URL/SHA/真实文件名解析、镜像回退）。 */
    private void downloadModpackFile(ModpackFile mf, Path instanceDirAbs) throws IOException {
        List<String> candidates = new ArrayList<>(mf.mirrors);
        String sha1 = mf.hash != null ? mf.hash : "";
        String sha512 = mf.sha512 != null ? mf.sha512 : "";
        String relPath = mf.path;

        if ((candidates.isEmpty() || sha1.isBlank())
                && mf.projectId != null && !mf.projectId.isEmpty()
                && mf.fileId != null && !mf.fileId.isEmpty()) {
            CfResolved resolved = resolveCurseForgeFile(mf.projectId, mf.fileId);
            if (!resolved.url.isEmpty() && !candidates.contains(resolved.url)) {
                candidates.add(0, resolved.url);
            }
            for (String extra : resolved.mirrors) {
                if (!extra.isEmpty() && !candidates.contains(extra)) candidates.add(extra);
            }
            if (sha1.isBlank()) sha1 = resolved.sha1;
            if (sha512.isBlank()) sha512 = resolved.sha512;
            if (!resolved.fileName.isEmpty()) {
                relPath = routeCurseForgeFile(resolved.fileName, resolved.gameVersions);
            }
        }

        if (candidates.isEmpty()) {
            throw new IOException("无下载 URL"
                    + (mf.projectId != null && !mf.projectId.isEmpty()
                        ? "（CurseForge " + mf.projectId + "/" + mf.fileId
                          + " 解析失败）"
                        : ""));
        }

        Path target = instanceDirAbs.resolve(relPath).normalize();
        if (!target.startsWith(instanceDirAbs)) {
            throw new IOException("非法路径: " + relPath);
        }
        Path parent = target.getParent();
        if (parent != null) Files.createDirectories(parent);

        IOException last = null;
        for (String url : candidates) {
            try {
                validateDownloadUrl(url);
                if ((sha1 == null || sha1.isBlank()) && (sha512 == null || sha512.isBlank())) {
                    throw new IOException("整合包文件无完整性哈希，已拒绝下载: " + relPath);
                }
                downloads.downloadToVerified(url, target, sha1, sha512);
                return;
            } catch (IOException e) {
                last = e;
            } catch (RuntimeException e) {
                if (InstallInterruptedException.isInterrupted(e)) throw e;
                last = new IOException(Exceptions.rootMessage(e), e);
            }
        }
        throw last != null ? last : new IOException("下载失败: " + relPath);
    }

    /**
     * 根据 CurseForge 真实文件名决定其在实例内的相对路径。
     * CF manifest 的 files 数组混杂 mod / 资源包 / 光影，
     * 全部塞进 mods/ 会让加载器在启动时报错。
     */
    private String routeCurseForgeFile(String fileName) {
        return routeCurseForgeFile(fileName, List.of());
    }

    private String routeCurseForgeFile(String fileName, List<String> gameVersions) {
        String safe = fileName.replace('\\', '/');
        int slash = safe.lastIndexOf('/');
        if (slash >= 0) safe = safe.substring(slash + 1);
        String lower = safe.toLowerCase(java.util.Locale.ROOT);
        boolean shaderHint = false;
        if (gameVersions != null) {
            for (String gv : gameVersions) {
                if (gv == null) continue;
                String g = gv.toLowerCase(java.util.Locale.ROOT);
                if (g.contains("shader") || g.equals("iris") || g.equals("optifine")) {
                    shaderHint = true;
                    break;
                }
            }
        }
        if (lower.endsWith(".jar")) {
            return "mods/" + safe;
        }
        if (lower.endsWith(".zip")) {
            if (shaderHint || lower.contains("shader") || lower.contains("iris")
                    || lower.contains("seus") || lower.contains("bsl")
                    || lower.contains("complementary") || lower.contains("sildur")
                    || lower.contains("chocapic") || lower.contains("bliss")
                    || lower.contains("occulus") || lower.contains("solas")
                    || lower.contains("makkor")) {
                return "shaderpacks/" + safe;
            }
            return "resourcepacks/" + safe;
        }
        return "mods/" + safe;
    }

    /**
     * 整合包下载源白名单。
     * <p>
     * P1 安全修复：manifest 中的 SHA-1 由整合包作者自行填写，
     * 攻击者可以把恶意 jar 的哈希一并写进 manifest，使哈希校验形同虚设。
     * 唯一可靠的防线是限制下载来源域名——这也是 Modrinth 官方规范
     * 对客户端实现的强制要求（仅允许 CDN 与主流代码托管站）。
     * 若不加限制，一个 .mrpack 就能把任意可执行 jar 投放进 mods/，
     * 下次启动游戏即等同于任意代码执行。
     */
    private static final List<String> TRUSTED_DOWNLOAD_HOSTS = List.of(
            "cdn.modrinth.com",
            "api.modrinth.com",
            "edge.forgecdn.net",
            "mediafilez.forgecdn.net",
            "media.forgecdn.net",
            "www.curseforge.com",
            "api.curseforge.com",
            "github.com",
            "raw.githubusercontent.com",
            "objects.githubusercontent.com",
            "codeload.github.com",
            "gitlab.com",
            "maven.minecraftforge.net",
            "maven.neoforged.net",
            "maven.fabricmc.net",
            "maven.quiltmc.org",
            "libraries.minecraft.net",
            "launcher.mojang.com",
            "piston-data.mojang.com",
            "piston-meta.mojang.com",
            "bmclapi2.bangbang93.com",
            "download.mcbbs.net",
            "files.feed-the-beast.com",
            "download.nodecdn.net"
    );

    /** 判断 host 是否命中白名单（支持子域名匹配，如 xxx.forgecdn.net）。 */
    private static boolean isTrustedDownloadHost(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (String allowed : TRUSTED_DOWNLOAD_HOSTS) {
            if (h.equals(allowed) || h.endsWith("." + allowed)) return true;
        }
        return false;
    }

    private void validateDownloadUrl(String url) throws IOException {
        if (url == null || url.isEmpty()) throw new IOException("空下载 URL");
        java.net.URI uri;
        try { uri = java.net.URI.create(url); } catch (Exception e) {
            throw new IOException("非法下载 URL: " + url, e);
        }
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme)) {
            throw new IOException("非法下载协议: " + scheme);
        }
        String host = uri.getHost();
        if (host == null) throw new IOException("下载 URL 缺少 host: " + url);

        // P1: 域名白名单——阻断恶意整合包从任意公网地址投毒 jar
        if (!isTrustedDownloadHost(host)) {
            throw new IOException("下载源不在可信白名单内，已拒绝: " + host
                    + "（整合包可能被篡改）");
        }

        // 内网主机校验
        try {
            java.net.InetAddress addr = java.net.InetAddress.getByName(host);
            if (com.pmcl.core.util.SsrfChecker.isInternalAddress(addr)) {
                throw new IOException("非法下载主机（内网地址）: " + host);
            }
        } catch (java.net.UnknownHostException e) {
            throw new IOException("无法解析下载主机: " + host, e);
        }
    }

    /**
     * 每个 fileId 的精确解析缓存。批量 prefetch 后下载线程只读此表。
     */
    private final Map<String, CfResolved> cfFileCache = new ConcurrentHashMap<>();

    /** 读清单，不下载。没有可选文件时界面可以直接开始安装。 */
    public ModpackPreview preview(Path file) throws IOException {
        return previewOf(parseManifest(file));
    }

    private Set<String> chooseSkip(ParsedManifest manifest) throws IOException, InterruptedException {
        ModpackPreview preview = previewOf(manifest);
        if (!preview.hasOptional()) return Set.of();
        OptionalChooser chooser = optionalChooser;
        if (chooser == null) return Set.of();
        Set<String> skip = chooser.skip(preview);
        if (skip == null) throw new IOException("已取消导入");
        return skip;
    }

    private static ModpackPreview previewOf(ParsedManifest manifest) {
        List<ModpackChoice> choices = new ArrayList<>();
        for (ModpackFile file : manifest.files) {
            String label = file.path;
            int slash = label.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < label.length()) label = label.substring(slash + 1);
            if (file.fileId != null && !file.fileId.isEmpty()) {
                label = file.projectId + " / " + file.fileId;
            }
            choices.add(new ModpackChoice(file.path, label, file.required));
        }
        return new ModpackPreview(manifest.name, manifest.gameVersion, manifest.loader,
                manifest.format, choices);
    }

    /** 必需文件始终保留。skip 里的路径只对可选文件生效。 */
    public static List<ModpackFile> filesToInstall(List<ModpackFile> files, Set<String> skipOptional) {
        if (files == null || files.isEmpty()) return List.of();
        if (skipOptional == null || skipOptional.isEmpty()) return List.copyOf(files);
        List<ModpackFile> out = new ArrayList<>();
        for (ModpackFile file : files) {
            if (!file.required && skipOptional.contains(file.path)) continue;
            out.add(file);
        }
        return out;
    }

    private CurseForgeClient curseForgeFiles() {
        if (modMarketManager != null) {
            CurseForgeClient own = modMarketManager.getCurseForgeClient();
            if (own != null) return own;
        }
        return downloads == null ? null : CurseForgeClient.publicFiles(downloads);
    }

    private void prefetchCurseForgeFiles(List<ModpackFile> files) {
        CurseForgeClient cf = curseForgeFiles();
        if (cf == null) return;
        List<String> ids = new ArrayList<>();
        java.util.Map<String, ModpackFile> byFileId = new java.util.LinkedHashMap<>();
        for (ModpackFile mf : files) {
            if (mf.fileId == null || mf.fileId.isEmpty()) continue;
            if (byFileId.putIfAbsent(mf.fileId, mf) == null) ids.add(mf.fileId);
        }
        if (ids.isEmpty()) return;
        List<com.pmcl.core.market.ModFile> batch = cf.getFilesByIds(ids);
        java.util.Set<String> hit = new java.util.HashSet<>();
        for (com.pmcl.core.market.ModFile f : batch) {
            if (f == null || f.getFileId() == null) continue;
            cfFileCache.put(f.getFileId(), fromModFile(f));
            hit.add(f.getFileId());
        }
        for (String id : ids) {
            if (hit.contains(id)) continue;
            ModpackFile mf = byFileId.get(id);
            com.pmcl.core.market.ModFile one = cf.getFile(mf.projectId, id);
            if (one != null) {
                cfFileCache.put(id, fromModFile(one));
            }
        }
    }

    private CfResolved fromModFile(com.pmcl.core.market.ModFile f) {
        List<String> mirrors = new ArrayList<>();
        String url = f.getDownloadUrl() != null ? f.getDownloadUrl() : "";
        long fileIdNum = 0;
        try { fileIdNum = Long.parseLong(f.getFileId()); } catch (NumberFormatException ignored) {}
        if (fileIdNum > 0 && f.getFileName() != null && !f.getFileName().isEmpty()) {
            for (String cdn : forgeCdnUrls(fileIdNum, f.getFileName())) {
                if (!cdn.equals(url) && !mirrors.contains(cdn)) mirrors.add(cdn);
            }
        }
        if (url.isEmpty() && !f.getProjectId().isEmpty()) {
            String fallback = "https://www.curseforge.com/api/v1/mods/" + f.getProjectId()
                    + "/files/" + f.getFileId() + "/download";
            if (!mirrors.contains(fallback)) mirrors.add(fallback);
        }
        List<String> gv = f.getGameVersions() != null ? f.getGameVersions() : List.of();
        return new CfResolved(url, f.getSha1() != null ? f.getSha1() : "",
                f.getSha512() != null ? f.getSha512() : "",
                f.getFileName() != null ? f.getFileName() : "", mirrors, gv);
    }

    private static List<String> forgeCdnUrls(long fileId, String fileName) {
        String encoded;
        try {
            encoded = java.net.URLEncoder.encode(fileName, java.nio.charset.StandardCharsets.UTF_8)
                    .replace("+", "%20");
        } catch (Exception e) {
            encoded = fileName;
        }
        long n1 = fileId / 1000;
        long n2 = fileId % 1000;
        String path = n1 + "/" + n2 + "/" + encoded;
        return List.of(
                "https://edge.forgecdn.net/files/" + path,
                "https://mediafilez.forgecdn.net/files/" + path,
                "https://media.forgecdn.net/files/" + path
        );
    }

    private CfResolved resolveCurseForgeFile(String projectId, String fileId) {
        CfResolved cached = cfFileCache.get(fileId);
        if (cached != null) return cached;
        try {
            CurseForgeClient cf = curseForgeFiles();
            if (cf == null) return new CfResolved("", "", "", "", List.of(), List.of());
            com.pmcl.core.market.ModFile f = cf.getFile(projectId, fileId);
            if (f != null) {
                CfResolved r = fromModFile(f);
                cfFileCache.put(fileId, r);
                return r;
            }
        } catch (Exception e) {
            System.err.println("[ModpackManager] CF 模组查询失败: "
                    + projectId + "/" + fileId + " - " + Exceptions.rootMessage(e));
        }
        return new CfResolved("", "", "", "", List.of(), List.of());
    }

    private static final class CfResolved {
        final String url;
        final String sha1;
        final String sha512;
        final String fileName;
        final List<String> mirrors;
        final List<String> gameVersions;
        CfResolved(String url, String sha1, String sha512, String fileName, List<String> mirrors,
                   List<String> gameVersions) {
            this.url = url == null ? "" : url;
            this.sha1 = sha1 == null ? "" : sha1;
            this.sha512 = sha512 == null ? "" : sha512;
            this.fileName = fileName == null ? "" : fileName;
            this.mirrors = mirrors != null ? mirrors : List.of();
            this.gameVersions = gameVersions != null ? gameVersions : List.of();
        }
    }

    // ===== 导出 =====

    /**
     * 导出整合包为 Modrinth .mrpack 格式。
     *
     * @param versionId   要导出的版本 ID（或实例名）
     * @param targetPath  目标文件路径（.mrpack）
     * @param onProgress  进度回调
     */
    public CompletableFuture<Void> exportModpack(String versionId, Path targetPath,
                                                  Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                doExport(versionId, targetPath, onProgress);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "整合包导出失败: " + e.getMessage()));
                }
                throw new RuntimeException("整合包导出失败", e);
            }
        });
    }

    private void doExport(String versionId, Path targetPath,
                          Consumer<InstallProgress> progress) throws Exception {
        Path gameDir = new com.pmcl.core.launch.GameDirResolver(config, preferences)
                .resolveGameDir(versionId);

        if (!Files.isDirectory(gameDir)) {
            throw new IOException("版本目录不存在: " + gameDir);
        }

        Path modsDir = gameDir.resolve("mods");
        if (!Files.isDirectory(modsDir)) {
            throw new IOException("mods 目录不存在，无法导出整合包");
        }

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_VERSION_JSON, 0, 0,
                "正在收集模组信息..."));

        // 收集 mods 列表
        List<Path> modFiles = new ArrayList<>();
        try (var stream = Files.list(modsDir)) {
            stream.filter(p -> p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")
                    && !p.toString().endsWith(".disabled"))
                    .forEach(modFiles::add);
        }

        // S11: 从 modpack.json 读取真实游戏版本（versionId 是实例目录名，不是 MC 版本）
        // 否则导出的整合包导入时无法匹配 Mojang 版本，导入必然失败
        String gameVersion = versionId;
        Path modpackJson = gameDir.resolve("modpack.json");
        if (Files.isRegularFile(modpackJson)) {
            try {
                JsonObject info = JsonParser.parseString(Files.readString(modpackJson,
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                String gv = safeStr(info, "gameVersion", "");
                if (!gv.isEmpty()) gameVersion = gv;
            } catch (Exception ignored) {
            }
        }

        // 生成 modrinth.index.json
        JsonObject index = new JsonObject();
        index.addProperty("formatVersion", 1);
        index.addProperty("game", "minecraft");
        index.addProperty("versionId", versionId);
        index.addProperty("name", versionId);

        JsonObject dependencies = new JsonObject();
        dependencies.addProperty("minecraft", gameVersion);
        index.add("dependencies", dependencies);

        var filesArray = new com.google.gson.JsonArray();
        for (int i = 0; i < modFiles.size(); i++) {
            Path mod = modFiles.get(i);
            JsonObject fileObj = new JsonObject();
            fileObj.addProperty("path", "mods/" + mod.getFileName().toString());
            var hashes = new JsonObject();
            hashes.addProperty("sha1", sha1Hex(mod));
            fileObj.add("hashes", hashes);
            fileObj.addProperty("size", Files.size(mod));
            // 无下载 URL，标记为本地文件（导入方需手动处理）
            fileObj.addProperty("downloads", "");
            filesArray.add(fileObj);

            if (progress != null) progress.accept(new InstallProgress(
                    InstallProgress.Stage.DOWNLOAD_CLIENT, i + 1, modFiles.size(),
                    "正在处理模组 (" + (i + 1) + "/" + modFiles.size() + ")..."));
        }
        index.add("files", filesArray);

        // 打包 zip
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSET_INDEX, 0, 0,
                "正在打包整合包..."));

        com.pmcl.core.util.FileUtils.replaceAtomically(targetPath, zipTmp -> {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipTmp))) {
            // 写入 modrinth.index.json
            zos.putNextEntry(new ZipEntry("modrinth.index.json"));
            zos.write(index.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();

            // 写入 overrides/mods/*.jar
            for (Path mod : modFiles) {
                String entryName = "overrides/mods/" + mod.getFileName().toString();
                zos.putNextEntry(new ZipEntry(entryName));
                Files.copy(mod, zos);
                zos.closeEntry();
            }

            // 写入 overrides 中的其他目录（config, resourcepacks, shaderpacks, options.txt）
            addOverrideDir(zos, gameDir, "config");
            addOverrideDir(zos, gameDir, "resourcepacks");
            addOverrideDir(zos, gameDir, "shaderpacks");
            addOverrideFile(zos, gameDir, "options.txt");
        }
        });

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DONE, 0, 0,
                "整合包已导出: " + targetPath));
    }

    /**
     * 导出 CurseForge 格式整合包（manifest.json + overrides）。
     * <p>
     * 离线导出：files 数组留空（无 projectID/fileID），所有 mods 直接放入
     * overrides/mods/。此格式可被 HMCL / PCL2 / MultiMC / CurseForge 客户端导入。
     *
     * @param versionId  基础版本 ID
     * @param targetPath 目标 .zip 路径
     * @param onProgress 进度回调
     */
    public CompletableFuture<Void> exportCurseForge(String versionId, Path targetPath,
                                                    Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                doExportCurseForge(versionId, targetPath, onProgress);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "CurseForge 整合包导出失败: " + e.getMessage()));
                }
                throw new RuntimeException("CurseForge 整合包导出失败", e);
            }
        });
    }

    private void doExportCurseForge(String versionId, Path targetPath,
                                    Consumer<InstallProgress> progress) throws Exception {
        Path gameDir = new com.pmcl.core.launch.GameDirResolver(config, preferences)
                .resolveGameDir(versionId);
        if (!Files.isDirectory(gameDir)) {
            throw new IOException("版本目录不存在: " + gameDir);
        }
        Path modsDir = gameDir.resolve("mods");
        if (!Files.isDirectory(modsDir)) {
            throw new IOException("mods 目录不存在，无法导出整合包");
        }

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_VERSION_JSON, 0, 0,
                "正在收集模组信息..."));

        // 尝试从 modpack.json 读取 loader 信息
        String loader = "";
        String loaderVersion = "";
        String author = "PMCL";
        // S11: gameVersion 必须从 modpack.json 读取，versionId 是实例目录名而非 MC 版本
        String gameVersion = versionId;
        Path modpackJson = gameDir.resolve("modpack.json");
        if (Files.isRegularFile(modpackJson)) {
            try {
                JsonObject info = JsonParser.parseString(Files.readString(modpackJson, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                if (info.has("loader")) loader = safeStr(info, "loader", "");
                if (info.has("loaderVersion")) loaderVersion = safeStr(info, "loaderVersion", "");
                if (info.has("author")) author = safeStr(info, "author", "PMCL");
                String gv = safeStr(info, "gameVersion", "");
                if (!gv.isEmpty()) gameVersion = gv;
            } catch (Exception ignored) {
            }
        }

        // 收集 mods 列表
        List<Path> modFiles = new ArrayList<>();
        try (var stream = Files.list(modsDir)) {
            stream.filter(p -> p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")
                    && !p.toString().endsWith(".disabled"))
                    .forEach(modFiles::add);
        }

        // 在线 fingerprint 查询：补全 projectID/fileID
        // CurseForge 整合包标准要求 manifest.files 包含 projectID/fileID，
        // 离线导出（无 API Key 或查询失败）时 files 留空，mods 直接打包到 overrides/。
        com.google.gson.JsonArray filesArray = new com.google.gson.JsonArray();
        boolean onlineMode = false;
        int matchedCount = 0;
        java.util.Set<Path> matchedMods = new java.util.HashSet<>();
        CurseForgeClient cfClient = null;
        if (modMarketManager != null && modMarketManager.hasCurseForge()) {
            for (com.pmcl.core.market.ModMarketClient c : modMarketManager.getClients()) {
                if (c instanceof CurseForgeClient) {
                    cfClient = (CurseForgeClient) c;
                    break;
                }
            }
        }
        if (cfClient != null) {
            try {
                if (progress != null) progress.accept(new InstallProgress(
                        InstallProgress.Stage.DOWNLOAD_VERSION_JSON, 0, 0,
                        "正在在线查询模组 CurseForge 信息..."));
                // 计算 Murmur2 哈希并批量查询（只查一次，结果缓存到 modHashes）
                java.util.List<Long> fingerprints = new java.util.ArrayList<>();
                java.util.Map<Path, Long> modHashes = new java.util.HashMap<>();
                for (Path mod : modFiles) {
                    long hash = computeMurmur2(mod);
                    fingerprints.add(hash);
                    modHashes.put(mod, hash);
                }
                java.util.Map<Long, JsonObject> lookup = cfClient.fingerprintLookup(fingerprints);
                for (Path mod : modFiles) {
                    long hash = modHashes.get(mod);
                    JsonObject info = lookup.get(hash);
                    if (info != null) {
                        // 在线匹配成功：写入 files 数组，不打包到 overrides
                        long projId = info.get("projectID").getAsLong();
                        long fileId = info.get("fileID").getAsLong();
                        JsonObject f = new JsonObject();
                        f.addProperty("projectID", projId);
                        f.addProperty("fileID", fileId);
                        f.addProperty("required", true);
                        filesArray.add(f);
                        matchedMods.add(mod);
                        matchedCount++;
                    }
                }
                onlineMode = matchedCount > 0;
                if (progress != null) progress.accept(new InstallProgress(
                        InstallProgress.Stage.DOWNLOAD_VERSION_JSON, matchedCount, modFiles.size(),
                        "CurseForge 在线匹配: " + matchedCount + "/" + modFiles.size() + " 个模组"));
            } catch (Throwable e) {
                System.err.println("[ModpackManager] CurseForge fingerprint 查询失败，回退离线模式: "
                        + e.getMessage());
                onlineMode = false;
            }
        }

        // 构建 CurseForge manifest.json
        JsonObject manifest = new JsonObject();
        manifest.addProperty("manifestType", "minecraftModpack");
        manifest.addProperty("manifestVersion", 1);
        manifest.addProperty("name", versionId);
        manifest.addProperty("version", versionId);
        manifest.addProperty("author", author);
        if (onlineMode) {
            manifest.addProperty("author", author + " (CurseForge 在线导出)");
        }

        // minecraft.version + modLoaders
        JsonObject minecraft = new JsonObject();
        // S11: 使用真实 MC 版本而非实例目录名
        minecraft.addProperty("version", gameVersion);
        var modLoaders = new com.google.gson.JsonArray();
        if (!loader.isEmpty()) {
            // CF 格式: "fabric-<ver>" / "forge-<ver>" / "quilt-<ver>" / "neoforge-<ver>"
            String loaderId = loader.toLowerCase();
            if (!loaderVersion.isEmpty()) {
                loaderId = loaderId + "-" + loaderVersion;
            }
            JsonObject ml = new JsonObject();
            ml.addProperty("id", loaderId);
            ml.addProperty("primary", true);
            modLoaders.add(ml);
        }
        minecraft.add("modLoaders", modLoaders);
        manifest.add("minecraft", minecraft);

        // files 数组：在线模式含 projectID/fileID；离线模式留空
        manifest.add("files", filesArray);
        manifest.addProperty("overrides", "overrides");

        // 打包 zip
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSET_INDEX, 0, 0,
                "正在打包整合包..."));

        com.pmcl.core.util.FileUtils.replaceAtomically(targetPath, zipTmp -> {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipTmp))) {
            // 写入 manifest.json
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifest.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();

            // 写入 modlist.html（CF 标准可选文件，列出模组名）
            StringBuilder html = new StringBuilder();
            html.append("<ul>");
            for (int i = 0; i < modFiles.size(); i++) {
                String name = modFiles.get(i).getFileName().toString();
                html.append("<li>").append(name).append("</li>");
                if (progress != null) progress.accept(new InstallProgress(
                        InstallProgress.Stage.DOWNLOAD_CLIENT, i + 1, modFiles.size(),
                        "正在处理模组 (" + (i + 1) + "/" + modFiles.size() + ")..."));
            }
            html.append("</ul>");
            zos.putNextEntry(new ZipEntry("modlist.html"));
            zos.write(html.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();

            // 写入 overrides/mods/*.jar
            // 在线模式下，已匹配的 mod 不打包（由导入时从 CurseForge API 下载）；
            // 未匹配的 mod 仍打包到 overrides（避免模组丢失）
            for (Path mod : modFiles) {
                if (matchedMods.contains(mod)) continue;
                String entryName = "overrides/mods/" + mod.getFileName().toString();
                zos.putNextEntry(new ZipEntry(entryName));
                Files.copy(mod, zos);
                zos.closeEntry();
            }

            // 写入 overrides 中的其他目录
            addOverrideDir(zos, gameDir, "config");
            addOverrideDir(zos, gameDir, "resourcepacks");
            addOverrideDir(zos, gameDir, "shaderpacks");
            addOverrideFile(zos, gameDir, "options.txt");
        }
        });

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DONE, 0, 0,
                "CurseForge 整合包已导出: " + targetPath));
    }

    private void addOverrideDir(ZipOutputStream zos, Path gameDir, String dirName) throws IOException {
        Path dir = gameDir.resolve(dirName);
        if (!Files.isDirectory(dir)) return;
        // M88 / H26: Files.walk 深度上限 + 跳过符号链接
        try (var stream = Files.walk(dir, 32)) {
            var it = stream.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                // 跳过符号链接：避免链接到 gameDir 外部造成 zip 内容泄漏或循环
                if (Files.isSymbolicLink(p)) continue;
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) continue;
                String relative = gameDir.relativize(p).toString().replace('\\', '/');
                String entryName = "overrides/" + relative;
                // ZIP SLIP 防护
                if (!entryName.startsWith("overrides/")) continue;
                zos.putNextEntry(new ZipEntry(entryName));
                Files.copy(p, zos);
                zos.closeEntry();
            }
        }
    }

    private void addOverrideFile(ZipOutputStream zos, Path gameDir, String fileName) throws IOException {
        Path file = gameDir.resolve(fileName);
        if (!Files.isRegularFile(file)) return;
        zos.putNextEntry(new ZipEntry("overrides/" + fileName));
        Files.copy(file, zos);
        zos.closeEntry();
    }

    // ===== CurseForge Murmur2 哈希 =====

    /**
     * 计算 mod 文件的 Murmur2_32 哈希（CurseForge fingerprint 算法）。
     * <p>
     * CurseForge 使用变体 Murmur2：读取文件字节，UTF-8 解码后计算 Murmur2_32。
     * 算法参考：<a href="https://minecraft.wiki/w/CurseForge_fingerprint">Minecraft Wiki</a>
     */
    /** H24: 流式计算 Murmur2，避免整 jar 读入内存。 */
    static long computeMurmur2(Path file) throws IOException {
        long fileSize = Files.size(file);
        if (fileSize > Integer.MAX_VALUE) {
            throw new IOException("file too large for Murmur2: " + file);
        }
        int length = (int) fileSize;
        int h = length != 0 ? length : 0;
        try (InputStream in = new java.io.BufferedInputStream(Files.newInputStream(file))) {
            byte[] buf = new byte[8192];
            byte[] hold = new byte[4];
            int holdLen = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                int off = 0;
                if (holdLen > 0) {
                    while (holdLen < 4 && off < n) {
                        hold[holdLen++] = buf[off++];
                    }
                    if (holdLen == 4) {
                        int k = (hold[0] & 0xFF)
                                | ((hold[1] & 0xFF) << 8)
                                | ((hold[2] & 0xFF) << 16)
                                | ((hold[3] & 0xFF) << 24);
                        k *= 0x5bd1e995;
                        k ^= (k >>> 24);
                        k *= 0x5bd1e995;
                        h *= 0x5bd1e995;
                        h ^= k;
                        holdLen = 0;
                    }
                }
                while (off + 4 <= n) {
                    int k = (buf[off] & 0xFF)
                            | ((buf[off + 1] & 0xFF) << 8)
                            | ((buf[off + 2] & 0xFF) << 16)
                            | ((buf[off + 3] & 0xFF) << 24);
                    k *= 0x5bd1e995;
                    k ^= (k >>> 24);
                    k *= 0x5bd1e995;
                    h *= 0x5bd1e995;
                    h ^= k;
                    off += 4;
                }
                while (off < n) {
                    hold[holdLen++] = buf[off++];
                }
            }
            switch (holdLen) {
                case 3:
                    h ^= (hold[2] & 0xFF) << 16;
                case 2:
                    h ^= (hold[1] & 0xFF) << 8;
                case 1:
                    h ^= (hold[0] & 0xFF);
                    h *= 0x5bd1e995;
            }
        }
        h ^= (h >>> 13);
        h *= 0x5bd1e995;
        h ^= (h >>> 15);
        return h & 0xFFFFFFFFL;
    }

    /**
     * CurseForge 使用的 Murmur2_32 变体实现。
     * <p>
     * 与标准 Murmur2 区别：输入为字节数组，按小端 uint32 读取处理。
     */
    static long murmur2(byte[] data) {
        // CurseForge Murmur2 实现（参考 OpenEye/Glyph 工具）
        int length = data.length;
        int h = (length & 0xFFFFFFFF) != 0 ? length : 0;
        int i = 0;

        while (length >= 4) {
            int k = (data[i] & 0xFF)
                    | ((data[i + 1] & 0xFF) << 8)
                    | ((data[i + 2] & 0xFF) << 16)
                    | ((data[i + 3] & 0xFF) << 24);
            k *= 0x5bd1e995;
            k ^= (k >>> 24);
            k *= 0x5bd1e995;

            h *= 0x5bd1e995;
            h ^= k;

            i += 4;
            length -= 4;
        }

        switch (length) {
            case 3:
                h ^= (data[i + 2] & 0xFF) << 16;
            case 2:
                h ^= (data[i + 1] & 0xFF) << 8;
            case 1:
                h ^= (data[i] & 0xFF);
                h *= 0x5bd1e995;
        }

        h ^= (h >>> 13);
        h *= 0x5bd1e995;
        h ^= (h >>> 15);

        // 转为无符号 long
        return h & 0xFFFFFFFFL;
    }

    // ===== MultiMC 格式导出 =====

    /**
     * 导出 MultiMC 格式整合包（mmc-pack.json + instance.cfg）。
     * <p>
     * MultiMC 格式特点：
     * - instance.cfg: 实例配置（键值对，类似 INI）
     * - mmc-pack.json: 组件清单（components 数组，含 MC 版本和加载器）
     * - .minecraft/: 实际游戏文件（mods/configs 等）
     */
    public CompletableFuture<Void> exportMultiMC(String versionId, Path targetPath,
                                                  Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                doExportMultiMC(versionId, targetPath, onProgress);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "MultiMC 整合包导出失败: " + e.getMessage()));
                }
                throw new RuntimeException("MultiMC 整合包导出失败", e);
            }
        });
    }

    private void doExportMultiMC(String versionId, Path targetPath,
                                  Consumer<InstallProgress> progress) throws Exception {
        Path gameDir = resolveGameDir(versionId);
        if (!Files.isDirectory(gameDir)) {
            throw new IOException("版本目录不存在: " + gameDir);
        }

        // 读取 modpack.json 元数据
        String loader = "";
        String loaderVersion = "";
        String gameVersion = versionId;
        Path modpackJson = gameDir.resolve("modpack.json");
        if (Files.isRegularFile(modpackJson)) {
            try {
                JsonObject info = JsonParser.parseString(Files.readString(modpackJson,
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                loader = safeStr(info, "loader", "");
                loaderVersion = safeStr(info, "loaderVersion", "");
                String gv = safeStr(info, "gameVersion", "");
                if (!gv.isEmpty()) gameVersion = gv;
            } catch (Exception ignored) {}
        }

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSET_INDEX, 0, 0,
                "正在打包 MultiMC 整合包..."));

        String mmcGame = gameVersion;
        String mmcLoader = loader;
        String mmcLoaderVersion = loaderVersion;
        com.pmcl.core.util.FileUtils.replaceAtomically(targetPath, zipTmp -> {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipTmp))) {
            // instance.cfg（INI 格式）
            StringBuilder cfg = new StringBuilder();
            cfg.append("InstanceType=OneSix\n");
            cfg.append("name=").append(versionId).append("\n");
            cfg.append("ManagedPack=false\n");
            cfg.append("lastLaunchTime=0\n");
            zos.putNextEntry(new ZipEntry("instance.cfg"));
            zos.write(cfg.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();

            // mmc-pack.json
            JsonObject pack = new JsonObject();
            pack.addProperty("formatVersion", 1);
            com.google.gson.JsonArray components = new com.google.gson.JsonArray();

            // Minecraft 组件
            JsonObject mc = new JsonObject();
            mc.addProperty("uid", "net.minecraft");
            mc.addProperty("version", mmcGame);
            mc.addProperty("important", true);
            components.add(mc);

            // 加载器组件
            if (!mmcLoader.isEmpty()) {
                JsonObject ld = new JsonObject();
                String uid = switch (mmcLoader.toLowerCase()) {
                    case "fabric" -> "net.fabricmc.fabric-loader";
                    case "forge" -> "net.minecraftforge";
                    case "quilt" -> "org.quiltmc.quilt-loader";
                    case "neoforge" -> "net.neoforged";
                    default -> mmcLoader;
                };
                ld.addProperty("uid", uid);
                if (!mmcLoaderVersion.isEmpty()) {
                    ld.addProperty("version", mmcLoaderVersion);
                }
                ld.addProperty("important", true);
                components.add(ld);
            }
            pack.add("components", components);
            zos.putNextEntry(new ZipEntry("mmc-pack.json"));
            zos.write(pack.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();

            // .minecraft/mods/*.jar
            Path modsDir = gameDir.resolve("mods");
            if (Files.isDirectory(modsDir)) {
                try (var stream = Files.list(modsDir)) {
                    stream.filter(p -> p.toString().toLowerCase().endsWith(".jar")
                            && !p.toString().endsWith(".disabled"))
                            .forEach(p -> {
                                try {
                                    String entryName = ".minecraft/mods/" + p.getFileName();
                                    zos.putNextEntry(new ZipEntry(entryName));
                                    Files.copy(p, zos);
                                    zos.closeEntry();
                                } catch (IOException e) {
                                    throw new RuntimeException(e);
                                }
                            });
                }
            }

            // 其他 override 目录
            addMmcOverrideDir(zos, gameDir, "config");
            addMmcOverrideDir(zos, gameDir, "resourcepacks");
            addMmcOverrideDir(zos, gameDir, "shaderpacks");
            addMmcOverrideFile(zos, gameDir, "options.txt");
        }
        });

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DONE, 0, 0,
                "MultiMC 整合包已导出: " + targetPath));
    }

    private void addMmcOverrideDir(ZipOutputStream zos, Path gameDir, String dirName) throws IOException {
        Path dir = gameDir.resolve(dirName);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return;
        // H26: 深度上限 + 不跟随符号链接（与 addOverrideDir / InstanceExporter 一致）
        try (var stream = Files.walk(dir, 32)) {
            var it = stream.iterator();
            while (it.hasNext()) {
                Path f = it.next();
                if (Files.isSymbolicLink(f)) continue;
                if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) continue;
                String rel = dir.getParent().relativize(f).toString().replace('\\', '/');
                String entryName = ".minecraft/" + rel;
                zos.putNextEntry(new ZipEntry(entryName));
                Files.copy(f, zos);
                zos.closeEntry();
            }
        }
    }

    private void addMmcOverrideFile(ZipOutputStream zos, Path gameDir, String fileName) throws IOException {
        Path file = gameDir.resolve(fileName);
        if (!Files.isRegularFile(file)) return;
        zos.putNextEntry(new ZipEntry(".minecraft/" + fileName));
        Files.copy(file, zos);
        zos.closeEntry();
    }

    // ===== 纯 zip/服务器包导出 =====

    /**
     * 导出纯 zip/服务器包（无 manifest，直接打包完整游戏目录）。
     * <p>
     * 适用于：
     * - 服务器分发给玩家客户端文件
     * - 纯备份用途
     * - 不需要整合包标准格式的场景
     * <p>
     * 打包内容：mods/configs/resourcepacks/shaderpacks/options.txt + 可选 world 目录。
     */
    public CompletableFuture<Void> exportServerPack(String versionId, Path targetPath,
                                                     boolean includeWorld,
                                                     Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                doExportServerPack(versionId, targetPath, includeWorld, onProgress);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "服务器包导出失败: " + e.getMessage()));
                }
                throw new RuntimeException("服务器包导出失败", e);
            }
        });
    }

    private void doExportServerPack(String versionId, Path targetPath,
                                     boolean includeWorld,
                                     Consumer<InstallProgress> progress) throws Exception {
        Path gameDir = resolveGameDir(versionId);
        if (!Files.isDirectory(gameDir)) {
            throw new IOException("版本目录不存在: " + gameDir);
        }

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSET_INDEX, 0, 0,
                "正在打包服务器包..."));

        com.pmcl.core.util.FileUtils.replaceAtomically(targetPath, zipTmp -> {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipTmp))) {
            // 打包 mods/
            addServerPackDir(zos, gameDir, "mods");
            addServerPackDir(zos, gameDir, "config");
            addServerPackDir(zos, gameDir, "resourcepacks");
            addServerPackDir(zos, gameDir, "shaderpacks");
            addServerPackFile(zos, gameDir, "options.txt");
            // 可选：打包存档
            if (includeWorld) {
                addServerPackDir(zos, gameDir, "saves");
                addServerPackDir(zos, gameDir, "world");
            }
            // 打包 modpack.json（如果有，用于版本信息）
            addServerPackFile(zos, gameDir, "modpack.json");
        }
        });

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DONE, 0, 0,
                "服务器包已导出: " + targetPath));
    }

    private void addServerPackDir(ZipOutputStream zos, Path gameDir, String dirName) throws IOException {
        Path dir = gameDir.resolve(dirName);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return;
        // H26: 深度上限 + 不跟随符号链接
        try (var stream = Files.walk(dir, 32)) {
            var it = stream.iterator();
            while (it.hasNext()) {
                Path f = it.next();
                if (Files.isSymbolicLink(f)) continue;
                if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) continue;
                String rel = dir.getParent().relativize(f).toString().replace('\\', '/');
                zos.putNextEntry(new ZipEntry(rel));
                Files.copy(f, zos);
                zos.closeEntry();
            }
        }
    }

    private void addServerPackFile(ZipOutputStream zos, Path gameDir, String fileName) throws IOException {
        Path file = gameDir.resolve(fileName);
        if (!Files.isRegularFile(file)) return;
        zos.putNextEntry(new ZipEntry(fileName));
        Files.copy(file, zos);
        zos.closeEntry();
    }

    // ===== PMCL 私有格式 .lsl3 导出 =====

    /**
     * 导出 PMCL 私有格式 .lsl3。
     * <p>
     * .lsl3 格式设计：
     * - pmcl.json: 元数据（版本信息、加载器、PMCL 版本、导出时间）
     * - mods.json: mod 清单（文件名 + SHA1 + 大小，用于增量更新校验）
     * - files/: 所有游戏文件（mods/configs/resourcepacks 等）
     * <p>
     * 优势：含完整 SHA1 校验，支持增量更新；比 CF 格式更紧凑（无 projectID 依赖）。
     */
    public CompletableFuture<Void> exportLsl3(String versionId, Path targetPath,
                                               Consumer<InstallProgress> onProgress) {
        return CompletableFuture.runAsync(() -> {
            try {
                doExportLsl3(versionId, targetPath, onProgress);
            } catch (Throwable e) {
                if (onProgress != null) {
                    onProgress.accept(new InstallProgress(InstallProgress.Stage.FAILED, 0, 0,
                            "LSL3 整合包导出失败: " + e.getMessage()));
                }
                throw new RuntimeException("LSL3 整合包导出失败", e);
            }
        });
    }

    private void doExportLsl3(String versionId, Path targetPath,
                              Consumer<InstallProgress> progress) throws Exception {
        Path gameDir = resolveGameDir(versionId);
        if (!Files.isDirectory(gameDir)) {
            throw new IOException("版本目录不存在: " + gameDir);
        }

        // 读取 modpack.json 元数据
        String loader = "";
        String loaderVersion = "";
        String gameVersion = versionId;
        String author = "PMCL";
        Path modpackJson = gameDir.resolve("modpack.json");
        if (Files.isRegularFile(modpackJson)) {
            try {
                JsonObject info = JsonParser.parseString(Files.readString(modpackJson,
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                loader = safeStr(info, "loader", "");
                loaderVersion = safeStr(info, "loaderVersion", "");
                String gv = safeStr(info, "gameVersion", "");
                if (!gv.isEmpty()) gameVersion = gv;
                author = safeStr(info, "author", "PMCL");
            } catch (Exception ignored) {}
        }

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_VERSION_JSON, 0, 0,
                "正在收集模组信息..."));

        // 收集 mods 列表并计算 SHA1
        Path modsDir = gameDir.resolve("mods");
        com.google.gson.JsonArray modsList = new com.google.gson.JsonArray();
        if (Files.isDirectory(modsDir)) {
            try (var stream = Files.list(modsDir)) {
                java.util.List<Path> modFiles = new java.util.ArrayList<>();
                stream.filter(p -> p.toString().toLowerCase().endsWith(".jar")
                        && !p.toString().endsWith(".disabled"))
                        .forEach(modFiles::add);
                int idx = 0;
                for (Path mod : modFiles) {
                    String sha1 = sha1Hex(mod);
                    long size = Files.size(mod);
                    JsonObject entry = new JsonObject();
                    entry.addProperty("file", "mods/" + mod.getFileName());
                    entry.addProperty("sha1", sha1);
                    entry.addProperty("size", size);
                    modsList.add(entry);
                    idx++;
                    if (progress != null) progress.accept(new InstallProgress(
                            InstallProgress.Stage.DOWNLOAD_CLIENT, idx, modFiles.size(),
                            "正在计算模组哈希 (" + idx + "/" + modFiles.size() + ")..."));
                }
            }
        }

        // 构建 pmcl.json 元数据
        JsonObject pmclMeta = new JsonObject();
        pmclMeta.addProperty("format", "lsl3");
        pmclMeta.addProperty("formatVersion", 1);
        pmclMeta.addProperty("name", versionId);
        pmclMeta.addProperty("gameVersion", gameVersion);
        pmclMeta.addProperty("loader", loader);
        pmclMeta.addProperty("loaderVersion", loaderVersion);
        pmclMeta.addProperty("author", author);
        pmclMeta.addProperty("pmclVersion", "2.2a");
        pmclMeta.addProperty("exportTime", java.time.Instant.now().toString());
        pmclMeta.add("mods", modsList);

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_ASSET_INDEX, 0, 0,
                "正在打包 LSL3 整合包..."));

        com.pmcl.core.util.FileUtils.replaceAtomically(targetPath, zipTmp -> {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipTmp))) {
            // 写入 pmcl.json
            zos.putNextEntry(new ZipEntry("pmcl.json"));
            zos.write(pmclMeta.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();

            // 写入 files/mods/*.jar
            if (Files.isDirectory(modsDir)) {
                try (var stream = Files.list(modsDir)) {
                    stream.filter(p -> p.toString().toLowerCase().endsWith(".jar")
                            && !p.toString().endsWith(".disabled"))
                            .forEach(p -> {
                                try {
                                    zos.putNextEntry(new ZipEntry("files/mods/" + p.getFileName()));
                                    Files.copy(p, zos);
                                    zos.closeEntry();
                                } catch (IOException e) {
                                    throw new RuntimeException(e);
                                }
                            });
                }
            }

            // 其他 override 目录
            addLsl3OverrideDir(zos, gameDir, "config");
            addLsl3OverrideDir(zos, gameDir, "resourcepacks");
            addLsl3OverrideDir(zos, gameDir, "shaderpacks");
            addLsl3OverrideFile(zos, gameDir, "options.txt");
        }
        });

        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DONE, 0, 0,
                "LSL3 整合包已导出: " + targetPath));
    }

    private void addLsl3OverrideDir(ZipOutputStream zos, Path gameDir, String dirName) throws IOException {
        Path dir = gameDir.resolve(dirName);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return;
        // H26: 深度上限 + 不跟随符号链接
        try (var stream = Files.walk(dir, 32)) {
            var it = stream.iterator();
            while (it.hasNext()) {
                Path f = it.next();
                if (Files.isSymbolicLink(f)) continue;
                if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) continue;
                String rel = dir.getParent().relativize(f).toString().replace('\\', '/');
                String entryName = "files/" + rel;
                zos.putNextEntry(new ZipEntry(entryName));
                Files.copy(f, zos);
                zos.closeEntry();
            }
        }
    }

    private void addLsl3OverrideFile(ZipOutputStream zos, Path gameDir, String fileName) throws IOException {
        Path file = gameDir.resolve(fileName);
        if (!Files.isRegularFile(file)) return;
        zos.putNextEntry(new ZipEntry("files/" + fileName));
        Files.copy(file, zos);
        zos.closeEntry();
    }

    /** 计算 SHA-1 十六进制哈希 */
    private static String sha1Hex(Path file) throws IOException {
        try (InputStream is = Files.newInputStream(file)) {
            java.security.MessageDigest md;
            try {
                md = java.security.MessageDigest.getInstance("SHA-1");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IOException("SHA-1 不可用", e);
            }
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        }
    }

    /** 解析版本目录（版本隔离或共享），与启动 gameDir 对齐 */
    private Path resolveGameDir(String versionId) {
        return new com.pmcl.core.launch.GameDirResolver(config, preferences)
                .resolveGameDir(versionId);
    }

    // ===== 列出已安装整合包 =====

    public List<InstalledModpack> listInstalledModpacks() {
        List<InstalledModpack> result = new ArrayList<>();

        // 1. PMCL 工作目录的 instances
        Path instancesDir = config.getWorkDir().resolve("instances");
        scanInstances(instancesDir, "PMCL", result);

        // 2. 外部启动器（系统所有 Minecraft 根目录的 instances）+ 各版本目录直接检查
        for (Path versionsDir : com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs()) {
            if (!Files.isDirectory(versionsDir)) continue;
            Path mcRoot = versionsDir.getParent();
            // 2a. 检查外部启动器的 instances 目录
            if (mcRoot != null) {
                Path externalInstances = mcRoot.resolve("instances");
                // 跳过 PMCL 自身（避免重复扫描）
                if (!externalInstances.equals(instancesDir)) {
                    scanInstances(externalInstances, "外部", result);
                }
            }
            // 2b. 每个版本目录直接检查 modpack.json（source = 版本 ID）
            try (var stream = Files.list(versionsDir)) {
                var it = stream.iterator();
                while (it.hasNext()) {
                    Path versionDir = it.next();
                    if (!Files.isDirectory(versionDir)) continue;
                    InstalledModpack mp = parseInstance(versionDir,
                            versionDir.getFileName().toString());
                    if (mp != null) result.add(mp);
                }
            } catch (IOException ignored) {
            }
        }
        return result;
    }

    /** 扫描指定 instances 目录下的所有整合包实例 */
    private void scanInstances(Path instancesDir, String source, List<InstalledModpack> result) {
        if (!Files.isDirectory(instancesDir)) return;
        try (var stream = Files.list(instancesDir)) {
            var it = stream.iterator();
            while (it.hasNext()) {
                Path dir = it.next();
                if (!Files.isDirectory(dir)) continue;
                InstalledModpack mp = parseInstance(dir, source);
                if (mp != null) result.add(mp);
            }
        } catch (IOException ignored) {
        }
    }

    /** 解析单个实例目录的 modpack.json，失败返回 null */
    private InstalledModpack parseInstance(Path dir, String source) {
        Path infoFile = dir.resolve("modpack.json");
        Path instFile = dir.resolve("instance.json");
        if (!Files.exists(infoFile) && !Files.exists(instFile)) return null;
        try {
            String name = dir.getFileName().toString();
            String gameVersion = "";
            String loader = "";
            String loaderVersion = "";
            if (Files.exists(infoFile)) {
                String json = Files.readString(infoFile, java.nio.charset.StandardCharsets.UTF_8);
                JsonObject o = JsonParser.parseString(json).getAsJsonObject();
                name = safeStr(o, "name", name);
                gameVersion = safeStr(o, "gameVersion", "");
                loader = safeStr(o, "loader", "");
                loaderVersion = safeStr(o, "loaderVersion", "");
            } else {
                InstanceInfo info = InstanceInfo.fromJson(
                        Files.readString(instFile, java.nio.charset.StandardCharsets.UTF_8), dir);
                if (info.getType() != InstanceInfo.Type.MODPACK) return null;
                name = info.getName();
                loader = info.getLoader() != null ? info.getLoader() : "";
                loaderVersion = info.getLoaderVersion() != null ? info.getLoaderVersion() : "";
                gameVersion = info.getBaseVersionId() != null ? info.getBaseVersionId() : "";
            }

            long modCount = 0;
            Path modsDir = dir.resolve("mods");
            if (Files.isDirectory(modsDir)) {
                try (var s = Files.list(modsDir)) {
                    modCount = s.filter(p -> p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")).count();
                }
            }
            return new InstalledModpack(name, gameVersion, loader,
                    loaderVersion, dir, modCount, source, dir.getFileName().toString());
        } catch (Throwable ignored) {
            // 跳过损坏的实例
            return null;
        }
    }

    // ===== 删除整合包实例 =====

    public void deleteModpack(String name) throws IOException {
        Path dir = resolvePackDirectory(name);
        if (!Files.isDirectory(dir)) {
            throw new IOException("整合包实例不存在: " + name);
        }
        deleteRecursive(dir);
    }

    /** 目录名优先；显示名仅在唯一命中时回退（兼容旧调用）。 */
    private Path resolvePackDirectory(String key) throws IOException {
        if (key == null || key.isBlank()
                || key.contains("..") || key.contains("/") || key.contains("\\")
                || key.indexOf('\0') >= 0) {
            throw new IOException("非法整合包名称: " + key);
        }
        Path instancesRoot = config.getWorkDir().resolve("instances").toAbsolutePath().normalize();
        Path dir = instancesRoot.resolve(key).normalize();
        if (!dir.startsWith(instancesRoot)) {
            throw new IOException("路径越界: " + key);
        }
        if (Files.isDirectory(dir)) return dir;
        Path named = null;
        int hits = 0;
        if (Files.isDirectory(instancesRoot)) {
            try (var stream = Files.list(instancesRoot)) {
                for (Path p : (Iterable<Path>) stream::iterator) {
                    if (!Files.isDirectory(p)) continue;
                    InstalledModpack mp = parseInstance(p, "PMCL");
                    if (mp != null && key.equals(mp.name)) {
                        named = p;
                        hits++;
                    }
                }
            }
        }
        if (hits == 1) return named;
        return dir;
    }

    private void deleteRecursive(Path path) throws IOException {
        // M87: 符号链接循环防护。直接对符号链接调用 Files.isDirectory 会跟随，
        // 可能进入循环导致 StackOverflowError；对符号链接本身只删除链接不递归。
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path);
            return;
        }
        if (Files.isDirectory(path)) {
            try (var stream = Files.list(path)) {
                var it = stream.iterator();
                while (it.hasNext()) {
                    deleteRecursive(it.next());
                }
            }
        }
        Files.deleteIfExists(path);
    }

    // ===== 更新检查 =====

    /**
     * 检查已安装整合包的 mod 是否有更新。
     * <p>
     * 流程：
     * <ol>
     *   <li>读取实例目录下的 source.json（导入时保存的原始 manifest）</li>
     *   <li>提取每个 mod 的 SHA1 哈希</li>
     *   <li>调用 Modrinth API {@code POST /version_files} 批量查询当前版本</li>
     *   <li>对每个 mod 的 project_id 调用 {@code GET /project/{id}/version} 获取最新版本</li>
     *   <li>对比 version_id，有差异的加入更新列表</li>
     * </ol>
     * 仅对 Modrinth 格式的整合包有效（CF 格式需要 CF API，FTB 格式 mods 已打包无哈希）。
     *
     * @param instanceName 实例名称（目录名）
     * @return 更新检查结果
     */
    public CompletableFuture<ModpackUpdateResult> checkForUpdates(String instanceName) {
        return CompletableFuture.supplyAsync(() -> {
            // H19: 拒绝 path traversal；与 InstanceManager / deleteModpack 一致
            if (instanceName == null || instanceName.isBlank()
                    || instanceName.contains("..") || instanceName.contains("/")
                    || instanceName.contains("\\") || instanceName.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("illegal instanceName: " + instanceName);
            }
            Path instancesRoot = config.getWorkDir().resolve("instances").toAbsolutePath().normalize();
            Path instanceDir;
            try {
                instanceDir = resolvePackDirectory(instanceName);
            } catch (IOException e) {
                return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0, e.getMessage());
            }
            if (!instanceDir.startsWith(instancesRoot)) {
                throw new IllegalArgumentException("instance path escapes instances dir: " + instanceName);
            }
            Path sourceFile = instanceDir.resolve("source.json");
            if (!Files.isRegularFile(sourceFile)) {
                return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0,
                        "缺少 source.json，无法检查更新（仅 Modrinth 格式支持）");
            }
            try {
                JsonObject source = JsonParser.parseString(Files.readString(sourceFile,
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                String gameVersion = safeStr(source, "gameVersion", "");
                String loader = safeStr(source, "loader", "");

                if (!source.has("files") || !source.get("files").isJsonArray()) {
                    return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0, null);
                }

                JsonArray filesArr = source.getAsJsonArray("files");
                if (filesArr.isEmpty()) {
                    return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0, null);
                }

                // 收集有 SHA1 哈希的 mod 文件
                List<String> hashes = new ArrayList<>();
                java.util.Map<String, String> hashToFile = new java.util.LinkedHashMap<>();
                for (JsonElement e : filesArr) {
                    JsonObject fo = e.getAsJsonObject();
                    String path = safeStr(fo, "path", "");
                    String hash = safeStr(fo, "hash", "");
                    if (!hash.isEmpty() && !path.isEmpty()) {
                        hashes.add(hash);
                        hashToFile.put(hash, path);
                    }
                }

                if (hashes.isEmpty()) {
                    return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0, null);
                }

                // 批量查询当前哈希对应的版本信息
                com.pmcl.core.market.ModrinthClient modrinth = modMarketManager != null
                        ? modMarketManager.getModrinthClient() : null;
                if (modrinth == null) {
                    return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0,
                            "Modrinth 客户端不可用");
                }
                java.util.Map<String, JsonObject> currentVersions = modrinth.batchCheckBySha1(hashes);

                // 收集需要查询最新版本的 project_id（去重）
                // hash -> { projectId, currentVersionId, currentVersionNumber, fileName }
                java.util.Map<String, String> hashToProjectId = new java.util.HashMap<>();
                java.util.Set<String> projectIds = new java.util.LinkedHashSet<>();
                java.util.Map<String, String> hashToCurrentVersionId = new java.util.HashMap<>();
                java.util.Map<String, String> hashToCurrentVersionNumber = new java.util.HashMap<>();

                for (String hash : hashes) {
                    JsonObject verInfo = currentVersions.get(hash);
                    if (verInfo == null) continue;
                    String pid = safeStr(verInfo, "project_id", "");
                    String vid = safeStr(verInfo, "id", "");
                    String vnum = safeStr(verInfo, "version_number", "");
                    if (!pid.isEmpty()) {
                        hashToProjectId.put(hash, pid);
                        hashToCurrentVersionId.put(hash, vid);
                        hashToCurrentVersionNumber.put(hash, vnum);
                        projectIds.add(pid);
                    }
                }

                // 查询每个 project 的最新版本（并行化，避免 100-200 个 mod 串行 HTTP 请求）
                List<ModUpdate> updates = new ArrayList<>();
                int checkedCount = hashToProjectId.size();

                ExecutorService pool = Executors.newFixedThreadPool(
                        Math.min(8, Math.max(2, hashToProjectId.size())));
                try {
                    ConcurrentHashMap<String, ModUpdate> resultMap = new ConcurrentHashMap<>();
                    List<CompletableFuture<Void>> futures = new ArrayList<>();
                    for (String hash : hashToProjectId.keySet()) {
                        final String pid = hashToProjectId.get(hash);
                        final String currentVid = hashToCurrentVersionId.get(hash);
                        final String currentVnum = hashToCurrentVersionNumber.get(hash);
                        String fileName = hashToFile.get(hash);
                        if (fileName.startsWith("mods/")) {
                            fileName = fileName.substring("mods/".length());
                        }
                        final String fn = fileName;
                        futures.add(CompletableFuture.runAsync(() -> {
                            try {
                                JsonObject latest = modrinth.getLatestVersion(pid, gameVersion, loader);
                                if (latest == null) return;

                                String latestVid = safeStr(latest, "id", "");
                                String latestVnum = safeStr(latest, "version_number", "");

                                // 对比 version_id，不同则有更新
                                if (!latestVid.isEmpty() && !latestVid.equals(currentVid)) {
                                    // 提取下载 URL
                                    String downloadUrl = "";
                                    if (latest.has("files") && latest.get("files").isJsonArray()) {
                                        for (JsonElement fe : latest.getAsJsonArray("files")) {
                                            JsonObject fobj = fe.getAsJsonObject();
                                            boolean primary = !fobj.has("primary") || fobj.get("primary").getAsBoolean();
                                            if (primary) {
                                                downloadUrl = safeStr(fobj, "url", "");
                                                break;
                                            }
                                        }
                                        // 如果没有 primary 文件，取第一个
                                        if (downloadUrl.isEmpty() && latest.getAsJsonArray("files").size() > 0) {
                                            downloadUrl = safeStr(latest.getAsJsonArray("files").get(0).getAsJsonObject(), "url", "");
                                        }
                                    }

                                    resultMap.put(hash, new ModUpdate(fn, currentVnum, latestVnum,
                                            pid, downloadUrl, loader));
                                }
                            } catch (Exception e) {
                                // 单个 mod 查询失败不中断整体检查
                                System.err.println("[ModpackManager] 查询 " + pid + " 最新版本失败: " + e.getMessage());
                            }
                        }, pool));
                    }
                    CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
                    // 按原 hashToProjectId.keySet() 顺序收集结果，保持顺序稳定
                    for (String hash : hashToProjectId.keySet()) {
                        ModUpdate mu = resultMap.get(hash);
                        if (mu != null) updates.add(mu);
                    }
                } finally {
                    pool.shutdown();
                }

                return new ModpackUpdateResult(instanceName, updates, checkedCount, null);
            } catch (Exception e) {
                return new ModpackUpdateResult(instanceName, new ArrayList<>(), 0,
                        "检查更新失败: " + e.getMessage());
            }
        });
    }

    // ===== 内部方法 =====

    private static ZipFile openZipFile(Path file) throws IOException {
        ZipFile utf8 = new ZipFile(file.toFile(), java.nio.charset.StandardCharsets.UTF_8);
        if (!zipNamesLookMojibake(utf8)) return utf8;
        utf8.close();
        return new ZipFile(file.toFile(), java.nio.charset.Charset.forName("IBM437"));
    }

    private static boolean zipNamesLookMojibake(ZipFile zf) {
        var en = zf.entries();
        int n = 0;
        while (en.hasMoreElements() && n++ < 64) {
            String name = en.nextElement().getName();
            if (name != null && name.indexOf('\uFFFD') >= 0) return true;
        }
        return false;
    }

    private ParsedManifest parseManifest(Path file) throws IOException {
        try (ZipFile zf = openZipFile(file)) {
            ManifestLocation loc = findManifestLocation(zf);
            if (loc != null) {
                return switch (loc.kind) {
                    case "modrinth" -> parseModrinthManifest(zf, loc.entry, loc.zipPrefix);
                    case "curseforge" -> parseCurseForgeManifest(zf, loc.entry, loc.zipPrefix);
                    case "lsl3" -> parseLsl3Manifest(zf, loc.entry, loc.zipPrefix);
                    case "multimc" -> parseMultiMCManifest(zf, loc.entry, loc.zipPrefix);
                    case "ftb" -> parseFtbManifest(zf, loc.entry, loc.zipPrefix);
                    default -> throw new IOException("未知整合包格式: " + loc.kind);
                };
            }
            String serverPrefix = detectServerPackPrefix(zf);
            if (serverPrefix != null) {
                return parseServerPackManifest(zf, serverPrefix);
            }
            throw new IOException("无法识别的整合包格式：缺少 modrinth.index.json、manifest.json、"
                    + "pmcl.json、mmc-pack.json、modpack.json 或 mods/ 目录");
        }
    }

    private static final String[][] MANIFEST_KINDS = {
            {"modrinth.index.json", "modrinth"},
            {"manifest.json", "curseforge"},
            {"pmcl.json", "lsl3"},
            {"mmc-pack.json", "multimc"},
            {"modpack.json", "ftb"}
    };

    private static final class ManifestLocation {
        final ZipEntry entry;
        final String kind;
        final String zipPrefix;
        ManifestLocation(ZipEntry entry, String kind, String zipPrefix) {
            this.entry = entry;
            this.kind = kind;
            this.zipPrefix = zipPrefix;
        }
    }

    private ManifestLocation findManifestLocation(ZipFile zf) {
        for (String[] k : MANIFEST_KINDS) {
            ZipEntry e = zf.getEntry(k[0]);
            if (e != null && !e.isDirectory()) {
                return new ManifestLocation(e, k[1], "");
            }
        }
        ManifestLocation[] byKind = new ManifestLocation[MANIFEST_KINDS.length];
        var en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String name = e.getName().replace('\\', '/');
            int slash = name.lastIndexOf('/');
            if (slash <= 0) continue;
            String file = name.substring(slash + 1);
            String prefix = name.substring(0, slash + 1);
            if (isContentDirPrefix(prefix)) continue;
            for (int i = 0; i < MANIFEST_KINDS.length; i++) {
                if (file.equals(MANIFEST_KINDS[i][0]) && byKind[i] == null) {
                    byKind[i] = new ManifestLocation(e, MANIFEST_KINDS[i][1], prefix);
                    break;
                }
            }
        }
        for (ManifestLocation loc : byKind) {
            if (loc != null) return loc;
        }
        return null;
    }

    /** 内容目录里的同名 json 不是清单（避免 zipPrefix 变成 minecraft/ 再叠一层）。 */
    private static boolean isContentDirPrefix(String prefix) {
        String p = prefix.toLowerCase(java.util.Locale.ROOT);
        return p.endsWith("overrides/") || p.endsWith("client-overrides/")
                || p.endsWith("minecraft/") || p.endsWith(".minecraft/")
                || p.endsWith("files/") || p.endsWith("mods/");
    }

    /** 根 mods/ 返回 ""；一层子目录 Pack/mods/ 返回 "Pack/"；否则 null。 */
    private String detectServerPackPrefix(ZipFile zf) {
        if (zf.getEntry("mods/") != null) return "";
        boolean rootJar = zf.stream().anyMatch(e -> {
            String n = e.getName().replace('\\', '/');
            return n.startsWith("mods/") && n.endsWith(".jar") && n.indexOf('/', 5) < 0;
        });
        if (rootJar) return "";
        java.util.Set<String> prefixes = new java.util.LinkedHashSet<>();
        zf.stream().forEach(e -> {
            String n = e.getName().replace('\\', '/');
            if (!n.endsWith(".jar")) return;
            int first = n.indexOf('/');
            if (first <= 0) return;
            String rest = n.substring(first + 1);
            if (rest.startsWith("mods/") && rest.indexOf('/', 5) < 0) {
                prefixes.add(n.substring(0, first + 1));
            }
        });
        return prefixes.size() == 1 ? prefixes.iterator().next() : null;
    }

    /** 解析 PMCL LSL3 格式清单 */
    private ParsedManifest parseLsl3Manifest(ZipFile zf, ZipEntry entry, String zipPrefix) throws IOException {
        String json;
        try (InputStream in = zf.getInputStream(entry)) {
            json = new String(com.pmcl.core.util.SafeZipExtractor.readLimited(in, MAX_MANIFEST_BYTES),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();

        String name = safeStr(root, "name", "未命名 LSL3 整合包");
        String gameVersion = safeStr(root, "gameVersion", "");
        String loader = safeStr(root, "loader", "");
        String loaderVersion = safeStr(root, "loaderVersion", "");
        String author = safeStr(root, "author", "PMCL");

        // P0-1: LSL3 的 mods 条目均为「包内已存在的文件」，没有下载 URL。
        // 过去把它们放进 files 会让 doImport 第 4 步立刻抛「无下载 URL」而整体失败，
        // 永远走不到第 5 步 extractOverrides。这些文件由 extractOverrides 从
        // files/ 前缀解压即可，因此 files 列表必须留空。
        // 仅当条目显式提供了 url 时才作为网络下载项。
        List<ModpackFile> files = new ArrayList<>();
        if (root.has("mods") && root.get("mods").isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray("mods")) {
                if (!e.isJsonObject()) continue;
                JsonObject m = e.getAsJsonObject();
                String filePath = safeStr(m, "file", "");
                String url = safeStr(m, "url", safeStr(m, "downloadUrl", ""));
                if (filePath.isEmpty() || url.isEmpty()) continue;
                String sha1 = safeStr(m, "sha1", "");
                long size = m.has("size") && !m.get("size").isJsonNull()
                        ? m.get("size").getAsLong() : 0L;
                // 目标路径相对实例根目录，不带 files/ 前缀（那是 zip 内前缀）
                files.add(new ModpackFile(
                        normalizeEntryPath(filePath), sha1, size, url, null, null));
            }
        }

        return new ParsedManifest(name, gameVersion, loader, loaderVersion,
                "lsl3", files, author, zipPrefix, List.of());
    }

    /** 解析 MultiMC 格式清单（mmc-pack.json + instance.cfg） */
    private ParsedManifest parseMultiMCManifest(ZipFile zf, ZipEntry entry, String zipPrefix) throws IOException {
        String json;
        try (InputStream in = zf.getInputStream(entry)) {
            json = new String(com.pmcl.core.util.SafeZipExtractor.readLimited(in, MAX_MANIFEST_BYTES),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();

        String gameVersion = "";
        String loader = "";
        String loaderVersion = "";
        List<String[]> extraLoaders = new ArrayList<>();

        if (root.has("components") && root.get("components").isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray("components")) {
                JsonObject c = e.getAsJsonObject();
                String uid = safeStr(c, "uid", "");
                String ver = safeStr(c, "version", "");
                if ("net.minecraft".equals(uid)) {
                    gameVersion = ver;
                } else if ("net.fabricmc.fabric-loader".equals(uid)) {
                    loader = "fabric";
                    loaderVersion = ver;
                } else if ("net.minecraftforge".equals(uid)) {
                    loader = "forge";
                    loaderVersion = ver;
                } else if ("org.quiltmc.quilt-loader".equals(uid)) {
                    loader = "quilt";
                    loaderVersion = ver;
                } else if ("net.neoforged".equals(uid) || "net.neoforged.neoforge".equals(uid)) {
                    loader = "neoforge";
                    loaderVersion = ver;
                } else if (uid.toLowerCase(java.util.Locale.ROOT).contains("optifine")) {
                    extraLoaders.add(new String[]{"optifine", encodeOptiFineVersion(ver, gameVersion)});
                } else if (uid.toLowerCase(java.util.Locale.ROOT).contains("liteloader")) {
                    extraLoaders.add(new String[]{"liteloader", ver});
                }
            }
        }

        String name = "MultiMC 整合包";
        ZipEntry cfgEntry = zf.getEntry((zipPrefix != null ? zipPrefix : "") + "instance.cfg");
        if (cfgEntry != null) {
            try (InputStream in = zf.getInputStream(cfgEntry)) {
                String cfg = new String(com.pmcl.core.util.SafeZipExtractor.readLimited(in, MAX_MANIFEST_BYTES),
                        java.nio.charset.StandardCharsets.UTF_8);
                for (String line : cfg.split("\\R")) {
                    if (line.startsWith("name=")) {
                        String v = line.substring(5).trim();
                        if (!v.isEmpty()) name = v;
                        break;
                    }
                }
            }
        }

        List<ModpackFile> files = new ArrayList<>();

        return new ParsedManifest(name, gameVersion, loader, loaderVersion,
                "multimc", files, "MultiMC", zipPrefix, extraLoaders);
    }

    /**
     * 解析纯 zip/服务器包（无 manifest，直接扫描 mods/ 目录）。
     * <p>
     * P0-1: mods/*.jar 已存在于 zip 内，没有下载 URL，files 必须留空，
     * 由 extractOverrides 无前缀解压。
     * <p>
     * P1: 服务器包无 manifest，游戏版本只能从 mod 文件名启发式推断；
     * 推断不出时返回空串，由 doImport 显式拦截并给出可读错误。
     */
    private ParsedManifest parseServerPackManifest(ZipFile zf, String zipPrefix) throws IOException {
        String gameVersion = "";
        String loader = "";
        String prefix = zipPrefix != null ? zipPrefix : "";

        java.util.Enumeration<? extends ZipEntry> entries = zf.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            String name = e.getName().replace('\\', '/');
            if (e.isDirectory()) continue;
            String rel = name.startsWith(prefix) ? name.substring(prefix.length()) : name;
            String relLower = rel.toLowerCase(java.util.Locale.ROOT);

            if (gameVersion.isEmpty() && relLower.startsWith("mods/") && relLower.endsWith(".jar")) {
                java.util.regex.Matcher m = MC_VERSION_IN_NAME.matcher(relLower);
                if (m.find()) gameVersion = m.group(1);
            }
            if (loader.isEmpty()) {
                if (relLower.contains("fabric-loader") || relLower.equals("fabric-server-launch.jar")) {
                    loader = "fabric";
                } else if (relLower.contains("neoforge")) {
                    loader = "neoforge";
                } else if (relLower.contains("forge-") && relLower.endsWith(".jar")) {
                    loader = "forge";
                } else if (relLower.contains("quilt-loader")) {
                    loader = "quilt";
                }
            }
        }

        return new ParsedManifest("服务器包", gameVersion, loader, "",
                "serverpack", new ArrayList<>(), "Server", prefix, List.of());
    }

    /** 从文件名中提取 Minecraft 版本，如 "...+mc1.20.1.jar" / "...-1.20.1-..." */
    private static final java.util.regex.Pattern MC_VERSION_IN_NAME =
            java.util.regex.Pattern.compile("(?:mc|minecraft)?[-_+]?(1\\.\\d{1,2}(?:\\.\\d{1,2})?)");

    private static final long MAX_MANIFEST_BYTES = 8L * 1024 * 1024;

    private ParsedManifest parseModrinthManifest(ZipFile zf, ZipEntry entry, String zipPrefix) throws IOException {
        String json;
        try (InputStream in = zf.getInputStream(entry)) {
            json = new String(com.pmcl.core.util.SafeZipExtractor.readLimited(in, MAX_MANIFEST_BYTES),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();

        String name = safeStr(root, "name", "未命名整合包");
        String versionId = safeStr(root, "versionId", "");

        JsonObject deps = root.has("dependencies") && !root.get("dependencies").isJsonNull()
                ? root.getAsJsonObject("dependencies") : new JsonObject();

        String gameVersion = safeStr(deps, "minecraft", "");
        String loader = null;
        String loaderVersion = null;

        if (deps.has("fabric-loader") && !deps.get("fabric-loader").isJsonNull()) {
            loader = "fabric";
            loaderVersion = deps.get("fabric-loader").getAsString();
        } else if (deps.has("quilt-loader") && !deps.get("quilt-loader").isJsonNull()) {
            loader = "quilt";
            loaderVersion = deps.get("quilt-loader").getAsString();
        } else if (deps.has("forge") && !deps.get("forge").isJsonNull()) {
            loader = "forge";
            loaderVersion = deps.get("forge").getAsString();
        } else if (deps.has("neoforge") && !deps.get("neoforge").isJsonNull()) {
            loader = "neoforge";
            loaderVersion = deps.get("neoforge").getAsString();
        }

        List<ModpackFile> files = new ArrayList<>();
        if (root.has("files") && root.get("files").isJsonArray()) {
            for (var e : root.getAsJsonArray("files")) {
                if (!e.isJsonObject()) continue;
                JsonObject f = e.getAsJsonObject();
                String path = normalizeEntryPath(safeStr(f, "path", ""));
                if (path.isEmpty()) continue;

                String clientEnv = "required";
                if (f.has("env") && f.get("env").isJsonObject()) {
                    clientEnv = safeStr(f.getAsJsonObject("env"), "client", "required");
                    if ("unsupported".equalsIgnoreCase(clientEnv)) {
                        continue;
                    }
                }

                String hash = "";
                String sha512 = "";
                if (f.has("hashes") && f.get("hashes").isJsonObject()) {
                    JsonObject h = f.getAsJsonObject("hashes");
                    hash = safeStr(h, "sha1", "");
                    sha512 = safeStr(h, "sha512", "");
                }
                long size = f.has("size") && !f.get("size").isJsonNull()
                        ? f.get("size").getAsLong() : 0;

                // P1: downloads 是镜像数组，全部保留用于逐个回退，
                // 而不是只取 [0] 后一失败即整体失败。
                List<String> mirrors = new ArrayList<>();
                if (f.has("downloads") && f.get("downloads").isJsonArray()) {
                    for (JsonElement d : f.getAsJsonArray("downloads")) {
                        if (d.isJsonNull()) continue;
                        String u = d.getAsString();
                        if (u != null && !u.isEmpty()) mirrors.add(u);
                    }
                }
                String downloadUrl = mirrors.isEmpty() ? "" : mirrors.get(0);
                files.add(new ModpackFile(path, hash, size, downloadUrl, null, null, mirrors,
                        !"optional".equalsIgnoreCase(clientEnv), sha512));
            }
        }

        return new ParsedManifest(name, gameVersion, loader, loaderVersion,
                "modrinth", files, null, zipPrefix, List.of());
    }

    private ParsedManifest parseCurseForgeManifest(ZipFile zf, ZipEntry entry, String zipPrefix) throws IOException {
        String json;
        try (InputStream in = zf.getInputStream(entry)) {
            json = new String(com.pmcl.core.util.SafeZipExtractor.readLimited(in, MAX_MANIFEST_BYTES),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();

        String name = safeStr(root, "name", "未命名整合包");
        String author = safeStr(root, "author", "");

        JsonObject minecraft = root.has("minecraft") && !root.get("minecraft").isJsonNull()
                ? root.getAsJsonObject("minecraft") : new JsonObject();

        String gameVersion = safeStr(minecraft, "version", "");

        String loader = null;
        String loaderVersion = null;
        if (minecraft.has("modLoaders") && minecraft.get("modLoaders").isJsonArray()) {
            JsonObject chosen = null;
            JsonObject first = null;
            for (var ml : minecraft.getAsJsonArray("modLoaders")) {
                if (!ml.isJsonObject()) continue;
                JsonObject mlObj = ml.getAsJsonObject();
                if (first == null) first = mlObj;
                if (mlObj.has("primary") && !mlObj.get("primary").isJsonNull()
                        && mlObj.get("primary").getAsBoolean()) {
                    chosen = mlObj;
                    break;
                }
            }
            if (chosen == null) chosen = first;
            if (chosen != null) {
                String[] lv = splitModLoaderId(safeStr(chosen, "id", ""));
                loader = lv[0].isEmpty() ? null : lv[0];
                loaderVersion = lv[1];
                if (loaderVersion == null || loaderVersion.isEmpty()) {
                    loaderVersion = safeStr(chosen, "version", "");
                }
            }
        }

        List<ModpackFile> files = new ArrayList<>();
        if (root.has("files") && root.get("files").isJsonArray()) {
            for (var f : root.getAsJsonArray("files")) {
                if (!f.isJsonObject()) continue;
                JsonObject fObj = f.getAsJsonObject();
                String projectId = fObj.has("projectID") && !fObj.get("projectID").isJsonNull()
                        ? fObj.get("projectID").getAsString() : "";
                String fileId = fObj.has("fileID") && !fObj.get("fileID").isJsonNull()
                        ? fObj.get("fileID").getAsString() : "";
                if (projectId.isEmpty() || fileId.isEmpty()) continue;

                // P1: CF manifest 的 required 字段标记可选 mod，
                // 可选项下载失败不应导致整个整合包导入失败。
                boolean required = true;
                if (fObj.has("required") && !fObj.get("required").isJsonNull()) {
                    try {
                        required = fObj.get("required").getAsBoolean();
                    } catch (Exception ignored) {
                    }
                }

                // CurseForge manifest 不含下载 URL 与真实文件名，
                // 二者都在安装阶段由 resolveCurseForgeFile() 通过 API 补全。
                // path 此处仅为占位，真实文件名解析成功后会被替换。
                files.add(new ModpackFile(
                        "mods/" + projectId + "_" + fileId + ".jar",
                        "", 0, "", projectId, fileId, null, required));
            }
        }

        return new ParsedManifest(name, gameVersion, loader, loaderVersion,
                "curseforge", files, author, zipPrefix, List.of());
    }

    /**
     * 解析 FTB 整合包清单（modpack.json）。
     * <p>
     * FTB 格式有两种常见变体：
     * <ul>
     *   <li>扁平结构：顶层字段 minecraftVersion / modLoader / modLoaderVersion</li>
     *   <li>嵌套结构：minecraft.version / minecraft.modLoaders[].id（与 CF 类似）</li>
     * </ul>
     * 内容目录前缀为 {@code minecraft/}（而非 overrides/），但也可能使用 overrides/。
     * FTB 包通常将 mods 直接打包在 minecraft/mods/ 中，无需通过 API 下载。
     */
    private ParsedManifest parseFtbManifest(ZipFile zf, ZipEntry entry, String zipPrefix) throws IOException {
        String json;
        try (InputStream in = zf.getInputStream(entry)) {
            json = new String(com.pmcl.core.util.SafeZipExtractor.readLimited(in, MAX_MANIFEST_BYTES),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();

        String name = safeStr(root, "name", "未命名整合包");
        String author = safeStr(root, "author", "");
        String gameVersion;
        String loader = null;
        String loaderVersion = null;

        // 变体1：嵌套 minecraft 对象（与 CF 类似）
        if (root.has("minecraft") && root.get("minecraft").isJsonObject()) {
            JsonObject mc = root.getAsJsonObject("minecraft");
            gameVersion = safeStr(mc, "version", "");
            if (mc.has("modLoaders") && mc.get("modLoaders").isJsonArray()) {
                JsonObject chosen = null;
                JsonObject first = null;
                for (var ml : mc.getAsJsonArray("modLoaders")) {
                    if (!ml.isJsonObject()) continue;
                    JsonObject mlObj = ml.getAsJsonObject();
                    if (first == null) first = mlObj;
                    if (mlObj.has("primary") && !mlObj.get("primary").isJsonNull()
                            && mlObj.get("primary").getAsBoolean()) {
                        chosen = mlObj;
                        break;
                    }
                }
                if (chosen == null) chosen = first;
                if (chosen != null) {
                    String[] lv = splitModLoaderId(safeStr(chosen, "id", ""));
                    loader = lv[0].isEmpty() ? null : lv[0];
                    loaderVersion = lv[1];
                    if (loaderVersion == null || loaderVersion.isEmpty()) {
                        loaderVersion = safeStr(chosen, "version",
                                safeStr(chosen, "modLoaderVersion", ""));
                    }
                }
            }
        } else {
            // 变体2：扁平字段
            gameVersion = safeStr(root, "minecraftVersion", safeStr(root, "version", ""));
            String ml = safeStr(root, "modLoader", safeStr(root, "loader", ""));
            String mlv = safeStr(root, "modLoaderVersion", safeStr(root, "loaderVersion", ""));
            if (!ml.isEmpty()) {
                loader = normalizeLoaderId(ml);
                loaderVersion = mlv;
            }
        }

        // FTB 包通常将 mods 直接打包在 minecraft/mods/ 中，files 数组为空
        // mods 通过 extractOverrides 从 minecraft/mods/ 解压到实例目录
        List<ModpackFile> files = new ArrayList<>();

        return new ParsedManifest(name, gameVersion, loader, loaderVersion,
                "ftb", files, author, zipPrefix, List.of());
    }

    private void extractOverrides(Path file, Path instanceDir, ParsedManifest manifest) throws IOException {
        String format = manifest.format;
        String zipPrefix = manifest.zipPrefix != null ? manifest.zipPrefix : "";
        List<String> formatPrefixes;
        if (format.equals("ftb")) {
            formatPrefixes = List.of("minecraft/", "overrides/", "client-overrides/");
        } else if (format.equals("multimc")) {
            formatPrefixes = List.of(".minecraft/", "minecraft/");
        } else if (format.equals("lsl3")) {
            formatPrefixes = List.of("files/");
        } else if (format.equals("serverpack")) {
            formatPrefixes = List.of("");
        } else {
            formatPrefixes = List.of("overrides/", "client-overrides/");
        }
        List<String> prefixes = new ArrayList<>();
        for (String fp : formatPrefixes) {
            prefixes.add(zipPrefix + fp);
        }

        final long MAX_TOTAL = com.pmcl.core.util.SafeZipExtractor.DEFAULT_MAX_TOTAL_SIZE;
        final long MAX_ENTRY = com.pmcl.core.util.SafeZipExtractor.DEFAULT_MAX_ENTRY_SIZE;
        final int MAX_ENTRIES = com.pmcl.core.util.SafeZipExtractor.DEFAULT_MAX_ENTRIES;
        final int MAX_RATIO = com.pmcl.core.util.SafeZipExtractor.DEFAULT_MAX_RATIO;

        try (ZipFile zf = openZipFile(file)) {
            int entryCount = 0;
            var scan = zf.entries();
            while (scan.hasMoreElements()) {
                scan.nextElement();
                if (++entryCount > MAX_ENTRIES) {
                    throw new IOException("ZipBomb detected: entry count exceeds limit " + MAX_ENTRIES);
                }
            }

            // 按前缀顺序收集；后者覆盖同名相对路径（client-overrides 覆盖 overrides）
            java.util.LinkedHashMap<String, ZipEntry> planned = new java.util.LinkedHashMap<>();
            for (String prefix : prefixes) {
                var entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (entry.isDirectory()) continue;
                    String name = entry.getName().replace('\\', '/');
                    if (!name.startsWith(prefix)) continue;
                    String relative = name.substring(prefix.length());
                    if (relative.isEmpty()) continue;
                    if ("serverpack".equals(format) && !isClientRelevantServerPackEntry(relative)) {
                        continue;
                    }
                    if (relative.contains("..") || relative.startsWith("/") || relative.startsWith("\\")
                            || relative.matches("^[A-Za-z]:[\\\\/].*")) {
                        throw new IOException("ZipSlip: overrides 包含非法路径条目: " + name);
                    }
                    planned.put(relative, entry);
                }
            }

            Path instanceDirAbs = instanceDir.toAbsolutePath().normalize();
            long totalSize = 0;
            for (var e : planned.entrySet()) {
                String relative = e.getKey();
                ZipEntry entry = e.getValue();
                Path target = instanceDirAbs.resolve(relative).normalize();
                if (!target.startsWith(instanceDirAbs)) {
                    throw new IOException("ZipSlip: overrides 路径越界: " + entry.getName());
                }
                Files.createDirectories(target.getParent());
                long compressed = entry.getCompressedSize();
                try (InputStream in = zf.getInputStream(entry)) {
                    long entrySize = com.pmcl.core.util.SafeZipExtractor.copyLimited(in, target, MAX_ENTRY);
                    totalSize += entrySize;
                    if (totalSize > MAX_TOTAL) {
                        throw new IOException("ZipBomb detected: total extracted size exceeds "
                                + MAX_TOTAL + " bytes");
                    }
                    if (compressed > 0 && entrySize > compressed * (long) MAX_RATIO) {
                        try { Files.deleteIfExists(target); } catch (IOException ignored) {}
                        throw new IOException("ZipBomb detected: compression ratio exceeds "
                                + MAX_RATIO + ":1 for " + entry.getName());
                    }
                }
            }
        }
    }

    /**
     * 判断服务器包中的某个条目是否对客户端有意义。
     * 服务器包没有 overrides 前缀，若不过滤会把 server.jar、eula.txt、
     * start.sh、world/ 等纯服务端产物一并释放进客户端实例目录。
     */
    private boolean isClientRelevantServerPackEntry(String relative) {
        String lower = relative.toLowerCase(java.util.Locale.ROOT);
        // 允许的客户端内容目录
        for (String dir : new String[]{"mods/", "config/", "resourcepacks/",
                "shaderpacks/", "kubejs/", "scripts/", "defaultconfigs/",
                "patchouli_books/", "schematics/"}) {
            if (lower.startsWith(dir)) return true;
        }
        // 明确排除的服务端专属文件
        for (String bad : new String[]{"eula.txt", "server.properties", "server-icon.png",
                "ops.json", "whitelist.json", "banned-ips.json", "banned-players.json",
                "usercache.json", "permissions.json"}) {
            if (lower.equals(bad)) return false;
        }
        // 排除服务端启动脚本与 jar、世界存档
        if (lower.endsWith(".bat") || lower.endsWith(".sh") || lower.endsWith(".cmd")) return false;
        if (!lower.contains("/") && lower.endsWith(".jar")) return false;
        if (lower.startsWith("world/") || lower.startsWith("logs/")
                || lower.startsWith("crash-reports/") || lower.startsWith("libraries/")) {
            return false;
        }
        // 其余根目录零散文件（README、licence 等）一律不释放
        return lower.contains("/");
    }

    private void saveInstanceInfo(Path instanceDir, String instanceId, ParsedManifest manifest,
                                  String preserveName, InstanceInfo.Type preserveType) throws IOException {
        String baseVersionId = manifest.resolvedVersionId != null && !manifest.resolvedVersionId.isBlank()
                ? manifest.resolvedVersionId
                : InstanceInfo.resolveInstalledBaseVersionId(
                config.getVersionsDir(), manifest.gameVersion,
                manifest.loader, manifest.loaderVersion);

        JsonObject info = new JsonObject();
        info.addProperty("name", manifest.name);
        info.addProperty("gameVersion", manifest.gameVersion);
        info.addProperty("loader", manifest.loader != null ? manifest.loader : "");
        info.addProperty("loaderVersion", manifest.loaderVersion != null ? manifest.loaderVersion : "");
        info.addProperty("baseVersionId", baseVersionId);
        info.addProperty("format", manifest.format);
        if (manifest.author != null) {
            info.addProperty("author", manifest.author);
        }
        info.addProperty("installedAt", System.currentTimeMillis());

        com.pmcl.core.util.FileUtils.atomicWriteString(instanceDir.resolve("modpack.json"), info.toString());

        String instanceName = preserveName != null && !preserveName.isBlank()
                ? preserveName : manifest.name;
        InstanceInfo.Type instanceType = preserveType != null
                ? preserveType : InstanceInfo.Type.MODPACK;
        InstanceInfo inst = new InstanceInfo(instanceId, instanceName, baseVersionId, instanceType);
        inst.setLoader(manifest.loader != null ? manifest.loader : "");
        inst.setLoaderVersion(manifest.loaderVersion != null ? manifest.loaderVersion : "");
        if (manifest.author != null) inst.setDescription(manifest.author);
        if (preserveName != null && instanceManager != null) {
            for (InstanceInfo previous : instanceManager.listInstances()) {
                if (!instanceId.equals(previous.getInstanceId())) continue;
                inst.setBoundAccountUuid(previous.getBoundAccountUuid());
                inst.setLastPlayedAt(previous.getLastPlayedAt());
                inst.setTotalPlayTimeSeconds(previous.getTotalPlayTimeSeconds());
                inst.setIconPath(previous.getIconPath());
                if (manifest.author == null) inst.setDescription(previous.getDescription());
                break;
            }
        }
        inst.setInstanceDir(instanceDir);
        if (instanceManager != null) {
            instanceManager.saveInstanceInfo(inst);
        } else {
            com.pmcl.core.util.FileUtils.atomicWriteString(instanceDir.resolve("instance.json"), inst.toJson());
        }

        JsonObject source = info.deepCopy();
        JsonArray filesArr = new JsonArray();
        for (ModpackFile mf : manifest.files) {
            JsonObject fo = new JsonObject();
            CfResolved resolved = (mf.fileId != null && !mf.fileId.isEmpty())
                    ? cfFileCache.get(mf.fileId) : null;
            String path = mf.path != null ? mf.path : "";
            if (resolved != null && !resolved.fileName.isEmpty()
                    && (path.isBlank() || path.contains(mf.projectId + "_" + mf.fileId))) {
                String safeName = resolved.fileName.replace("\\", "").replace("/", "");
                if (!safeName.isBlank() && !safeName.contains("..")) {
                    path = "mods/" + safeName;
                }
            }
            String hash = (mf.hash != null && !mf.hash.isBlank())
                    ? mf.hash
                    : (resolved != null ? resolved.sha1 : "");
            String sha512 = (mf.sha512 != null && !mf.sha512.isBlank())
                    ? mf.sha512
                    : (resolved != null ? resolved.sha512 : "");
            fo.addProperty("path", path);
            fo.addProperty("hash", hash != null ? hash : "");
            fo.addProperty("sha512", sha512 != null ? sha512 : "");
            fo.addProperty("size", mf.size);
            fo.addProperty("downloadUrl", mf.downloadUrl != null ? mf.downloadUrl : "");
            if (mf.projectId != null) fo.addProperty("projectId", mf.projectId);
            if (mf.fileId != null) fo.addProperty("fileId", mf.fileId);
            filesArr.add(fo);
        }
        source.add("files", filesArr);
        com.pmcl.core.util.FileUtils.atomicWriteString(instanceDir.resolve("source.json"), source.toString());
    }

    /**
     * 26.2 的 Fabric / Forge / NeoForge 整合包跑在 Forbric 上。
     * Forbric 同时加载这三类模组，再单独装一个 Fabric 或 Forge 会把实例指到另一套版本。
     */
    static boolean modpackUsesForbric(String gameVersion, String loader) {
        if (gameVersion == null || !com.pmcl.core.modloader.ForbricInstaller.MINECRAFT.equals(gameVersion.trim())) {
            return false;
        }
        String id = normalizeLoaderId(loader);
        return "fabric".equals(id) || "forge".equals(id) || "neoforge".equals(id) || "forbric".equals(id);
    }

    private void installDeclaredLoaders(ParsedManifest manifest, Consumer<InstallProgress> progress)
            throws Exception {
        if (modpackUsesForbric(manifest.gameVersion, manifest.loader)) {
            bindForbric(manifest, progress);
            return;
        }
        String loader = normalizeLoaderId(manifest.loader);
        if (loader != null && !loader.isEmpty()) {
            if (manifest.loaderVersion == null || manifest.loaderVersion.isBlank()) {
                throw new IOException("整合包声明了加载器 " + loader + " 但未给出版本，无法安装");
            }
            installOneLoader(loader, manifest.loaderVersion, manifest.gameVersion, progress);
        }
        if (manifest.extraLoaders != null) {
            for (String[] extra : manifest.extraLoaders) {
                if (extra == null || extra.length < 2) continue;
                String el = normalizeLoaderId(extra[0]);
                String ev = extra[1];
                if (el == null || el.isEmpty() || ev == null || ev.isBlank()) continue;
                installOneLoader(el, ev, manifest.gameVersion, progress);
            }
        }
    }

    private void bindForbric(ParsedManifest manifest, Consumer<InstallProgress> progress) throws Exception {
        String id = com.pmcl.core.modloader.ForbricInstaller.versionId(
                com.pmcl.core.modloader.ForbricInstaller.MINECRAFT);
        String installed = com.pmcl.core.modloader.ForbricInstaller.installedVersion(config.getVersionsDir());
        if (installed == null) {
            String release = newestForbricRelease();
            installOneLoader("forbric", release, com.pmcl.core.modloader.ForbricInstaller.MINECRAFT, progress);
            installed = com.pmcl.core.modloader.ForbricInstaller.installedVersion(config.getVersionsDir());
            if (installed == null || installed.isBlank()) installed = release;
        } else if (progress != null) {
            String label = installed.isBlank() ? id : installed;
            progress.accept(new InstallProgress(
                    InstallProgress.Stage.DOWNLOAD_LIBRARIES, 0, 0,
                    "使用已安装的 Forbric " + label));
        }
        manifest.loader = "forbric";
        if (installed != null && !installed.isBlank()) manifest.loaderVersion = installed;
        manifest.resolvedVersionId = id;
    }

    private String newestForbricRelease() throws Exception {
        java.util.List<com.pmcl.core.modloader.ModLoaderVersion> versions = modLoaderManager
                .get(ModLoader.FORBRIC)
                .listVersions(com.pmcl.core.modloader.ForbricInstaller.MINECRAFT)
                .join();
        com.pmcl.core.modloader.ModLoaderVersion pick = null;
        for (com.pmcl.core.modloader.ModLoaderVersion version : versions) {
            if (version.isStable()) {
                pick = version;
                break;
            }
        }
        if (pick == null && !versions.isEmpty()) pick = versions.get(0);
        if (pick == null || pick.getLoaderVersion() == null || pick.getLoaderVersion().isBlank()) {
            throw new IOException("找不到可用的 Forbric 版本，无法安装这个整合包");
        }
        return pick.getLoaderVersion();
    }

    private void installOneLoader(String loader, String loaderVersion, String gameVersion,
                                  Consumer<InstallProgress> progress) throws Exception {
        ModLoader ml = parseLoader(loader);
        if (ml == null || !modLoaderManager.supports(ml)) {
            throw new IOException("不支持的模组加载器: " + loader);
        }
        if (progress != null) progress.accept(new InstallProgress(
                InstallProgress.Stage.DOWNLOAD_LIBRARIES, 0, 0,
                "正在安装 " + loader + " " + loaderVersion + "..."));
        try {
            modLoaderManager.get(ml).install(gameVersion, loaderVersion, p -> {
                if (progress != null) progress.accept(p);
            }).join();
        } catch (java.util.concurrent.CompletionException ce) {
            Throwable c = ce.getCause() != null ? ce.getCause() : ce;
            if (c instanceof Exception) throw (Exception) c;
            throw new IOException("安装加载器失败: " + loader + " " + loaderVersion, c);
        }
    }

    private static String normalizeLoaderId(String loader) {
        if (loader == null) return null;
        String s = loader.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty()) return "";
        if (s.contains("ecxp")) return "ecxp-forbric";
        if (s.contains("forbric")) return "forbric";
        if (s.contains("neoforge")) return "neoforge";
        if (s.contains("fabric")) return "fabric";
        if (s.contains("quilt")) return "quilt";
        if (s.contains("optifine")) return "optifine";
        if (s.contains("liteloader")) return "liteloader";
        if (s.contains("forge")) return "forge";
        return s.replace(' ', '_');
    }

    /** 解析 "fabric-0.15.7" / "Fabric Loader" 为 [loaderId, version]。 */
    private static String[] splitModLoaderId(String id) {
        if (id == null || id.isBlank()) return new String[]{"", ""};
        String s = id.trim();
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        String[][] prefixes = {
                {"ecxp-forbric-", "ecxp-forbric"},
                {"forbric-", "forbric"},
                {"neoforge-", "neoforge"},
                {"fabric-", "fabric"},
                {"quilt-", "quilt"},
                {"forge-", "forge"},
                {"optifine-", "optifine"},
                {"liteloader-", "liteloader"}
        };
        for (String[] p : prefixes) {
            if (lower.startsWith(p[0])) {
                return new String[]{p[1], s.substring(p[0].length())};
            }
        }
        return new String[]{normalizeLoaderId(s), ""};
    }

    private static String encodeOptiFineVersion(String raw, String gameVersion) {
        if (raw == null) return "";
        if (raw.contains("|")) return raw;
        String s = raw.trim();
        if (gameVersion != null && !gameVersion.isEmpty() && s.startsWith(gameVersion + "_")) {
            s = s.substring(gameVersion.length() + 1);
        }
        int last = s.lastIndexOf('_');
        if (last > 0) return s.substring(0, last) + "|" + s.substring(last + 1);
        return raw;
    }

    private ModLoader parseLoader(String loader) {
        String id = normalizeLoaderId(loader);
        if (id == null) return null;
        return switch (id) {
            case "fabric" -> ModLoader.FABRIC;
            case "forge" -> ModLoader.FORGE;
            case "quilt" -> ModLoader.QUILT;
            case "neoforge" -> ModLoader.NEOFORGE;
            case "forbric" -> ModLoader.FORBRIC;
            case "ecxp-forbric" -> ModLoader.ECXP_FORBRIC;
            case "optifine" -> ModLoader.OPTIFINE;
            case "liteloader" -> ModLoader.LITELOADER;
            default -> null;
        };
    }

    private String sanitizeName(String name) {
        if (name == null) return "unnamed";
        // M91: 仅过滤文件系统非法字符（Windows/Linux/macOS 通用），
        // 保留中文/日文/韩文等 Unicode 字符，避免整合包名 "我的整合包" 变成 "_"。
        // 同时过滤控制字符、路径分隔符、通配符等。
        // 空白字符替换为下划线（整合包名通常不含空格更友好）。
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>'
                    || c == '|' || c < 0x20) {
                sb.append('_');
            } else if (c == ' ' || c == '\t') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String result = sb.toString();
        // 去除尾部点和空格（Windows 不允许文件名以 . 结尾）
        while (result.endsWith(".") || result.endsWith(" ")) {
            result = result.substring(0, result.length() - 1);
        }
        if (result.isEmpty()) return "unnamed";

        // P1: Windows 保留设备名（CON/PRN/AUX/NUL/COM1-9/LPT1-9），
        // 即使带扩展名也不允许创建，会导致 createDirectories 直接失败。
        String base = result;
        int dot = base.indexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        if (WINDOWS_RESERVED_NAMES.contains(base.toUpperCase(java.util.Locale.ROOT))) {
            result = "_" + result;
        }

        // 限制长度，避免超出文件系统上限（多数 FS 单段上限 255 字节）
        if (result.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 120) {
            StringBuilder trimmed = new StringBuilder();
            int bytes = 0;
            for (int i = 0; i < result.length(); i++) {
                char c = result.charAt(i);
                int cb = String.valueOf(c).getBytes(
                        java.nio.charset.StandardCharsets.UTF_8).length;
                if (bytes + cb > 120) break;
                trimmed.append(c);
                bytes += cb;
            }
            result = trimmed.toString();
            if (result.isEmpty()) return "unnamed";
        }
        return result;
    }

    private static final java.util.Set<String> WINDOWS_RESERVED_NAMES = java.util.Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /**
     * P0-3: 递归删除导入失败留下的半成品实例目录。
     * 清理本身失败不应掩盖原始异常，因此全程静默。
     */
    private void deleteRecursivelyQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException e) {
            System.err.println("[ModpackManager] 清理失败的实例目录未完成: " + dir
                    + " - " + e.getMessage());
        }
    }

    /**
     * 归一化 manifest 中声明的目标路径：统一分隔符、剥离前导 "./" 与 "/"，
     * 并拒绝任何含 ".." 或盘符的越权路径（返回值仍需由调用方做 startsWith 校验）。
     */
    private String normalizeEntryPath(String raw) {
        if (raw == null) return "";
        String p = raw.replace('\\', '/').trim();
        while (p.startsWith("./")) p = p.substring(2);
        while (p.startsWith("/")) p = p.substring(1);
        return p;
    }

    private String safeStr(JsonObject obj, String key, String def) {
        if (obj.has(key) && !obj.get(key).isJsonNull()) {
            try {
                return obj.get(key).getAsString();
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    /** 内部解析结果容器 */
    private static final class ParsedManifest {
        final String name;
        final String gameVersion;
        String loader;
        String loaderVersion;
        /** 26.2 整合包固定启动已安装的 Forbric 版本，不再按 Fabric 版本号去猜。 */
        String resolvedVersionId;
        final String format;
        final List<ModpackFile> files;
        final String author;

        final String zipPrefix;
        final List<String[]> extraLoaders;

        ParsedManifest(String name, String gameVersion, String loader,
                       String loaderVersion, String format,
                       List<ModpackFile> files, String author) {
            this(name, gameVersion, loader, loaderVersion, format, files, author, "", List.of());
        }

        ParsedManifest(String name, String gameVersion, String loader,
                       String loaderVersion, String format,
                       List<ModpackFile> files, String author,
                       String zipPrefix, List<String[]> extraLoaders) {
            this.name = name;
            this.gameVersion = gameVersion;
            this.loader = loader;
            this.loaderVersion = loaderVersion;
            this.format = format;
            this.files = files;
            this.author = author;
            this.zipPrefix = zipPrefix != null ? zipPrefix : "";
            this.extraLoaders = extraLoaders != null ? extraLoaders : List.of();
        }
    }
}


