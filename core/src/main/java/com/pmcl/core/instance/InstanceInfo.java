package com.pmcl.core.instance;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

/**
 * 独立实例元数据。
 * <p>
 * 每个实例对应 {@code ~/.pmcl/instances/<instanceId>/} 目录，包含独立的 mods/saves/configs。
 * 实例引用一个基础 Minecraft 版本（baseVersionId），启动时使用该版本的 JSON/jar/库文件，
 * 但游戏工作目录指向实例目录。
 * <p>
 * 整合包（modpack）也是一种实例，type 字段区分。
 * 向后兼容：读取时若发现旧格式 modpack.json，自动转换为 InstanceInfo。
 */
public final class InstanceInfo {

    /** 实例类型 */
    public enum Type {
        /** 用户手动创建的自定义实例 */
        CUSTOM,
        /** 从整合包导入的实例 */
        MODPACK
    }

    /** 实例唯一 ID（UUID，用于目录名，避免重命名冲突） */
    private final String instanceId;
    /** 用户可编辑的显示名称 */
    private String name;
    /** 基础 Minecraft 版本 ID（如 "1.20.4"） */
    private String baseVersionId;
    /** 实例类型 */
    private Type type;
    /** 模组加载器（fabric/forge/quilt/neoforge/optifine/liteloader/null） */
    private String loader;
    /** 模组加载器版本（如 "0.15.11"） */
    private String loaderVersion;
    /** 描述信息 */
    private String description;
    /** 图标路径（相对实例目录或绝对路径） */
    private String iconPath;
    /** 创建时间戳（epoch millis） */
    private long createdAt;
    /** 最后游玩时间戳（epoch millis） */
    private long lastPlayedAt;
    /** 总游玩时长（秒） */
    private long totalPlayTimeSeconds;
    /** 绑定的账户 UUID（空字符串 = 使用全局默认账户） */
    private String boundAccountUuid = "";
    /** 社区客户端 id。非空时这个实例启动该客户端，而不是 Java 版。 */
    private String nativeClientId = "";
    /** 实例目录绝对路径（运行时填充，不持久化） */
    private transient Path instanceDir;

    public InstanceInfo(String instanceId, String name, String baseVersionId, Type type) {
        this.instanceId = instanceId;
        this.name = name;
        this.baseVersionId = baseVersionId;
        this.type = type;
        this.createdAt = System.currentTimeMillis();
    }

