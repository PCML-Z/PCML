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
 * Reden 投影库。搜索接口与 LitematicaSearcher 相同：
 * {@code https://redenmc.com/api/mc-services/litematica/search}。
 */
public final class RedenLitematicaClient {

    static final String ORIGIN = "https://redenmc.com";
    private static final String SEARCH = ORIGIN + "/api/mc-services/litematica/search";

    private final OkHttpClient http;

    public RedenLitematicaClient(OkHttpClient http) {
        this.http = http;
    }

    public ProjectionSearchPage search(String query, int page, int limit) throws IOException {
        int size = Math.max(1, limit);
        HttpUrl url = HttpUrl.parse(SEARCH).newBuilder()
                .addQueryParameter("q", query == null ? "" : query.trim())
                .addQueryParameter("limit", Integer.toString(size))
                .addQueryParameter("offset", Integer.toString(Math.max(0, page) * size))
                .build();
        return parseSearch(get(url.toString()));
    }

    static ProjectionSearchPage parseSearch(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonArray rows = root.has("d") && root.get("d").isJsonArray()
                ? root.getAsJsonArray("d") : new JsonArray();
        List<ProjectionListing> listings = new ArrayList<>();
        for (JsonElement element : rows) {
            if (element.isJsonObject()) listings.add(parseMachine(element.getAsJsonObject()));
        }
        int total = root.has("estimatedTotalHits") && root.get("estimatedTotalHits").isJsonPrimitive()
                ? root.get("estimatedTotalHits").getAsInt() : listings.size();
        return new ProjectionSearchPage(listings, total, "");
    }

    private static ProjectionListing parseMachine(JsonObject machine) {
        List<ProjectionFile> files = new ArrayList<>();
        if (machine.has("attachments") && machine.get("attachments").isJsonArray()) {
            for (JsonElement element : machine.getAsJsonArray("attachments")) {
                if (!element.isJsonObject()) continue;
                JsonObject file = element.getAsJsonObject();
                String url = text(file, "url");
                if (url.isEmpty()) continue;
                files.add(new ProjectionFile(text(file, "name"), absolute(url), longValue(file, "size")));
            }
        }
        String versions = "";
        if (machine.has("versions") && machine.get("versions").isJsonArray()
                && machine.getAsJsonArray("versions").size() > 0) {
            versions = machine.getAsJsonArray("versions").get(0).getAsString();
        }
        String key = text(machine, "key");
        String link = text(machine, "link");
        return new ProjectionListing(
                "reden",
                key,
                text(machine, "name"),
                firstLine(text(machine, "summary").isEmpty() ? text(machine, "description") : text(machine, "summary")),
                authorName(machine),
                absolute(firstNonEmpty(text(machine, "thumbnailUrl"), text(machine, "imageUrl"))),
                link.isEmpty() ? ORIGIN + "/zh_cn/litematica" : absolute(link),
                versions,
                "litematica",
                longValue(machine, "downloads"),
                longValue(machine, "updatedAt"),
                files
        );
    }

    private String get(String url) throws IOException {
        Request request = new Request.Builder().url(url).header("Accept", "application/json").get().build();
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("Reden " + response.code());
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

    private static String authorName(JsonObject machine) {
        if (!machine.has("author") || !machine.get("author").isJsonObject()) return "";
        JsonObject author = machine.getAsJsonObject("author");
        String name = text(author, "name");
        return name.isEmpty() ? text(author, "displayName") : name;
    }

    private static String firstLine(String text) {
        int cut = text.indexOf('\n');
        String line = cut < 0 ? text : text.substring(0, cut);
        return line.length() > 180 ? line.substring(0, 180) : line;
    }

    private static String firstNonEmpty(String a, String b) {
        return a == null || a.isBlank() ? (b == null ? "" : b) : a;
    }

    private static long longValue(JsonObject object, String key) {
        if (!object.has(key) || object.get(key).isJsonNull()) return 0L;
        try {
            return object.get(key).getAsLong();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        return object.get(key).getAsString();
    }
}
