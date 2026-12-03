package com.pmcl.core.modpack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.download.DownloadManager;
import com.pmcl.core.util.SsrfChecker;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * FTB、Technic、ATLauncher 的公开目录。安装结果是一个 .mrpack，交给现有整合包安装。
 */
public final class ThirdPartyPackCatalog {

    private static final String FTB = "https://api.feed-the-beast.com/v1/modpacks/public/modpack";
    private static final String TECHNIC = "https://api.technicpack.net";
    private static final String ATL = "https://api.atlauncher.com/v1";
    private static final String ATL_FILES = "https://download.nodecdn.net/containers/atl/";

    private final DownloadManager downloads;

    public ThirdPartyPackCatalog(DownloadManager downloads) {
        this.downloads = downloads;
    }

    public List<Pack> search(String source, String query) throws IOException {
        String kind = source == null ? "" : source.toLowerCase(Locale.ROOT);
        return switch (kind) {
            case "ftb" -> searchFtb(query);
            case "technic" -> searchTechnic(query);
            case "atlauncher" -> searchAtl(query);
            default -> throw new IOException("未知整合包目录: " + source);
        };
    }

    public List<Release> releases(Pack pack) throws IOException {
        if (pack == null) return List.of();
        return switch (pack.source) {
            case "ftb" -> ftbReleases(pack.id);
            case "technic" -> technicReleases(pack.id);
            case "atlauncher" -> atlReleases(pack.id);
            default -> List.of();
        };
    }

    /** 写成 .mrpack。调用方再用整合包导入安装。 */
    public Path buildMrpack(Pack pack, Release release, Path dest, Consumer<String> progress) throws IOException {
        if (pack == null || release == null) throw new IOException("没有选择整合包版本");
        if (progress != null) progress.accept("正在读取整合包清单...");
        Path staging = Files.createTempDirectory("pmcl-pack-");
        try {
            switch (pack.source) {
                case "ftb" -> writeFtb(pack, release, staging);
                case "technic" -> writeTechnic(pack, release, staging, progress);
                case "atlauncher" -> writeAtl(pack, release, staging, progress);
                default -> throw new IOException("未知整合包目录: " + pack.source);
            }
            if (dest.getParent() != null) Files.createDirectories(dest.getParent());
            zipTree(staging, dest);
            return dest;
        } finally {
            deleteTree(staging);
        }
    }

    private List<Pack> searchFtb(String query) throws IOException {
        if (query == null || query.isBlank()) {
            JsonObject popular = getJson(FTB + "/popular/installs/12");
            List<Pack> packs = new ArrayList<>();
            if (popular.has("packs") && popular.get("packs").isJsonArray()) {
                int n = 0;
                for (JsonElement element : popular.getAsJsonArray("packs")) {
                    if (n++ >= 12) break;
                    String id = element.isJsonPrimitive() ? element.getAsString() : text(element.getAsJsonObject(), "id");
                    if (id.isBlank()) continue;
                    packs.add(ftbPack(getJson(FTB + "/" + id)));
                }
            }
            return packs;
        }
        JsonObject found = getJson(FTB + "/search/12/detailed?term=" + encode(query));
        List<Pack> packs = new ArrayList<>();
        if (found.has("packs") && found.get("packs").isJsonArray()) {
            for (JsonElement element : found.getAsJsonArray("packs")) {
                if (element.isJsonObject()) packs.add(ftbPack(element.getAsJsonObject()));
            }
        }
        return packs;
    }

    private static Pack ftbPack(JsonObject pack) {
        String version = "";
        if (pack.has("tags") && pack.get("tags").isJsonArray()) {
            for (JsonElement tag : pack.getAsJsonArray("tags")) {
                if (!tag.isJsonObject()) continue;
                String name = text(tag.getAsJsonObject(), "name");
                if (name.matches("\\d+\\.\\d+(\\.\\d+)?")) version = name;
            }
        }
        return new Pack("ftb", text(pack, "id"), text(pack, "name"),
                firstText(pack, "synopsis", "description"), version);
    }

    private List<Release> ftbReleases(String id) throws IOException {
        JsonObject pack = getJson(FTB + "/" + id);
        List<Release> releases = new ArrayList<>();
        if (!pack.has("versions") || !pack.get("versions").isJsonArray()) return releases;
        for (JsonElement element : pack.getAsJsonArray("versions")) {
            if (!element.isJsonObject()) continue;
            JsonObject version = element.getAsJsonObject();
            if (version.has("private") && version.get("private").getAsBoolean()) continue;
            String[] target = targets(version);
            releases.add(new Release(text(version, "id"), text(version, "name"),
                    target[0], target[1], target[2]));
        }
        return releases;
    }

