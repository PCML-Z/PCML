package com.pmcl.core.instance;

import com.pmcl.core.LauncherConfig;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * 独立实例管理器。
 * <p>
 * 统一管理 {@code ~/.pmcl/instances/<instanceId>/} 目录下的所有实例，包括：
 * <ul>
 *   <li>用户手动创建的自定义实例（Type.CUSTOM）</li>
 *   <li>从整合包导入的实例（Type.MODPACK，向后兼容 modpack.json）</li>
 * </ul>
 * <p>
 * 每个实例目录包含：
 * <ul>
 *   <li>{@code instance.json} — 实例元数据标记文件（新格式）</li>
 *   <li>{@code modpack.json} — 旧格式整合包标记（向后兼容读取）</li>
 *   <li>{@code mods/ saves/ config/ resourcepacks/ shaderpacks/ screenshots/ logs/}</li>
 * </ul>
 */
public final class InstanceManager {

    private static final String INSTANCE_MARKER = "instance.json";
    private static final String LEGACY_MODPACK_MARKER = "modpack.json";
    private static final String[] SUBDIRS = {
        "mods", "saves", "config", "resourcepacks", "shaderpacks", "screenshots", "logs"
    };

    private final LauncherConfig config;

    public InstanceManager(LauncherConfig config) {
        this.config = config;
    }

    /** 导入中的整合包目录名是随机 UUID，不是 Minecraft 版本 id。 */
    public static boolean isGeneratedInstanceId(String name) {
        if (name == null) return false;
        return name.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    }

    /** 实例根目录 {@code ~/.pmcl/instances/} */
    public Path getInstancesDir() {
        return config.getWorkDir().resolve("instances");
    }

    /** 新实例目录（按 ID 直接解析，不扫描）。 */
    public Path getInstanceDir(String instanceId) {
        return resolveSafeInstanceDir(instanceId);
    }

    /**
     * 已存在实例的目录：先 {@code instances/<id>}，再按 instanceId 扫描
     * （旧整合包用包名作目录，UUID 只在 metadata 里）。
     */
    public Path locateExistingInstanceDir(String instanceId) {
        Path direct = resolveSafeInstanceDir(instanceId);
        if (Files.isDirectory(direct)) return direct;
        for (InstanceInfo info : listInstances()) {
            if (instanceId.equals(info.getInstanceId()) && info.getInstanceDir() != null
                    && Files.isDirectory(info.getInstanceDir())) {
                return info.getInstanceDir();
            }
        }
        return direct;
    }

    /**
     * 校验并解析实例目录：仅允许单层安全 ID，拒绝 {@code ..} / 分隔符 / 越界。
     */
    public Path resolveSafeInstanceDir(String instanceId) {
        requireSafeInstanceId(instanceId);
        Path base = getInstancesDir().toAbsolutePath().normalize();
        Path dir = base.resolve(instanceId).normalize();
        if (!dir.startsWith(base)) {
            throw new IllegalArgumentException("instance path escapes instances dir: " + instanceId);
        }
        return dir;
    }

    /** @throws IllegalArgumentException 若 instanceId 非法 */
    public static void requireSafeInstanceId(String instanceId) {
        if (instanceId == null || instanceId.isBlank()) {
            throw new IllegalArgumentException("instanceId is blank");
        }
        if (instanceId.contains("..") || instanceId.contains("/") || instanceId.contains("\\")
                || instanceId.indexOf('\0') >= 0
                || !instanceId.matches("[A-Za-z0-9._\\-]{1,128}")) {
            throw new IllegalArgumentException("illegal instanceId: " + instanceId);
        }
    }

