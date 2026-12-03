package com.pmcl.core.util;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * 轻量级日志分享客户端。
 * <p>
 * 先上传到 mclo.gs，失败后再用 paste.gg。只把可打开的链接交给界面，不返回删除令牌。
 * <p>
 * 网络容错：复用 {@link com.pmcl.core.download.DownloadManager#httpClient()} 的 OkHttpClient，
 * 自动应用用户代理配置。
 */
public final class PastebinClient {

    private static final String PASTE_GG_API = "https://paste.gg/api/accept";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private volatile OkHttpClient http;

    /** 默认构造：自建客户端（无代理） */
    public PastebinClient() {
        this.http = new OkHttpClient.Builder()
                .connectTimeout(java.time.Duration.ofSeconds(15))
                .readTimeout(java.time.Duration.ofSeconds(30))
                .build();
    }

    /** 复用外部 OkHttpClient（推荐）：自动应用代理配置与共享连接池 */
    public PastebinClient(OkHttpClient http) {
        this.http = http;
    }

    public void updateHttpClient(OkHttpClient http) {
        this.http = http;
    }

    /**
     * 异步上传文本到 paste.gg。
     *
     * @param content 日志文本
     * @param name    paste 名称（可为空）
     * @return CompletableFuture，成功时返回 paste URL，失败时异常完成
     */
    public CompletableFuture<String> uploadAsync(String content, String name) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return upload(content, name);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * 同步上传文本到 paste.gg。
     *
     * @param content 日志文本
     * @param name    paste 名称（可为空）
     * @return paste URL（如 https://paste.gg/u/anonymous/...）
     */
    private static final int MAX_UPLOAD_CHARS = 1_500_000; // ~1.5MB 文本，防 OOM

    public String upload(String content, String name) throws IOException {
        String safe = limit(content);
        try {
            return uploadMclo(safe);
        } catch (IOException mclo) {
            try {
                return uploadPasteGg(safe, name);
            } catch (IOException paste) {
                throw new IOException(mclo.getMessage() + "；paste.gg: " + paste.getMessage(), paste);
            }
        }
    }

    /** 优先发到 mclo.gs。只接受它自己的 https 链接。 */
    public String uploadMclo(String content) throws IOException {
        String safe = limit(content);
        JsonObject payload = new JsonObject();
        payload.addProperty("content", safe);
        payload.addProperty("source", "PMCL");
        Request req = new Request.Builder()
                .url("https://api.mclo.gs/1/log")
                .post(RequestBody.create(new Gson().toJson(payload), JSON))
                .header("Accept", "application/json")
                .header("User-Agent", "PMCL-Launcher/1.0")
                .build();
        try (Response resp = http.newCall(req).execute()) {
            String respBody = resp.body() != null ? resp.body().string() : "";
            if (!resp.isSuccessful()) throw new IOException("mclo.gs HTTP " + resp.code());
            String url = mcloUrl(respBody);
            if (url == null) {
                String error = "mclo.gs 没有返回链接";
                try {
                    JsonObject root = JsonParser.parseString(respBody).getAsJsonObject();
                    if (root.has("error") && !root.get("error").isJsonNull()) {
                        error = root.get("error").getAsString();
                    }
                } catch (RuntimeException ignored) {
                }
                throw new IOException(error);
            }
            return url;
        }
    }

    static String mcloUrl(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("success") || !root.get("success").getAsBoolean()) return null;
            if (!root.has("url") || root.get("url").isJsonNull()) return null;
            String url = root.get("url").getAsString();
            java.net.URI uri = java.net.URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
            if (uri.getHost() == null || !uri.getHost().equalsIgnoreCase("mclo.gs")) return null;
            return url;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String limit(String content) {
        if (content == null) content = "";
        String[] lines = content.split("\\R", -1);
        if (lines.length > 25_000) {
            StringBuilder tail = new StringBuilder("...[truncated by PMCL]...\n");
            for (int i = lines.length - 25_000; i < lines.length; i++) {
                tail.append(lines[i]).append('\n');
            }
            content = tail.toString();
        }
        if (content.length() > MAX_UPLOAD_CHARS) {
            content = "...[truncated by PMCL]...\n" + content.substring(content.length() - MAX_UPLOAD_CHARS);
        }
        return content;
    }

    private String uploadPasteGg(String content, String name) throws IOException {
        String safeName = (name == null || name.isBlank()) ? "PMCL Log" : name;
        if (content == null) content = "";
        if (content.length() > MAX_UPLOAD_CHARS) {
            // 保留尾部（崩溃栈通常在文件末尾）
            content = content.substring(content.length() - MAX_UPLOAD_CHARS);
            content = "...[truncated by PMCL]...\n" + content;
        }
        // M55 修复：用 Gson 构建 JSON payload，替代手动转义
        JsonObject payloadObj = new JsonObject();
        payloadObj.addProperty("name", safeName);
        payloadObj.addProperty("visibility", "unlisted");
        JsonObject fileObj = new JsonObject();
        fileObj.addProperty("name", "log.txt");
        JsonObject contentObj = new JsonObject();
        contentObj.addProperty("format", "text");
        contentObj.addProperty("value", content);
        fileObj.add("content", contentObj);
        var filesArray = new com.google.gson.JsonArray();
        filesArray.add(fileObj);
        payloadObj.add("files", filesArray);
        String payload = new Gson().toJson(payloadObj);

        RequestBody body = RequestBody.create(payload, JSON);
        Request req = new Request.Builder()
                .url(PASTE_GG_API)
                .post(body)
                .header("Accept", "application/json")
                .header("User-Agent", "PMCL-Launcher/1.0")
                .build();

        try (Response resp = http.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                throw new IOException("paste.gg HTTP " + resp.code());
            }
            String respBody = resp.body() != null ? resp.body().string() : "";
            // M55 修复：用 Gson 解析响应，替代手动字符串搜索
            String url = extractUrl(respBody);
            if (url == null) {
                throw new IOException("paste.gg 响应解析失败: " + truncate(respBody, 200));
            }
            return url;
        }
    }

    /** 从 paste.gg JSON 响应中提取 result.url 字段（M55: 改用 Gson 解析） */
    private static String extractUrl(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("result") || root.get("result").isJsonNull()) return null;
            JsonObject result = root.getAsJsonObject("result");
            if (!result.has("url") || result.get("url").isJsonNull()) return null;
            String url = result.get("url").getAsString();
            // paste.gg 返回的是相对路径 /u/anonymous/xxx，补全为完整 URL
            if (url.startsWith("/")) {
                return "https://paste.gg" + url;
            }
            // 仅接受 paste.gg 主机，防止响应被篡改时打开钓鱼链接
            try {
                java.net.URI uri = java.net.URI.create(url);
                String host = uri.getHost();
                if (host == null || !host.equalsIgnoreCase("paste.gg")) {
                    return null;
                }
                String scheme = uri.getScheme();
                if (scheme == null || !scheme.equalsIgnoreCase("https")) {
                    return null;
                }
                return url;
            } catch (Exception e) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