    private void writeFtb(Pack pack, Release release, Path staging) throws IOException {
        JsonObject version = getJson(FTB + "/" + pack.id + "/" + release.id);
        JsonObject index = baseIndex(pack.name + " " + release.name, release);
        JsonArray files = new JsonArray();
        if (version.has("files") && version.get("files").isJsonArray()) {
            for (JsonElement element : version.getAsJsonArray("files")) {
                if (!element.isJsonObject()) continue;
                JsonObject file = element.getAsJsonObject();
                if (bool(file, "serveronly")) continue;
                String path = safeRel(text(file, "path"));
                String name = text(file, "name");
                if (!name.isBlank() && (path.isEmpty() || path.endsWith("/"))) path = safeRel(path + "/" + name);
                String url = text(file, "url");
                if (path.isEmpty() || !allowedPackUrl(url)) continue;
                String sha1 = text(file, "sha1");
                if (file.has("hashes") && file.get("hashes").isJsonObject()) {
                    String hashed = text(file.getAsJsonObject("hashes"), "sha1");
                    if (!hashed.isBlank()) sha1 = hashed;
                }
                files.add(fileEntry(path, url, sha1, longValue(file, "size"), bool(file, "optional")));
            }
        }
        if (files.isEmpty()) throw new IOException("这个 FTB 版本没有可安装的客户端文件");
        index.add("files", files);
        Files.writeString(staging.resolve("modrinth.index.json"), index.toString(), StandardCharsets.UTF_8);
    }

    private List<Pack> searchTechnic(String query) throws IOException {
        String url = query == null || query.isBlank()
                ? TECHNIC + "/trending?build=multimc"
                : TECHNIC + "/search?build=multimc&q=" + encode(query);
        JsonObject root = getJson(url);
        List<Pack> packs = new ArrayList<>();
        if (!root.has("modpacks")) return packs;
        JsonElement raw = root.get("modpacks");
        if (raw.isJsonArray()) {
            for (JsonElement element : raw.getAsJsonArray()) {
                if (element.isJsonObject()) packs.add(technicSearchPack(element.getAsJsonObject()));
            }
        } else if (raw.isJsonObject()) {
            for (var entry : raw.getAsJsonObject().entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                JsonObject pack = entry.getValue().getAsJsonObject();
                if (!pack.has("slug")) pack.addProperty("slug", entry.getKey());
                packs.add(technicSearchPack(pack));
            }
        }
        return packs;
    }

    private static Pack technicSearchPack(JsonObject pack) {
        String slug = firstText(pack, "slug", "name");
        return new Pack("technic", slug, firstText(pack, "displayName", "name"),
                "", firstText(pack, "minecraft"));
    }

    private List<Release> technicReleases(String slug) throws IOException {
        JsonObject pack = getJson(TECHNIC + "/modpack/" + encodePath(slug) + "?build=multimc");
        String solder = text(pack, "solder");
        if (!solder.isBlank()) {
            JsonObject info = getJson(trimSlash(solder) + "/modpack/" + encodePath(slug));
            List<Release> releases = new ArrayList<>();
            if (info.has("builds") && info.get("builds").isJsonArray()) {
                String recommended = text(info, "recommended");
                for (JsonElement element : info.getAsJsonArray("builds")) {
                    String build = element.getAsString();
                    String name = build.equals(recommended) ? build + "（推荐）" : build;
                    releases.add(new Release(build, name, text(pack, "minecraft"), "", ""));
                }
            }
            if (!releases.isEmpty()) return releases;
        }
        return List.of(new Release(text(pack, "version"), text(pack, "version"),
                text(pack, "minecraft"), "", ""));
    }

