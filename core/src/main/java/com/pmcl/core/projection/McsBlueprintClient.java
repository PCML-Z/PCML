package com.pmcl.core.projection;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * MCS 蓝图站公开读取。列表与搜索不需要密钥。
 * 文档：https://www.mcschematic.top/api
 */
public final class McsBlueprintClient {

    static final String ORIGIN = "https://www.mcschematic.top";
    private static final String API = ORIGIN + "/api/v1";

    private final OkHttpClient http;

    public McsBlueprintClient(OkHttpClient http) {
        this.http = http;
    }

    public ProjectionSearchPage list(String query, String gameVersion, String format, String sort,
                                     int page, int limit) throws IOException {
        HttpUrl.Builder url = HttpUrl.parse(API + "/blueprints").newBuilder();
        url.addQueryParameter("page", Integer.toString(Math.max(1, page)));
        url.addQueryParameter("limit", Integer.toString(Math.max(1, limit)));
        url.addQueryParameter("sort", popular(sort) ? "popular" : "latest");
        if (query != null && !query.isBlank()) url.addQueryParameter("q", query.trim());
        String family = gameFamily(gameVersion);
        if (!family.isEmpty()) url.addQueryParameter("gameVersion", family);
        if (format != null && !format.isBlank()) url.addQueryParameter("format", format.trim());
        String body = get(url.build().toString());
        return parseList(body);
    }

    static ProjectionSearchPage parseList(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonArray items = root.has("items") && root.get("items").isJsonArray()
                ? root.getAsJsonArray("items") : new JsonArray();
        List<ProjectionListing> listings = new ArrayList<>();
        for (JsonElement element : items) {
            if (element.isJsonObject()) listings.add(parseItem(element.getAsJsonObject()));
        }
        int total = root.has("totalCount") && root.get("totalCount").isJsonPrimitive()
                ? root.get("totalCount").getAsInt() : listings.size();
        return new ProjectionSearchPage(listings, total, "");
    }

    private static ProjectionListing parseItem(JsonObject item) {
        String id = text(item, "id");
        JsonObject version = object(item, "currentVersion");
        int number = version != null && version.has("number") ? version.get("number").getAsInt() : 1;
        String format = version == null ? "" : text(version, "sourceFormat");
        String title = text(item, "title");
        String fileName = fileName(title, format);
        String download = API + "/blueprints/" + id + "/versions/" + number + "/download";
        JsonObject game = object(item, "sourceGameVersion");
        JsonObject engagement = object(item, "engagement");
        long downloads = engagement != null && engagement.has("downloadCount")
                ? engagement.get("downloadCount").getAsLong() : 0L;
        return new ProjectionListing(
                "mcs",
                id,
                title,
                firstLine(text(item, "description")),
                authorName(item),
                absolute(text(item, "previewUrl")),
                ORIGIN + "/blueprints/" + text(item, "slug"),
                game == null ? "" : text(game, "release"),
                format,
                downloads,
                0L,
                List.of(new ProjectionFile(fileName, download, 0L))
        );
    }

    static String gameFamily(String version) {
        if (version == null || version.isBlank()) return "";
        String value = version.trim();
        if (value.startsWith("java-") || "bedrock".equals(value) || "unknown".equals(value)) return value;
        String[] parts = value.split("\\.");
        if (parts.length >= 2 && parts[0].chars().allMatch(Character::isDigit)) {
            return "java-" + parts[0] + "." + parts[1];
        }
        return "";
    }

    static String fileName(String title, String format) {
        String base = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (base.isEmpty()) base = "projection";
        if (base.length() > 80) base = base.substring(0, 80);
        String ext = switch (format == null ? "" : format) {
            case "litematica" -> ".litematic";
            case "schem", "worldedit" -> ".schem";
            case "schematic" -> ".schematic";
            default -> ".nbt";
        };
        return base.toLowerCase(java.util.Locale.ROOT).endsWith(ext) ? base : base + ext;
    }

    private static boolean popular(String sort) {
        return "popular".equals(sort) || "downloads".equals(sort);
    }

    private String get(String url) throws IOException {
        Request request = new Request.Builder().url(url).header("Accept", "application/json").get().build();
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("MCS " + response.code());
            }
            return response.body().string();
        }
    }

    private static String absolute(String url) {
        if (url == null || url.isBlank()) return "";
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        if (url.startsWith("/")) return ORIGIN + url;
        return ORIGIN + "/" + url;
    }

    private static String authorName(JsonObject item) {
        JsonObject author = object(item, "author");
        if (author == null) return "";
        String name = text(author, "displayName");
        return name.isEmpty() ? text(author, "name") : name;
    }

    private static String firstLine(String text) {
        int cut = text.indexOf('\n');
        String line = cut < 0 ? text : text.substring(0, cut);
        return line.length() > 180 ? line.substring(0, 180) : line;
    }

    private static JsonObject object(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonObject()) return null;
        return parent.getAsJsonObject(key);
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        return object.get(key).getAsString();
    }
}