    /**
     * 列出所有实例（扫描 instances/ 目录，读取标记文件）。
     * 同时支持新格式 instance.json 和旧格式 modpack.json。
     */
    public List<InstanceInfo> listInstances() {
        Path dir = getInstancesDir();
        if (!Files.isDirectory(dir)) return Collections.emptyList();

        List<InstanceInfo> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isDirectory)
                  .sorted(Comparator.comparing(p -> getDirMtime(p), Comparator.reverseOrder()))
                  .forEach(instanceDir -> {
                      InstanceInfo info = loadInstanceInfo(instanceDir);
                      if (info != null) result.add(info);
                  });
        } catch (IOException e) {
            return Collections.emptyList();
        }
        return result;
    }

    /** 读取实例元数据（优先 instance.json，回退 modpack.json） */
    private InstanceInfo loadInstanceInfo(Path instanceDir) {
        try {
            Path newMarker = instanceDir.resolve(INSTANCE_MARKER);
            Path legacyMarker = instanceDir.resolve(LEGACY_MODPACK_MARKER);

            if (Files.exists(newMarker)) {
                try {
                    String json = Files.readString(newMarker, java.nio.charset.StandardCharsets.UTF_8);
                    return InstanceInfo.fromJson(json, instanceDir);
                } catch (Exception e) {
                    System.err.println("[InstanceManager] 实例标记无法解析，已保留原文件 "
                            + newMarker + ": " + e.getMessage());
                    com.pmcl.core.util.FileUtils.copyCorruptSibling(newMarker);
                    return fallbackWithoutOverwrite(instanceDir, legacyMarker);
                }
            }
            if (Files.exists(legacyMarker)) {
                String json = Files.readString(legacyMarker, java.nio.charset.StandardCharsets.UTF_8);
                InstanceInfo info = InstanceInfo.fromModpackJson(json, instanceDir);
                try {
                    saveInstanceInfo(info);
                } catch (IOException saveErr) {
                    System.err.println("[InstanceManager] 从 modpack.json 迁移 instance.json 失败 "
                            + instanceDir + ": " + saveErr.getMessage());
                }
                return info;
            }
            // 无标记文件但存在 mods/ 子目录（versionIsolation 创建的目录）
            if (Files.isDirectory(instanceDir.resolve("mods"))) {
                String dirName = instanceDir.getFileName().toString();
                // 整合包导入用 UUID 当目录名，mods 还在下载时不能把 UUID 写成启动版本。
                if (isGeneratedInstanceId(dirName)) return null;
                // M64: 基于目录绝对路径生成稳定 UUID（nameUUIDFromBytes），
                // 避免每次扫描生成新 UUID 导致 UI 认为新实例出现
                String stableId = InstanceInfo.stableIdFor(instanceDir);
                InstanceInfo info = new InstanceInfo(stableId,
                    dirName, dirName, InstanceInfo.Type.CUSTOM);
                info.setInstanceDir(instanceDir);
                // 持久化 instance.json，下次扫描直接读取，无需重新生成
                try {
                    saveInstanceInfo(info);
                } catch (IOException saveErr) {
                    System.err.println("[InstanceManager] 持久化 instance.json 失败 "
                            + instanceDir + ": " + saveErr.getMessage());
                }
                return info;
            }
        } catch (Exception e) {
            System.err.println("[InstanceManager] 读取实例元数据失败 "
                    + instanceDir + ": " + e.getMessage());
        }
        return null;
    }

    /**
     * instance.json 损坏时仍让实例出现在列表里，但不写回。
     * 能读 modpack.json 就用它；否则只根据目录给出一个稳定条目。
     */
    private InstanceInfo fallbackWithoutOverwrite(Path instanceDir, Path legacyMarker) {
        if (Files.exists(legacyMarker)) {
            try {
                String json = Files.readString(legacyMarker, java.nio.charset.StandardCharsets.UTF_8);
                return InstanceInfo.fromModpackJson(json, instanceDir);
            } catch (Exception e) {
                System.err.println("[InstanceManager] 旧整合包标记也无法解析 "
                        + legacyMarker + ": " + e.getMessage());
            }
        }
        if (!Files.isDirectory(instanceDir.resolve("mods"))) return null;
        String dirName = instanceDir.getFileName().toString();
        if (isGeneratedInstanceId(dirName)) return null;
        InstanceInfo info = new InstanceInfo(InstanceInfo.stableIdFor(instanceDir),
                dirName, dirName, InstanceInfo.Type.CUSTOM);
        info.setInstanceDir(instanceDir);
        return info;
    }

    /**
     * 创建新实例。
     *
     * @param name           实例显示名称
     * @param baseVersionId  基础 Minecraft 版本 ID
     * @param loader         模组加载器（可为 null）
     * @param loaderVersion  加载器版本（可为 null）
     * @return 创建的实例信息
     */
    public InstanceInfo createInstance(String name, String baseVersionId,
                                       String loader, String loaderVersion) throws IOException {
        String instanceId = UUID.randomUUID().toString();
        Path instanceDir = getInstanceDir(instanceId);
        Files.createDirectories(instanceDir);
        for (String sub : SUBDIRS) {
            Files.createDirectories(instanceDir.resolve(sub));
        }

        InstanceInfo info = new InstanceInfo(instanceId, name, baseVersionId, InstanceInfo.Type.CUSTOM);
        info.setLoader(loader);
        info.setLoaderVersion(loaderVersion);
        info.setInstanceDir(instanceDir);
        saveInstanceInfo(info);
        return info;
    }

    /**
     * 复制现有实例（克隆 mods/configs/resourcepacks，不复制 saves/logs）。
     *
     * @param sourceId 源实例 ID
     * @param newName  新实例名称
     * @return 新实例信息
     */
    public InstanceInfo copyInstance(String sourceId, String newName) throws IOException {
        Path sourceDir = locateExistingInstanceDir(sourceId);
        if (!Files.isDirectory(sourceDir)) throw new IOException("源实例不存在: " + sourceId);

        InstanceInfo source = loadInstanceInfo(sourceDir);
        if (source == null) throw new IOException("无法读取源实例元数据");

        String newId = UUID.randomUUID().toString();
        Path newDir = getInstanceDir(newId);
        Files.createDirectories(newDir);

        // 复制 mods / config / resourcepacks / shaderpacks（不复制 saves/screenshots/logs 避免占空间）
        for (String sub : new String[]{"mods", "config", "resourcepacks", "shaderpacks"}) {
            Path srcSub = sourceDir.resolve(sub);
            if (Files.isDirectory(srcSub)) {
                copyDirectory(srcSub, newDir.resolve(sub));
            } else {
                Files.createDirectories(newDir.resolve(sub));
            }
        }
        // 创建空的 saves/screenshots/logs
        for (String sub : new String[]{"saves", "screenshots", "logs"}) {
            Files.createDirectories(newDir.resolve(sub));
        }

        InstanceInfo newInfo = new InstanceInfo(newId, newName, source.getBaseVersionId(), InstanceInfo.Type.CUSTOM);
        newInfo.setLoader(source.getLoader());
        newInfo.setLoaderVersion(source.getLoaderVersion());
        newInfo.setDescription(source.getDescription());
        newInfo.setNativeClientId(source.getNativeClientId());
        newInfo.setInstanceDir(newDir);
        saveInstanceInfo(newInfo);
        return newInfo;
    }

    /** 重命名实例（仅修改 name 字段，目录名不变） */
    public void renameInstance(String instanceId, String newName) throws IOException {
        Path dir = locateExistingInstanceDir(instanceId);
        InstanceInfo info = loadInstanceInfo(dir);
        if (info == null) throw new IOException("实例不存在");
        info.setName(newName);
        saveInstanceInfo(info);
    }

    /**
     * 把已安装的社区客户端记成实例。同一个客户端只保留一份。
     *
     * @return 已有或新建的实例
     */
    public InstanceInfo createCommunityInstance(String name, String clientId, String minecraftVersion, String tag)
            throws IOException {
        if (com.pmcl.core.nativeclient.NativeClientCatalog.find(clientId) == null) {
            throw new IOException(com.pmcl.core.i18n.I18n.t("native.unknown"));
        }
        for (InstanceInfo existing : listInstances()) {
            if (clientId.equals(existing.getNativeClientId())) return existing;
        }
        String display = name == null ? "" : name.trim().replaceAll("[\\p{Cntrl}]", "");
        if (display.isEmpty()) display = clientId;
        if (display.length() > 64) display = display.substring(0, 64).trim();
        String version = minecraftVersion == null ? "" : minecraftVersion.trim();
        InstanceInfo info = createInstance(display, version, "community", tag == null || tag.isBlank() ? null : tag.trim());
        info.setNativeClientId(clientId);
        info.setDescription(display);
        saveInstanceInfo(info);
        return info;
    }

    /** 更新实例元数据 */
    public void updateInstance(InstanceInfo info) throws IOException {
        saveInstanceInfo(info);
    }

    /**
     * 设置实例图标：将用户选择的图片复制到实例目录下，并更新 iconPath。
     * 支持 png/jpg/jpeg/gif/webp 格式。
     *
     * @param instanceId  实例 ID
     * @param sourceImage 源图片文件路径
     * @return 图标在实例目录中的相对路径（如 "icon.png"），失败返回空字符串
     */
    public String setInstanceIcon(String instanceId, Path sourceImage) throws IOException {
        Path instanceDir = locateExistingInstanceDir(instanceId);
        if (!Files.isDirectory(instanceDir)) {
            throw new IOException("实例目录不存在: " + instanceId);
        }
        if (sourceImage == null || !Files.exists(sourceImage)) {
            throw new IOException("源图片不存在");
        }
        // 推断扩展名
        String fileName = sourceImage.getFileName().toString().toLowerCase();
        String ext = "png";
        if (fileName.endsWith(".jpg") || fileName.endsWith(".jpeg")) ext = "jpg";
        else if (fileName.endsWith(".gif")) ext = "gif";
        else if (fileName.endsWith(".webp")) ext = "webp";
        else if (!fileName.endsWith(".png")) ext = "png";

        // 复制到实例目录下 icon.ext
        String iconName = "icon." + ext;
        Path target = instanceDir.resolve(iconName);
        Files.copy(sourceImage, target, StandardCopyOption.REPLACE_EXISTING);

        // 更新 instance.json
        InstanceInfo info = loadInstanceInfo(instanceDir);
        if (info != null) {
            info.setIconPath(iconName);
            saveInstanceInfo(info);
        }
        return iconName;
    }

    /** 清除实例图标（删除图标文件并清空 iconPath） */
    public void clearInstanceIcon(String instanceId) throws IOException {
        Path instanceDir = locateExistingInstanceDir(instanceId);
        if (!Files.isDirectory(instanceDir)) return;
        InstanceInfo info = loadInstanceInfo(instanceDir);
        if (info == null) return;
        String iconPath = info.getIconPath();
        if (iconPath != null && !iconPath.isEmpty()) {
            Path iconFile = resolveSafeIconPath(instanceDir, iconPath);
            if (iconFile != null) {
                Files.deleteIfExists(iconFile);
            }
            info.setIconPath("");
            saveInstanceInfo(info);
        }
    }

    /**
     * 解析实例图标路径：仅允许实例目录内的简单文件名（如 icon.png），拒绝穿越。
     * @return 安全路径；非法则 null
     */
    static Path resolveSafeIconPath(Path instanceDir, String iconPath) {
        if (iconPath == null || iconPath.isBlank()) return null;
        if (iconPath.contains("..") || iconPath.contains("/") || iconPath.contains("\\")
                || iconPath.indexOf('\0') >= 0) {
            System.err.println("[InstanceManager] 拒绝非法 iconPath: " + iconPath);
            return null;
        }
        Path base = instanceDir.toAbsolutePath().normalize();
        Path iconFile = base.resolve(iconPath).normalize();
        if (!iconFile.startsWith(base)) {
            System.err.println("[InstanceManager] iconPath 越界: " + iconPath);
            return null;
        }
        return iconFile;
    }

    /** 删除实例（递归删除整个目录） */
    public void deleteInstance(String instanceId) throws IOException {
        Path dir = locateExistingInstanceDir(instanceId);
        if (Files.isDirectory(dir)) {
            deleteDirectory(dir);
        }
    }

    /** 保存实例元数据到 instance.json */
    public void saveInstanceInfo(InstanceInfo info) throws IOException {
        Path file = info.getInstanceDir().resolve(INSTANCE_MARKER);
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp." + java.util.UUID.randomUUID());
        Files.writeString(tmp, info.toJson(), java.nio.charset.StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 获取实例目录（用于启动时设置 gameDir） */
    public Path resolveInstanceDir(String instanceId) {
        return locateExistingInstanceDir(instanceId);
    }

    /** 确保实例子目录存在 */
    public void ensureSubdirs(Path instanceDir) throws IOException {
        for (String sub : SUBDIRS) {
            Files.createDirectories(instanceDir.resolve(sub));
        }
    }

    /**
     * 导出实例为 .pmcl-instance（ZIP）文件。
     *
     * @param instanceId 要导出的实例 ID
     * @param outputPath 输出文件路径
     * @return 导出的模组数量
     * @throws IOException 导出失败
     */
    public int exportInstance(String instanceId, Path outputPath) throws IOException {
        Path dir = locateExistingInstanceDir(instanceId);
        if (!Files.isDirectory(dir)) throw new IOException("实例不存在: " + instanceId);
        InstanceInfo info = loadInstanceInfo(dir);
        if (info == null) throw new IOException("无法读取实例元数据");
        return InstanceExporter.export(info, outputPath);
    }

    /**
     * 从 .pmcl-instance（ZIP）文件导入实例。
     *
     * @param zipPath 导入文件路径
     * @return 导入结果（含新实例信息和模组清单）
     * @throws IOException 导入失败
     */
    public InstanceImporter.ImportResult importInstance(Path zipPath) throws IOException {
        return InstanceImporter.import_(zipPath, this);
    }

    // ===== 内部工具方法 =====

    private static long getDirMtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        Files.createDirectories(target);
        try {
            try (Stream<Path> stream = Files.walk(source)) {
                stream.forEach(src -> {
                    try {
                        Path dst = target.resolve(source.relativize(src));
                        if (Files.isDirectory(src)) {
                            Files.createDirectories(dst);
                        } else {
                            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (IOException e) {
                        // M65: 不静默吞异常，包装为 UncheckedIOException 抛出
                        throw new java.io.UncheckedIOException("复制失败: " + src, e);
                    }
                });
            }
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause(); // 解包为 IOException 传播给调用方
        }
    }

    private static void deleteDirectory(Path dir) throws IOException {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder())
                  .forEach(p -> {
                      try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                  });
        }
    }
}