    private void writeTechnic(Pack pack, Release release, Path staging, Consumer<String> progress) throws IOException {
        JsonObject detail = getJson(TECHNIC + "/modpack/" + encodePath(pack.id) + "?build=multimc");
        String solder = text(detail, "solder");
        String game = text(detail, "minecraft");
        String forge = "";
        Path overrides = staging.resolve("overrides");
        Files.createDirectories(overrides);
        int files = 0;
        if (!solder.isBlank()) {
            JsonObject build = getJson(trimSlash(solder) + "/modpack/" + encodePath(pack.id) + "/"
                    + encodePath(release.id));
            if (!text(build, "minecraft").isBlank()) game = text(build, "minecraft");
            forge = text(build, "forge");
            if (build.has("mods") && build.get("mods").isJsonArray()) {
                int index = 0;
                int total = build.getAsJsonArray("mods").size();
                for (JsonElement element : build.getAsJsonArray("mods")) {
                    if (!element.isJsonObject()) continue;
                    index++;
                    JsonObject mod = element.getAsJsonObject();
                    String url = text(mod, "url");
                    if (!technicHost(url)) continue;
                    if (progress != null) progress.accept("正在下载模组 " + index + "/" + total);
                    Path zip = Files.createTempFile("pmcl-technic-", ".zip");
                    try {
                        downloads.downloadTo(url, zip);
                        files += extractZip(zip, overrides);
                    } finally {
                        Files.deleteIfExists(zip);
                    }
                }
            }
        } else {
            String url = text(detail, "url");
            if (technicHost(url)) {
                if (progress != null) progress.accept("正在下载整合包");
                Path zip = Files.createTempFile("pmcl-technic-", ".zip");
                try {
                    downloads.downloadTo(url, zip);
                    files += extractZip(zip, overrides);
                } finally {
                    Files.deleteIfExists(zip);
                }
            }
        }
        if (files == 0) throw new IOException("这个 Technic 包没有可复制的客户端文件");
        Release filled = new Release(release.id, release.name, game.isBlank() ? release.gameVersion : game,
                forge.isBlank() ? "" : "forge", forge);
        JsonObject index = baseIndex(pack.name + " " + release.name, filled);
        index.add("files", new JsonArray());
        Files.writeString(staging.resolve("modrinth.index.json"), index.toString(), StandardCharsets.UTF_8);
    }

    private List<Pack> searchAtl(String query) throws IOException {
        JsonObject root = getJson(ATL + "/packs/simple");
        JsonArray data = root.has("data") && root.get("data").isJsonArray()
                ? root.getAsJsonArray("data") : new JsonArray();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Pack> packs = new ArrayList<>();
        for (JsonElement element : data) {
            if (!element.isJsonObject()) continue;
            JsonObject pack = element.getAsJsonObject();
            String name = text(pack, "name");
            String safe = text(pack, "safeName");
            if (!needle.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(needle)
                    && !safe.toLowerCase(Locale.ROOT).contains(needle)) continue;
            if (!"public".equalsIgnoreCase(text(pack, "type")) && !text(pack, "type").isBlank()) continue;
            packs.add(new Pack("atlauncher", safe, name, "", ""));
            if (needle.isEmpty() && packs.size() >= 24) break;
            if (!needle.isEmpty() && packs.size() >= 30) break;
        }
        return packs;
    }

    private List<Release> atlReleases(String safeName) throws IOException {
        JsonObject root = getJson(ATL + "/pack/" + encodePath(safeName));
        JsonObject data = root.has("data") && root.get("data").isJsonObject()
                ? root.getAsJsonObject("data") : root;
        List<Release> releases = new ArrayList<>();
        if (!data.has("versions") || !data.get("versions").isJsonArray()) return releases;
        for (JsonElement element : data.getAsJsonArray("versions")) {
            if (!element.isJsonObject()) continue;
            JsonObject version = element.getAsJsonObject();
            releases.add(new Release(text(version, "version"), text(version, "version"),
                    firstText(version, "minecraft", "minecraftVersion"), "", ""));
        }
        return releases;
    }