    /** 从 JSON 加载实例元数据。
     * 缺 instanceId 时按实例目录生成稳定编号，避免每次扫描都变成一个新实例。
     * name 缺失时用目录名。
     */
    public static InstanceInfo fromJson(String json, Path instanceDir) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        String id = o.has("instanceId") && !o.get("instanceId").isJsonNull()
                ? o.get("instanceId").getAsString() : "";
        // 缺 id 时按目录生成稳定 UUID。随机 UUID 会让同一次扫描里的实例每次都像新的。
        if (id.isBlank()) id = stableIdFor(instanceDir);
        String name = o.has("name") && !o.get("name").isJsonNull()
                ? o.get("name").getAsString()
                : (instanceDir != null ? instanceDir.getFileName().toString() : "Unknown");
        String baseVersionId = o.has("baseVersionId") && !o.get("baseVersionId").isJsonNull()
                ? o.get("baseVersionId").getAsString() : "";
        Type type;
        try {
            type = o.has("type") && !o.get("type").isJsonNull()
                    ? Type.valueOf(o.get("type").getAsString()) : Type.CUSTOM;
        } catch (IllegalArgumentException e) {
            type = Type.CUSTOM; // 未知类型回退
        }
        InstanceInfo info = new InstanceInfo(id, name, baseVersionId, type);
        if (o.has("loader") && !o.get("loader").isJsonNull()) info.loader = o.get("loader").getAsString();
        if (o.has("loaderVersion") && !o.get("loaderVersion").isJsonNull()) info.loaderVersion = o.get("loaderVersion").getAsString();
        if (o.has("description") && !o.get("description").isJsonNull()) info.description = o.get("description").getAsString();
        if (o.has("iconPath") && !o.get("iconPath").isJsonNull()) info.iconPath = o.get("iconPath").getAsString();
        if (o.has("createdAt") && !o.get("createdAt").isJsonNull()) info.createdAt = o.get("createdAt").getAsLong();
        if (o.has("lastPlayedAt") && !o.get("lastPlayedAt").isJsonNull()) info.lastPlayedAt = o.get("lastPlayedAt").getAsLong();
        if (o.has("totalPlayTimeSeconds") && !o.get("totalPlayTimeSeconds").isJsonNull()) info.totalPlayTimeSeconds = o.get("totalPlayTimeSeconds").getAsLong();
        if (o.has("boundAccountUuid") && !o.get("boundAccountUuid").isJsonNull()) info.boundAccountUuid = o.get("boundAccountUuid").getAsString();
        if (o.has("nativeClientId") && !o.get("nativeClientId").isJsonNull()) info.nativeClientId = o.get("nativeClientId").getAsString();
        info.instanceDir = instanceDir;
        return info;
    }

    /** 同一目录每次得到同一个实例 id。 */
    public static String stableIdFor(Path instanceDir) {
        String key = instanceDir == null ? "" : instanceDir.toAbsolutePath().normalize().toString();
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** 兼容旧版 modpack.json 格式转换 */
    public static InstanceInfo fromModpackJson(String json, Path instanceDir) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        String name = o.has("name") ? o.get("name").getAsString() : instanceDir.getFileName().toString();
        String gameVersion = o.has("gameVersion") ? o.get("gameVersion").getAsString() : "";
        String loader = o.has("loader") ? o.get("loader").getAsString() : "";
        String loaderVersion = o.has("loaderVersion") ? o.get("loaderVersion").getAsString() : "";
        String baseVersionId = o.has("baseVersionId") && !o.get("baseVersionId").isJsonNull()
                ? o.get("baseVersionId").getAsString() : "";
        if (baseVersionId.isBlank()) {
            Path workDir = instanceDir != null && instanceDir.getParent() != null
                    ? instanceDir.getParent().getParent() : null;
            Path versionsDir = workDir != null ? workDir.resolve("versions") : null;
            baseVersionId = resolveInstalledBaseVersionId(
                    versionsDir, gameVersion, loader, loaderVersion);
        }
        String id = stableIdFor(instanceDir);
        InstanceInfo info = new InstanceInfo(id, name, baseVersionId, Type.MODPACK);
        info.loader = loader;
        info.loaderVersion = loaderVersion;
        if (o.has("description")) info.description = o.get("description").getAsString();
        info.instanceDir = instanceDir;
        return info;
    }

    /**
     * 找出整合包实际安装的加载器 profile。旧版 modpack.json 只保存 Minecraft
     * 版本，导致实例错误地以原版启动；这里从 versions 目录迁移恢复真实版本 ID。
     */
    public static String resolveInstalledBaseVersionId(Path versionsDir, String gameVersion,
                                                       String loader, String loaderVersion) {
        if (gameVersion == null) gameVersion = "";
        if (loader == null || loader.isBlank() || loaderVersion == null || loaderVersion.isBlank()
                || versionsDir == null || !Files.isDirectory(versionsDir)) {
            return gameVersion;
        }

        String loaderNeedle = loader.toLowerCase();
        String versionNeedle = loaderVersion.toLowerCase();
        String gameNeedle = gameVersion.toLowerCase();
        String bestId = null;
        int bestScore = -1;
        try (var dirs = Files.list(versionsDir)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                String id = dir.getFileName().toString();
                Path profile = dir.resolve(id + ".json");
                if (!Files.isRegularFile(profile)) continue;

                String idLower = id.toLowerCase();
                String jsonLower;
                try {
                    jsonLower = Files.readString(profile, StandardCharsets.UTF_8).toLowerCase();
                } catch (Exception ignored) {
                    continue;
                }
                boolean loaderMatches = idLower.contains(loaderNeedle)
                        || jsonLower.contains(loaderNeedle);
                boolean versionMatches = idLower.contains(versionNeedle)
                        || jsonLower.contains(versionNeedle);
                if (!loaderMatches || !versionMatches) continue;

                int score = 0;
                if (idLower.contains(loaderNeedle)) score += 4;
                if (idLower.contains(versionNeedle)) score += 4;
                if (!gameNeedle.isBlank() && idLower.contains(gameNeedle)) score += 3;
                try {
                    JsonObject profileJson = JsonParser.parseString(jsonLower).getAsJsonObject();
                    if (profileJson.has("inheritsFrom")
                            && gameVersion.equals(profileJson.get("inheritsFrom").getAsString())) {
                        score += 6;
                    }
                } catch (Exception ignored) {
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestId = id;
                }
            }
        } catch (Exception ignored) {
        }
        return bestId != null ? bestId : gameVersion;
    }

    /** 序列化为 JSON（不包含 instanceDir） */
    public String toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("instanceId", instanceId);
        o.addProperty("name", name);
        o.addProperty("baseVersionId", baseVersionId);
        o.addProperty("type", type.name());
        if (loader != null) o.addProperty("loader", loader);
        if (loaderVersion != null) o.addProperty("loaderVersion", loaderVersion);
        if (description != null) o.addProperty("description", description);
        if (iconPath != null) o.addProperty("iconPath", iconPath);
        o.addProperty("createdAt", createdAt);
        o.addProperty("lastPlayedAt", lastPlayedAt);
        o.addProperty("totalPlayTimeSeconds", totalPlayTimeSeconds);
        if (boundAccountUuid != null && !boundAccountUuid.isEmpty()) o.addProperty("boundAccountUuid", boundAccountUuid);
        if (nativeClientId != null && !nativeClientId.isEmpty()) o.addProperty("nativeClientId", nativeClientId);
        return o.toString();
    }

    // Getters & Setters
    public String getInstanceId() { return instanceId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getBaseVersionId() { return baseVersionId; }
    public void setBaseVersionId(String v) { this.baseVersionId = v; }
    public Type getType() { return type; }
    public String getLoader() { return loader; }
    public void setLoader(String l) { this.loader = l; }
    public String getLoaderVersion() { return loaderVersion; }
    public void setLoaderVersion(String v) { this.loaderVersion = v; }
    public String getDescription() { return description; }
    public void setDescription(String d) { this.description = d; }
    public String getIconPath() { return iconPath; }
    public void setIconPath(String p) { this.iconPath = p; }
    public long getCreatedAt() { return createdAt; }
    public long getLastPlayedAt() { return lastPlayedAt; }
    public void setLastPlayedAt(long t) { this.lastPlayedAt = t; }
    public long getTotalPlayTimeSeconds() { return totalPlayTimeSeconds; }
    public void setTotalPlayTimeSeconds(long t) { this.totalPlayTimeSeconds = t; }
    /** 返回绑定的账户 UUID（空字符串表示未绑定，使用全局默认账户） */
    public String getBoundAccountUuid() { return boundAccountUuid == null ? "" : boundAccountUuid; }
    /** 绑定账户（传 null 或空字符串清除绑定） */
    public void setBoundAccountUuid(String uuid) { this.boundAccountUuid = uuid == null ? "" : uuid; }
    public String getNativeClientId() { return nativeClientId == null ? "" : nativeClientId; }
    public void setNativeClientId(String id) { this.nativeClientId = id == null ? "" : id; }
    public Path getInstanceDir() { return instanceDir; }
    public void setInstanceDir(Path dir) { this.instanceDir = dir; }

    /** 实例是否可启动。社区客户端不需要基础 Minecraft 版本。 */
    public boolean isLaunchable() {
        if (getNativeClientId() != null && !getNativeClientId().isEmpty()) return true;
        return baseVersionId != null && !baseVersionId.isEmpty();
    }
}
