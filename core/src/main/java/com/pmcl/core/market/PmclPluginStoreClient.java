package com.pmcl.core.market;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.download.DownloadManager;
import com.pmcl.core.plugin.PluginManager;
import com.pmcl.core.util.SsrfChecker;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Discovers plugin repositories and installable releases through the GitHub API. */
public final class PmclPluginStoreClient {

    private static final String API = "https://api.github.com";
    private static final int MAX_BODY = 2_000_000;
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    private final DownloadManager downloads;

    public PmclPluginStoreClient(DownloadManager downloads) {
        this.downloads = downloads;
    }

    public StorePage list(String query, int offset, int limit) throws IOException {
        int safeLimit = Math.max(1, Math.min(limit, 50));
        int safeOffset = Math.max(0, offset);
        HttpUrl url = HttpUrl.parse(API + "/search/repositories").newBuilder()
                .addQueryParameter("q", searchQuery(query))
                .addQueryParameter("sort", "stars")
                .addQueryParameter("order", "desc")
                .addQueryParameter("per_page", Integer.toString(safeLimit))
                .addQueryParameter("page", Integer.toString(safeOffset / safeLimit + 1))
                .build();
        return parseSearch(get(url));
    }

    static String searchQuery(String query) {
        String rawQuery = query == null ? "" : query.trim();
        String searchTerms = rawQuery.substring(0, Math.min(256, rawQuery.length()));
        if (searchTerms.isEmpty()) return "topic:pmcl-plugin";
        return searchTerms + " topic:pmcl-plugin in:name,description,readme";
    }

    /** Resolve a selected repository to its newest stable release with a SHA-256-pinned package. */
    public StorePlugin detail(StorePlugin repository) throws IOException {
        if (repository == null || !validRepository(repository.id)) {
            throw new IOException("GitHub 仓库地址无效");
        }
        String[] parts = repository.id.split("/", -1);
        HttpUrl url = HttpUrl.parse(API).newBuilder()
                .addPathSegment("repos")
                .addPathSegment(parts[0])
                .addPathSegment(parts[1])
                .addPathSegment("releases")
                .addQueryParameter("per_page", "100")
                .build();
        StorePlugin resolved = parseReleases(repository, get(url));
        if (resolved == null) {
            throw new NoInstallableReleaseException("没有带有效 SHA-256 的 JAR 或 PPK Release 资产");
        }
        return resolved;
    }

    /**
     * 下载安装包，核对 SHA-256，再交给插件管理器。
     * 签名策略与本地安装相同，这里不放宽。
     */
    public void install(StorePlugin plugin, PluginManager plugins) throws Exception {
        if (plugin == null) throw new IOException("没有可安装的插件");
        String hostError = githubAssetError(plugin.downloadUrl, plugin.id);
        if (hostError != null) throw new IOException(hostError);
        if (plugin.sha256 == null || !SHA256.matcher(plugin.sha256).matches()) {
            throw new IOException("插件缺少 SHA-256");
        }
        if (!"jar".equals(plugin.packageType) && !"ppk".equals(plugin.packageType)) {
            throw new IOException("插件包类型无效");
        }
        String suffix = "ppk".equals(plugin.packageType) ? ".ppk" : ".jar";
        Path temp = Files.createTempFile("pmcl-store-", suffix);
        try {
            downloads.downloadToSsrfChecked(plugin.downloadUrl, temp);
            String actual = sha256(temp);
            if (!actual.equalsIgnoreCase(plugin.sha256)) {
                throw new IOException("SHA-256 不一致");
            }
            if ("ppk".equals(plugin.packageType)) plugins.installFromPackage(temp);
            else plugins.installFromPath(temp);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static StorePage parseSearch(String json) throws IOException {
        JsonObject root = parseObject(json);
        if (!root.has("items") || !root.get("items").isJsonArray()) {
            throw new IOException("GitHub 搜索数据缺少仓库列表");
        }
        JsonArray items = array(root, "items");
        List<StorePlugin> repositories = new ArrayList<>();
        for (JsonElement el : items) {
            if (!el.isJsonObject()) continue;
            JsonObject repo = el.getAsJsonObject();
            String id = text(repo, "full_name");
            if (!validRepository(id)) continue;
            String name = text(repo, "name");
            String description = text(repo, "description");
            JsonObject owner = repo.has("owner") && repo.get("owner").isJsonObject()
                    ? repo.getAsJsonObject("owner") : new JsonObject();
            String homepage = text(repo, "html_url");
            if (githubWebError(homepage) != null) homepage = "";
            repositories.add(new StorePlugin(
                    id, name.isBlank() ? id : name, "", text(owner, "login"),
                    description, description, 0, number(repo, "stargazers_count"),
                    text(repo, "updated_at"), "", homepage, "", "", "", 0
            ));
        }
        return new StorePage((int) Math.min(1000L, number(root, "total_count")), repositories);
    }

    static StorePlugin parseReleases(StorePlugin repository, String json) throws IOException {
        JsonArray releases;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonArray()) throw new IOException("GitHub Release 数据格式无效");
            releases = parsed.getAsJsonArray();
        } catch (RuntimeException e) {
            throw new IOException("GitHub Release 数据格式无效", e);
        }
        for (JsonElement element : releases) {
            if (!element.isJsonObject()) continue;
            JsonObject release = element.getAsJsonObject();
            if (bool(release, "draft") || bool(release, "prerelease")) continue;
            JsonArray assets = array(release, "assets");
            for (JsonElement assetElement : assets) {
                if (!assetElement.isJsonObject()) continue;
                JsonObject asset = assetElement.getAsJsonObject();
                String name = text(asset, "name");
                String lowerName = name.toLowerCase(Locale.ROOT);
                String type = lowerName.endsWith(".ppk") ? "ppk" : lowerName.endsWith(".jar") ? "jar" : "";
                if (type.isEmpty()) continue;
                String digest = text(asset, "digest");
                if (!digest.startsWith("sha256:")) continue;
                String sha = digest.substring("sha256:".length());
                if (!SHA256.matcher(sha).matches()) continue;
                String downloadUrl = text(asset, "url");
                if (githubAssetError(downloadUrl, repository.id) != null) continue;
                return new StorePlugin(
                        repository.id, repository.name, text(release, "tag_name"), repository.author,
                        repository.summary, repository.description, number(asset, "download_count"),
                        repository.stars, text(release, "published_at"), repository.iconUrl,
                        repository.homepage, type, downloadUrl, sha.toLowerCase(Locale.ROOT),
                        number(asset, "size")
                );
            }
        }
        return null;
    }