    private void writeAtl(Pack pack, Release release, Path staging, Consumer<String> progress) throws IOException {
        String base = ATL_FILES + "packs/" + encodePath(pack.id) + "/versions/" + encodePath(release.id);
        if (progress != null) progress.accept("正在读取 ATLauncher 清单");
        JsonObject configs = getJson(base + "/Configs.json");
        String game = firstText(configs, "minecraft");
        String loader = "";
        String loaderVersion = "";
        if (configs.has("loader") && configs.get("loader").isJsonObject()) {
            JsonObject loaderObj = configs.getAsJsonObject("loader");
            loader = text(loaderObj, "type").toLowerCase(Locale.ROOT);
            if (loaderObj.has("metadata") && loaderObj.get("metadata").isJsonObject()) {
                loaderVersion = text(loaderObj.getAsJsonObject("metadata"), "version");
            }
        }
        JsonObject index = baseIndex(pack.name + " " + release.name,
                new Release(release.id, release.name, game.isBlank() ? release.gameVersion : game,
                        loader, loaderVersion));
        JsonArray files = new JsonArray();
        if (configs.has("mods") && configs.get("mods").isJsonArray()) {
            for (JsonElement element : configs.getAsJsonArray("mods")) {
                if (!element.isJsonObject()) continue;
                JsonObject mod = element.getAsJsonObject();
                if (mod.has("client") && !mod.get("client").getAsBoolean()) continue;
                if (!"mods".equalsIgnoreCase(text(mod, "type"))) continue;
                String url = atlUrl(mod);
                if (!allowedPackUrl(url)) continue;
                boolean optional = bool(mod, "optional") && !bool(mod, "recommended");
                String path = safeRel("mods/" + text(mod, "file"));
                if (path.isEmpty()) continue;
                files.add(fileEntry(path, url, text(mod, "sha1"), longValue(mod, "filesize"), optional));
            }
        }
        index.add("files", files);
        Files.writeString(staging.resolve("modrinth.index.json"), index.toString(), StandardCharsets.UTF_8);
        if (configs.has("configs") && configs.get("configs").isJsonObject()) {
            if (progress != null) progress.accept("正在下载配置");
            Path zip = Files.createTempFile("pmcl-atl-", ".zip");
            try {
                downloads.downloadTo(base + "/Configs.zip", zip);
                extractZip(zip, staging.resolve("overrides"));
            } catch (IOException ignored) {
                // 有的版本没有配置包
            } finally {
                Files.deleteIfExists(zip);
            }
        }
        if (files.isEmpty() && !Files.isDirectory(staging.resolve("overrides"))) {
            throw new IOException("这个 ATLauncher 版本没有可安装的客户端文件");
        }
    }

    private JsonObject getJson(String url) throws IOException {
        if (SsrfChecker.validate(url) != null) throw new IOException("拒绝访问该地址");
        return JsonParser.parseString(downloads.downloadStringSsrfChecked(url)).getAsJsonObject();
    }

    static JsonObject baseIndex(String name, Release release) {
        JsonObject index = new JsonObject();
        index.addProperty("formatVersion", 1);
        index.addProperty("game", "minecraft");
        index.addProperty("name", name == null || name.isBlank() ? "Modpack" : name);
        JsonObject deps = new JsonObject();
        if (release != null && release.gameVersion != null && !release.gameVersion.isBlank()) {
            deps.addProperty("minecraft", release.gameVersion);
        }
        String loader = release == null ? "" : release.loader.toLowerCase(Locale.ROOT);
        String loaderVersion = release == null ? "" : release.loaderVersion;
        if (!loaderVersion.isBlank()) {
            if (loader.contains("fabric")) deps.addProperty("fabric-loader", loaderVersion);
            else if (loader.contains("quilt")) deps.addProperty("quilt-loader", loaderVersion);
            else if (loader.contains("neoforge")) deps.addProperty("neoforge", loaderVersion);
            else if (loader.contains("forge")) deps.addProperty("forge", loaderVersion);
        }
        index.add("dependencies", deps);
        return index;
    }

    static JsonObject fileEntry(String path, String url, String sha1, long size, boolean optional) {
        JsonObject file = new JsonObject();
        file.addProperty("path", path);
        file.addProperty("fileSize", size);
        if (sha1 != null && !sha1.isBlank()) {
            JsonObject hashes = new JsonObject();
            hashes.addProperty("sha1", sha1);
            file.add("hashes", hashes);
        }
        JsonArray downloads = new JsonArray();
        downloads.add(url);
        file.add("downloads", downloads);
        JsonObject env = new JsonObject();
        env.addProperty("client", optional ? "optional" : "required");
        file.add("env", env);
        return file;
    }

