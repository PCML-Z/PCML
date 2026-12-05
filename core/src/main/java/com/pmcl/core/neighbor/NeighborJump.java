package com.pmcl.core.neighbor;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.backup.TimeMachine;
import com.pmcl.core.friend.FriendProtocol;
import com.pmcl.core.util.FileUtils;
import com.pmcl.core.version.MinecraftVersionIds;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 比邻跳跃：把一次开局的版本和模组清单交给好友。
 * 清单里只有文件名、哈希和 Modrinth 的下载地址，没有存档，也没有朋友发来的 jar。
 */
public final class NeighborJump {

    public static final int MAX_MODS = 100;
    public static final long GUARD_WINDOW_MS = 6L * 60L * 60L * 1000L;
    private static final int MAX_JSON = 50_000;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern FABRIC = Pattern.compile(
            "net\\.fabricmc:fabric-loader:([0-9][0-9A-Za-z._+-]{0,40})");
    private static final Pattern QUILT = Pattern.compile(
            "org\\.quiltmc:quilt-loader:([0-9][0-9A-Za-z._+-]{0,40})");
    private static final Pattern FORGE = Pattern.compile(
            "net\\.minecraftforge:forge:[0-9][^\"\\s]*?-([0-9][0-9A-Za-z._+-]{0,40})");
    private static final Pattern NEOFORGE = Pattern.compile(
            "net\\.neoforged:neoforge:([0-9][0-9A-Za-z._+-]{0,40})");

    private NeighborJump() {}

    public static final class Memory {
        public String instanceId = "";
        public String versionId = "";
        public String folder = "";
        public String world = "";
        public String game = "";
        public String loader = "";
        public String loaderVersion = "";
    }

    public static final class Diff {
        public final List<FriendProtocol.NeighborJump.Mod> missing;
        public final List<FriendProtocol.NeighborJump.Mod> extra;

        Diff(List<FriendProtocol.NeighborJump.Mod> missing, List<FriendProtocol.NeighborJump.Mod> extra) {
            this.missing = missing;
            this.extra = extra;
        }

        public boolean same() {
            return missing.isEmpty() && extra.isEmpty();
        }
    }