    /** Returns null only for HTTPS GitHub API URLs without credentials or custom ports. */
    static String githubApiError(String url) {
        if (url == null || url.isBlank()) return "地址为空";
        URL parsed;
        try {
            parsed = new URL(url);
        } catch (Exception e) {
            return "地址无效";
        }
        if (!"https".equalsIgnoreCase(parsed.getProtocol())) return "只接受 https";
        if (parsed.getUserInfo() != null && !parsed.getUserInfo().isBlank()) return "地址不能带账号";
        int port = parsed.getPort();
        if (port != -1 && port != 443) return "端口不被允许";
        String host = parsed.getHost();
        if (host == null) return "地址无效";
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (!"api.github.com".equals(host)) {
            return "请求必须来自 api.github.com";
        }
        return null;
    }

    static String githubAssetError(String url, String repository) {
        String apiError = githubApiError(url);
        if (apiError != null) return apiError;
        if (!validRepository(repository)) return "GitHub 仓库地址无效";
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) return "地址无效";
        String[] parts = repository.split("/", -1);
        List<String> path = parsed.encodedPathSegments();
        if (path.size() != 6 || !"repos".equals(path.get(0))
                || !parts[0].equals(path.get(1)) || !parts[1].equals(path.get(2))
                || !"releases".equals(path.get(3)) || !"assets".equals(path.get(4))
                || path.get(5).isBlank()) {
            return "Release 资产地址与仓库不匹配";
        }
        return null;
    }

    private static String githubWebError(String url) {
        if (url == null || url.isBlank()) return "地址为空";
        URL parsed;
        try {
            parsed = new URL(url);
        } catch (Exception e) {
            return "地址无效";
        }
        if (!"https".equalsIgnoreCase(parsed.getProtocol())) return "只接受 https";
        if (parsed.getUserInfo() != null && !parsed.getUserInfo().isBlank()) return "地址不能带账号";
        if (parsed.getPort() != -1 && parsed.getPort() != 443) return "端口不被允许";
        if (!"github.com".equalsIgnoreCase(parsed.getHost())) return "仓库主页必须来自 github.com";
        return null;
    }

    private static boolean validRepository(String id) {
        if (id == null || !REPOSITORY.matcher(id).matches()) return false;
        String[] parts = id.split("/", -1);
        return !".".equals(parts[0]) && !"..".equals(parts[0])
                && !".".equals(parts[1]) && !"..".equals(parts[1]);
    }

    private String get(HttpUrl url) throws IOException {
        if (url == null) throw new IOException("GitHub API 地址无效");
        String hostError = githubApiError(url.toString());
        if (hostError != null) throw new IOException(hostError);
        String ssrfError = SsrfChecker.validate(url.toString());
        if (ssrfError != null) throw new IOException("SSRF blocked: " + ssrfError);
        OkHttpClient http = downloads.httpClient().newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "PMCL-PluginStore")
                .build();
        try (Response response = http.newCall(request).execute()) {
            ResponseBody body = response.body();
            if (body != null && body.contentLength() > MAX_BODY) throw new IOException("GitHub 响应过大");
            byte[] bytes = body == null ? new byte[0] : body.byteStream().readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) throw new IOException("GitHub 响应过大");
            if (!response.isSuccessful()) {
                if (response.code() == 403) {
                    throw new IOException("GitHub API 请求受限或已达到匿名请求限额，请稍后再试");
                }
                throw new IOException("GitHub API HTTP " + response.code());
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0) digest.update(buf, 0, n);
            }
            byte[] raw = digest.digest();
            StringBuilder hex = new StringBuilder(raw.length * 2);
            for (byte b : raw) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("无法计算 SHA-256", e);
        }
    }

    private static String text(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) return "";
        try {
            return el.getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static JsonObject parseObject(String json) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed.isJsonObject()) return parsed.getAsJsonObject();
        } catch (RuntimeException ignored) {
            // Report one stable API-format error to callers.
        }
        throw new IOException("GitHub 搜索数据格式无效");
    }

    private static JsonArray array(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonArray()
                ? obj.getAsJsonArray(key) : new JsonArray();
    }

    private static long number(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return 0L;
        try {
            return Math.max(0L, obj.get(key).getAsLong());
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private static boolean bool(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return false;
        try {
            return obj.get(key).getAsBoolean();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static final class StorePage {
        public final int total;
        public final List<StorePlugin> plugins;

        public StorePage(int total, List<StorePlugin> plugins) {
            this.total = total;
            this.plugins = plugins;
        }
    }

    public static final class NoInstallableReleaseException extends IOException {
        public NoInstallableReleaseException(String message) {
            super(message);
        }
    }
}