    static String safeRel(String path) {
        if (path == null) return "";
        String normalized = path.replace('\\', '/').strip();
        while (normalized.startsWith("./")) normalized = normalized.substring(2);
        while (normalized.startsWith("/")) normalized = normalized.substring(1);
        if (normalized.isEmpty() || normalized.endsWith("/")) return "";
        for (String part : normalized.split("/")) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) return "";
        }
        return normalized;
    }

    static boolean allowedPackUrl(String url) {
        String host = hostOf(url);
        if (host == null) return false;
        return host.equals("files.feed-the-beast.com")
                || host.equals("download.nodecdn.net")
                || host.equals("cdn.modrinth.com")
                || host.equals("edge.forgecdn.net")
                || host.equals("mediafilez.forgecdn.net")
                || host.equals("media.forgecdn.net")
                || host.equals("github.com")
                || host.equals("maven.minecraftforge.net")
                || host.equals("maven.neoforged.net")
                || host.equals("maven.fabricmc.net")
                || host.equals("bmclapi2.bangbang93.com");
    }

    static boolean technicHost(String url) {
        String host = hostOf(url);
        return host != null && (host.equals("technicpack.net") || host.endsWith(".technicpack.net"));
    }

    private static String atlUrl(JsonObject mod) {
        String download = text(mod, "download");
        String url = text(mod, "url");
        if ("direct".equalsIgnoreCase(download) || "browser".equalsIgnoreCase(download)) return url;
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        return ATL_FILES + (url.startsWith("/") ? url.substring(1) : url);
    }

    private static String[] targets(JsonObject version) {
        String game = "";
        String loader = "";
        String loaderVersion = "";
        if (version.has("targets") && version.get("targets").isJsonArray()) {
            for (JsonElement element : version.getAsJsonArray("targets")) {
                if (!element.isJsonObject()) continue;
                JsonObject target = element.getAsJsonObject();
                String name = text(target, "name").toLowerCase(Locale.ROOT);
                String value = text(target, "version");
                if ("minecraft".equals(name) || "game".equals(text(target, "type"))) {
                    if ("minecraft".equals(name) || game.isBlank()) game = value;
                } else if (name.contains("forge") || name.contains("fabric") || name.contains("quilt")) {
                    loader = name;
                    loaderVersion = value;
                }
            }
        }
        return new String[] {game, loader, loaderVersion};
    }

    static int extractZip(Path zip, Path dest) throws IOException {
        if (!Files.isRegularFile(zip) || Files.size(zip) < 4) return 0;
        int copied = 0;
        Path root = dest.toAbsolutePath().normalize();
        Files.createDirectories(root);
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            var entries = archive.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = safeRel(entry.getName());
                if (name.isEmpty()) continue;
                Path target = root.resolve(name).normalize();
                if (!target.startsWith(root)) throw new IOException("压缩包路径越界");
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                try (InputStream in = archive.getInputStream(entry)) {
                    Files.copy(in, target);
                }
                copied++;
            }
        }
        return copied;
    }

    private static void zipTree(Path root, Path dest) throws IOException {
        try (OutputStream out = Files.newOutputStream(dest);
             ZipOutputStream zip = new ZipOutputStream(out)) {
            try (var walk = Files.walk(root)) {
                for (Path path : walk.filter(Files::isRegularFile).toList()) {
                    String name = root.relativize(path).toString().replace('\\', '/');
                    if (safeRel(name).isEmpty() && !name.equals("modrinth.index.json")) continue;
                    zip.putNextEntry(new ZipEntry(name));
                    Files.copy(path, zip);
                    zip.closeEntry();
                }
            }
        }
    }

    private static void deleteTree(Path root) {
        try (var walk = Files.walk(root)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {
        }
    }

    private static String hostOf(String url) {
        if (url == null || !url.startsWith("https://")) return null;
        if (SsrfChecker.validate(url) != null) return null;
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String encodePath(String value) {
        return encode(value).replace("+", "%20");
    }

    private static String trimSlash(String value) {
        String text = value == null ? "" : value.strip();
        while (text.endsWith("/")) text = text.substring(0, text.length() - 1);
        return text;
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try { return object.get(key).getAsString().strip(); } catch (RuntimeException e) { return ""; }
    }

    private static String firstText(JsonObject object, String... keys) {
        for (String key : keys) {
            String value = text(object, key);
            if (!value.isBlank()) return value;
        }
        return "";
    }

    private static boolean bool(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull() && object.get(key).getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static long longValue(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull()
                    ? object.get(key).getAsLong() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static final class Pack {
        public final String source;
        public final String id;
        public final String name;
        public final String summary;
        public final String gameVersion;

        public Pack(String source, String id, String name, String summary, String gameVersion) {
            this.source = source == null ? "" : source;
            this.id = id == null ? "" : id;
            this.name = name == null || name.isBlank() ? this.id : name;
            this.summary = summary == null ? "" : summary;
            this.gameVersion = gameVersion == null ? "" : gameVersion;
        }
    }

    public static final class Release {
        public final String id;
        public final String name;
        public final String gameVersion;
        public final String loader;
        public final String loaderVersion;

        public Release(String id, String name, String gameVersion, String loader, String loaderVersion) {
            this.id = id == null ? "" : id;
            this.name = name == null || name.isBlank() ? this.id : name;
            this.gameVersion = gameVersion == null ? "" : gameVersion;
            this.loader = loader == null ? "" : loader;
            this.loaderVersion = loaderVersion == null ? "" : loaderVersion;
        }
    }
}