    public static List<FriendProtocol.NeighborJump.Mod> fingerprint(Path modsDir) throws IOException {
        List<FriendProtocol.NeighborJump.Mod> mods = new ArrayList<>();
        if (modsDir == null || !Files.isDirectory(modsDir)) return mods;
        try (var stream = Files.list(modsDir)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                if (Files.isSymbolicLink(file)) continue;
                String name = file.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                if (name.toLowerCase(Locale.ROOT).endsWith(".jar.disabled")) continue;
                if (Files.size(file) > 128L * 1024L * 1024L) continue;
                FriendProtocol.NeighborJump.Mod mod = new FriendProtocol.NeighborJump.Mod();
                mod.name = name;
                mod.sha1 = sha1(file);
                mods.add(mod);
                if (mods.size() >= MAX_MODS) break;
            }
        }
        return mods;
    }

    public static void attachModrinth(List<FriendProtocol.NeighborJump.Mod> mods, Map<String, JsonObject> found) {
        if (mods == null || found == null) return;
        for (FriendProtocol.NeighborJump.Mod mod : mods) {
            if (mod == null || mod.sha1 == null) continue;
            JsonObject version = found.get(mod.sha1);
            if (version == null) version = found.get(mod.sha1.toLowerCase(Locale.ROOT));
            String url = modrinthUrl(version, mod.sha1);
            if (trustedModUrl(url)) mod.url = url;
        }
    }

    public static String modrinthUrl(JsonObject version, String sha1) {
        if (version == null || sha1 == null || !version.has("files") || !version.get("files").isJsonArray()) return "";
        String fallback = "";
        for (JsonElement element : version.getAsJsonArray("files")) {
            if (!element.isJsonObject()) continue;
            JsonObject file = element.getAsJsonObject();
            String url = text(file, "url");
            String fileSha = "";
            if (file.has("hashes") && file.get("hashes").isJsonObject()) {
                fileSha = text(file.getAsJsonObject("hashes"), "sha1");
            }
            if (!sha1.equalsIgnoreCase(fileSha) || !trustedModUrl(url)) continue;
            if (file.has("primary") && file.get("primary").isJsonPrimitive() && file.get("primary").getAsBoolean()) {
                return url;
            }
            if (fallback.isEmpty()) fallback = url;
        }
        return fallback;
    }

    public static boolean trustedModUrl(String url) {
        if (url == null || url.isBlank()) return false;
        try {
            URI uri = URI.create(url.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            if (uri.getUserInfo() != null) return false;
            String host = uri.getHost();
            if (host == null || !host.equalsIgnoreCase("cdn.modrinth.com")) return false;
            String path = uri.getPath();
            return path != null && !path.contains("..") && path.endsWith(".jar");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 只保留能安全展示和下载的字段。不合法时返回 null。空世界名表示对方结束了这局。 */
    public static FriendProtocol.NeighborJump sanitize(FriendProtocol.NeighborJump raw, String fromIdentity) {
        if (raw == null || fromIdentity == null || fromIdentity.isBlank()) return null;
        String world = oneLine(raw.world, 48);
        FriendProtocol.NeighborJump out = new FriendProtocol.NeighborJump();
        out.from = fromIdentity;
        out.ts = System.currentTimeMillis();
        if (world.isEmpty()) {
            out.world = "";
            return out;
        }
        String folder = oneLine(raw.folder, 128);
        if (folder.isEmpty() || folder.indexOf('/') >= 0 || folder.indexOf('\\') >= 0 || folder.contains("..")) {
            return null;
        }
        out.world = world;
        out.folder = folder;
        out.game = token(raw.game, 32);
        out.loader = loader(raw.loader);
        out.loaderVersion = token(raw.loaderVersion, 40);
        out.versionId = token(raw.versionId, 80);
        out.backend = backend(raw.backend);
        out.invitation = raw.invitation == null ? "" : raw.invitation.trim();
        if (out.invitation.length() > 512) out.invitation = "";
        if (out.backend.isEmpty()) out.invitation = "";
        List<FriendProtocol.NeighborJump.Mod> mods = new ArrayList<>();
        if (raw.mods != null) {
            for (FriendProtocol.NeighborJump.Mod mod : raw.mods) {
                if (mods.size() >= MAX_MODS) break;
                FriendProtocol.NeighborJump.Mod clean = cleanMod(mod);
                if (clean != null) mods.add(clean);
            }
        }
        out.mods = mods;
        while (out.toJson().length() > MAX_JSON && !out.mods.isEmpty()) {
            FriendProtocol.NeighborJump.Mod last = out.mods.get(out.mods.size() - 1);
            if (last.url != null && !last.url.isEmpty()) last.url = "";
            else out.mods.remove(out.mods.size() - 1);
        }
        return out;
    }

    public static Diff diff(List<FriendProtocol.NeighborJump.Mod> remote, List<FriendProtocol.NeighborJump.Mod> local) {
        List<FriendProtocol.NeighborJump.Mod> missing = new ArrayList<>();
        List<FriendProtocol.NeighborJump.Mod> extra = new ArrayList<>();
        List<String> remoteSha = new ArrayList<>();
        if (remote != null) {
            for (FriendProtocol.NeighborJump.Mod mod : remote) {
                if (mod == null || mod.sha1 == null) continue;
                remoteSha.add(mod.sha1.toLowerCase(Locale.ROOT));
                boolean found = false;
                if (local != null) {
                    for (FriendProtocol.NeighborJump.Mod mine : local) {
                        if (mine != null && mod.sha1.equalsIgnoreCase(mine.sha1)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (!found) missing.add(mod);
            }
        }
        if (local != null) {
            for (FriendProtocol.NeighborJump.Mod mine : local) {
                if (mine == null || mine.sha1 == null) continue;
                if (!remoteSha.contains(mine.sha1.toLowerCase(Locale.ROOT))) extra.add(mine);
            }
        }
        return new Diff(missing, extra);
    }

    public static String[] detectLoader(String versionId, String json) {
        String blob = (versionId == null ? "" : versionId) + "\n" + (json == null ? "" : json);
        Matcher neo = NEOFORGE.matcher(blob);
        if (neo.find()) return new String[] {"neoforge", neo.group(1)};
        Matcher quilt = QUILT.matcher(blob);
        if (quilt.find()) return new String[] {"quilt", quilt.group(1)};
        Matcher forge = FORGE.matcher(blob);
        if (forge.find()) return new String[] {"forge", forge.group(1)};
        Matcher fabric = FABRIC.matcher(blob);
        if (fabric.find()) return new String[] {"fabric", fabric.group(1)};
        String lower = blob.toLowerCase(Locale.ROOT);
        if (lower.contains("neoforge")) return new String[] {"neoforge", ""};
        if (lower.contains("quilt")) return new String[] {"quilt", ""};
        if (lower.contains("forge")) return new String[] {"forge", ""};
        if (lower.contains("fabric")) return new String[] {"fabric", ""};
        return new String[] {"", ""};
    }

    public static String gameVersion(String versionId) {
        return MinecraftVersionIds.gameVersion(versionId);
    }

    /** 写成 .mrpack。只收录已经通过可信地址校验的模组。 */
    public static Path writeMrpack(FriendProtocol.NeighborJump card, Path dest) throws IOException {
        if (card == null) throw new IOException("没有比邻跳跃清单");
        String game = token(card.game, 32);
        if (game.isEmpty()) throw new IOException("清单里没有游戏版本");
        JsonArray files = new JsonArray();
        if (card.mods != null) {
            for (FriendProtocol.NeighborJump.Mod mod : card.mods) {
                FriendProtocol.NeighborJump.Mod clean = cleanMod(mod);
                if (clean == null || clean.url.isEmpty()) continue;
                JsonObject file = new JsonObject();
                file.addProperty("path", "mods/" + clean.name);
                JsonObject hashes = new JsonObject();
                hashes.addProperty("sha1", clean.sha1);
                file.add("hashes", hashes);
                JsonArray downloads = new JsonArray();
                downloads.add(clean.url);
                file.add("downloads", downloads);
                JsonObject env = new JsonObject();
                env.addProperty("client", "required");
                file.add("env", env);
                files.add(file);
            }
        }
        if (files.isEmpty()) throw new IOException("没有可从可信地址安装的模组");
        JsonObject index = new JsonObject();
        index.addProperty("formatVersion", 1);
        index.addProperty("game", "minecraft");
        index.addProperty("name", "比邻跳跃 " + oneLine(card.world, 24));
        JsonObject deps = new JsonObject();
        deps.addProperty("minecraft", game);
        String loader = loader(card.loader);
        String loaderVersion = token(card.loaderVersion, 40);
        if (!loaderVersion.isEmpty()) {
            switch (loader) {
                case "fabric" -> deps.addProperty("fabric-loader", loaderVersion);
                case "quilt" -> deps.addProperty("quilt-loader", loaderVersion);
                case "neoforge" -> deps.addProperty("neoforge", loaderVersion);
                case "forge" -> deps.addProperty("forge", loaderVersion);
                default -> { }
            }
        }
        index.add("dependencies", deps);
        index.add("files", files);
        if (dest.getParent() != null) Files.createDirectories(dest.getParent());
        try (OutputStream raw = Files.newOutputStream(dest);
             ZipOutputStream zip = new ZipOutputStream(raw)) {
            zip.putNextEntry(new ZipEntry("modrinth.index.json"));
            zip.write(GSON.toJson(index).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return dest;
    }

    public static void rememberRoom(Path workDir, String roomId, Memory memory) throws IOException {
        if (memory == null || roomId == null || !roomId.matches("[A-Za-z0-9._-]{1,80}")) return;
        synchronized (NeighborJump.class) {
            JsonObject root = readStore(workDir, true);
            JsonObject rooms = root.has("rooms") && root.get("rooms").isJsonObject()
                    ? root.getAsJsonObject("rooms") : new JsonObject();
            rooms.add(roomId, GSON.toJsonTree(memory));
            root.add("rooms", rooms);
            writeStore(workDir, root);
        }
    }

    public static Memory room(Path workDir, String roomId) {
        if (roomId == null || roomId.isBlank()) return null;
        JsonObject root = readStore(workDir);
        if (root == null || !root.has("rooms") || !root.get("rooms").isJsonObject()) return null;
        JsonObject rooms = root.getAsJsonObject("rooms");
        if (!rooms.has(roomId) || !rooms.get(roomId).isJsonObject()) return null;
        return GSON.fromJson(rooms.get(roomId), Memory.class);
    }

    public static String pinBeforeChange(TimeMachine timeMachine) throws IOException {
        TimeMachine.Settings settings = new TimeMachine.Settings();
        settings.schedule = "manual";
        settings.keep = 30;
        settings.worlds = false;
        settings.mods = true;
        settings.configs = true;
        settings.resourcepacks = false;
        settings.shaders = false;
        settings.screenshots = false;
        settings.skins = false;
        settings.launcher = false;
        TimeMachine.Snapshot snapshot = timeMachine.backup(settings, List.of(), "now", null);
        timeMachine.setPinned(snapshot.id(), true);
        timeMachine.setNote(snapshot.id(), "比邻跳跃");
        return snapshot.id();
    }

    public static void writeGuard(Path workDir, String snapshotId) throws IOException {
        if (snapshotId == null || snapshotId.isBlank()) return;
        synchronized (NeighborJump.class) {
            JsonObject root = readStore(workDir, true);
            JsonObject guard = new JsonObject();
            guard.addProperty("snapshotId", snapshotId);
            guard.addProperty("at", System.currentTimeMillis());
            root.add("guard", guard);
            writeStore(workDir, root);
        }
    }

    /** 更新后 6 小时内可以回到更新前。过期或没有记录时返回空字符串。 */
    public static String guardSnapshot(Path workDir, long now) {
        JsonObject root = readStore(workDir);
        if (root == null || !root.has("guard") || !root.get("guard").isJsonObject()) return "";
        JsonObject guard = root.getAsJsonObject("guard");
        String id = text(guard, "snapshotId");
        long at = 0L;
        if (guard.has("at") && guard.get("at").isJsonPrimitive()) {
            try { at = guard.get("at").getAsLong(); } catch (RuntimeException ignored) { }
        }
        if (id.isBlank() || at <= 0 || now - at > GUARD_WINDOW_MS || now < at) return "";
        return id;
    }

    public static void clearGuard(Path workDir) throws IOException {
        synchronized (NeighborJump.class) {
            JsonObject root = readStore(workDir, true);
            root.remove("guard");
            writeStore(workDir, root);
        }
    }

    private static FriendProtocol.NeighborJump.Mod cleanMod(FriendProtocol.NeighborJump.Mod mod) {
        if (mod == null) return null;
        String name = mod.name == null ? "" : mod.name.trim();
        if (name.isEmpty() || name.length() > 80 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.contains("..") || !name.toLowerCase(Locale.ROOT).endsWith(".jar")) return null;
        String sha = mod.sha1 == null ? "" : mod.sha1.trim().toLowerCase(Locale.ROOT);
        if (!sha.matches("[0-9a-f]{40}")) return null;
        FriendProtocol.NeighborJump.Mod out = new FriendProtocol.NeighborJump.Mod();
        out.name = name;
        out.sha1 = sha;
        out.url = trustedModUrl(mod.url) ? mod.url.trim() : "";
        return out;
    }

    private static String sha1(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0) digest.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception e) {
            throw new IOException("无法计算哈希: " + file.getFileName(), e);
        }
    }

    /** 只读。文件损坏时返回 null，不改磁盘。 */
    private static JsonObject readStore(Path workDir) {
        try {
            return readStore(workDir, false);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 要写入时 {@code mutate} 为 true：解析失败就留下原文件，并拒绝这次保存。
     * 否则一次记房间或写回退档会把坏文件盖成只剩这一条。
     */
    private static JsonObject readStore(Path workDir, boolean mutate) throws IOException {
        Path file = store(workDir);
        if (!Files.isRegularFile(file)) return new JsonObject();
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file));
            if (!parsed.isJsonObject()) throw new IOException("比邻跳跃记录无法解析");
            return parsed.getAsJsonObject();
        } catch (IOException e) {
            if (mutate) FileUtils.copyCorruptSibling(file);
            throw e;
        } catch (RuntimeException e) {
            if (mutate) FileUtils.copyCorruptSibling(file);
            throw new IOException("比邻跳跃记录无法解析", e);
        }
    }

    private static void writeStore(Path workDir, JsonObject root) throws IOException {
        Path file = store(workDir);
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Path store(Path workDir) {
        Path root = workDir == null ? Path.of(".pmcl") : workDir;
        return root.resolve("neighbor-jump.json");
    }

    private static String oneLine(String value, int max) {
        if (value == null) return "";
        String clean = value.replace('\n', ' ').replace('\r', ' ').strip();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private static String token(String value, int max) {
        if (value == null) return "";
        String clean = value.trim();
        if (clean.length() > max || !clean.matches("[0-9A-Za-z._+-]*")) return "";
        return clean;
    }

    private static String loader(String value) {
        if (value == null) return "";
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "fabric", "forge", "neoforge", "quilt" -> value.trim().toLowerCase(Locale.ROOT);
            default -> "";
        };
    }

    private static String backend(String value) {
        if (value == null) return "";
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "TERRACOTTA", "EASYTIER", "CONNECTX", "REDSTONE" -> value.trim().toUpperCase(Locale.ROOT);
            default -> "";
        };
    }

    private static String text(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }
}
