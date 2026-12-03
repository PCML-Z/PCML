package com.pmcl.core.realms;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.auth.Account;
import com.pmcl.core.download.DownloadManager;
import com.pmcl.core.util.SsrfChecker;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 用当前微软账号访问玩家自己的 Realms。不保存票据。
 */
public final class RealmsClient {

    private static final String BASE = "https://pc.realms.minecraft.net";
    private final DownloadManager downloads;

    public RealmsClient(DownloadManager downloads) {
        this.downloads = downloads;
    }

    public List<Realm> worlds(Account account, String gameVersion) throws IOException {
        return parseWorlds(call(account, gameVersion, "GET", "/worlds", null));
    }

    public String joinAddress(Account account, long realmId, String gameVersion) throws IOException {
        call(account, gameVersion, "POST", "/mco/tos/agreed", "");
        JsonObject joined = JsonParser.parseString(
                call(account, gameVersion, "GET", "/worlds/v1/" + realmId + "/join/pc", null)).getAsJsonObject();
        String address = text(joined, "address");
        if (address.isBlank()) throw new IOException("Realms 没有返回服务器地址");
        return address;
    }

    public List<Backup> backups(Account account, long realmId, String gameVersion) throws IOException {
        return parseBackups(call(account, gameVersion, "GET", "/worlds/" + realmId + "/backups", null));
    }

    public String backupDownload(Account account, long realmId, int slot, String gameVersion) throws IOException {
        int safeSlot = Math.min(4, Math.max(1, slot));
        JsonObject root = JsonParser.parseString(call(account, gameVersion, "GET",
                "/worlds/" + realmId + "/slot/" + safeSlot + "/download", null)).getAsJsonObject();
        return text(root, "downloadLink");
    }

    public List<Invite> pending(Account account, String gameVersion) throws IOException {
        return parseInvites(call(account, gameVersion, "GET", "/invites/pending", null));
    }

    public void accept(Account account, String invitationId, String gameVersion) throws IOException {
        if (invitationId == null || !invitationId.matches("[0-9]{1,20}")) {
            throw new IOException("邀请无效");
        }
        call(account, gameVersion, "PUT", "/invites/accept/" + invitationId, "");
    }

    public void invite(Account account, long realmId, String name, String uuid, String gameVersion) throws IOException {
        if (name == null || name.isBlank() || uuid == null || !uuid.matches("[0-9a-fA-F-]{32,36}")) {
            throw new IOException("玩家名或 UUID 无效");
        }
        String body = "{\"name\":" + quote(name.strip()) + ",\"uuid\":" + quote(uuid.replace("-", ""))
                + ",\"operator\":false,\"accepted\":false}";
        call(account, gameVersion, "POST", "/invites/" + realmId, body);
    }

    public String lookupUuid(Account account, String name) throws IOException {
        if (name == null || !name.matches("[A-Za-z0-9_]{1,16}")) throw new IOException("玩家名无效");
        String url = "https://api.minecraftservices.com/minecraft/profile/lookup/name/" + name;
        Request request = new Request.Builder().url(url)
                .header("Authorization", "Bearer " + token(account))
                .header("User-Agent", "PMCL/1.0")
                .get().build();
        try (Response response = downloads.httpClient().newCall(request).execute()) {
            String body = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) throw new IOException("找不到玩家 " + name);
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            String id = text(root, "id");
            if (id.isBlank()) throw new IOException("找不到玩家 " + name);
            return id;
        }
    }

    static String cookie(Account account, String gameVersion) {
        String uuid = account.getUuid() == null ? "" : account.getUuid().replace("-", "");
        String user = account.getUsername() == null ? "" : account.getUsername();
        String version = gameVersion == null || gameVersion.isBlank() ? "1.20.1" : gameVersion;
        return "sid=token:" + account.getAccessToken() + ":" + uuid
                + ";user=" + user + ";version=" + version;
    }

    static List<Realm> parseWorlds(String json) {
        List<Realm> worlds = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("servers") || !root.get("servers").isJsonArray()) return worlds;
            for (JsonElement element : root.getAsJsonArray("servers")) {
                if (!element.isJsonObject()) continue;
                JsonObject server = element.getAsJsonObject();
                worlds.add(new Realm(longValue(server, "id"), text(server, "name"), text(server, "owner"),
                        text(server, "motd"), text(server, "state"), bool(server, "expired"),
                        (int) longValue(server, "daysLeft"), (int) longValue(server, "maxPlayers"),
                        (int) longValue(server, "activeSlot")));
            }
        } catch (RuntimeException ignored) {
        }
        return worlds;
    }

    static List<Backup> parseBackups(String json) {
        List<Backup> backups = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("backups") || !root.get("backups").isJsonArray()) return backups;
            for (JsonElement element : root.getAsJsonArray("backups")) {
                if (!element.isJsonObject()) continue;
                JsonObject backup = element.getAsJsonObject();
                String name = "";
                if (backup.has("metadata") && backup.get("metadata").isJsonObject()) {
                    name = text(backup.getAsJsonObject("metadata"), "name");
                }
                backups.add(new Backup(text(backup, "backupId"), name, longValue(backup, "size"),
                        longValue(backup, "lastModifiedDate")));
            }
        } catch (RuntimeException ignored) {
        }
        return backups;
    }

    static List<Invite> parseInvites(String json) {
        List<Invite> invites = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("invites") || !root.get("invites").isJsonArray()) return invites;
            for (JsonElement element : root.getAsJsonArray("invites")) {
                if (!element.isJsonObject()) continue;
                JsonObject invite = element.getAsJsonObject();
                invites.add(new Invite(text(invite, "invitationId"), text(invite, "worldName"),
                        text(invite, "worldOwnerName")));
            }
        } catch (RuntimeException ignored) {
        }
        return invites;
    }

    private String call(Account account, String gameVersion, String method, String path, String body)
            throws IOException {
        token(account);
        String url = BASE + path;
        if (SsrfChecker.validate(url) != null) throw new IOException("拒绝访问该地址");
        RequestBody requestBody = body == null ? null
                : RequestBody.create(body, MediaType.get("application/json; charset=utf-8"));
        Request.Builder builder = new Request.Builder().url(url)
                .header("Cookie", cookie(account, gameVersion))
                .header("User-Agent", "Minecraft/" + (gameVersion == null || gameVersion.isBlank() ? "1.20.1" : gameVersion))
                .header("Accept", "application/json");
        switch (method) {
            case "POST" -> builder.post(requestBody == null
                    ? RequestBody.create(new byte[0], MediaType.get("application/json")) : requestBody);
            case "PUT" -> builder.put(requestBody == null
                    ? RequestBody.create(new byte[0], MediaType.get("application/json")) : requestBody);
            default -> builder.get();
        }
        try (Response response = downloads.httpClient().newCall(builder.build()).execute()) {
            String text = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                if (response.code() == 401) throw new IOException("微软登录已过期，请重新登录");
                throw new IOException("Realms 请求失败 (" + response.code() + ")");
            }
            return text;
        }
    }

    private static String token(Account account) throws IOException {
        if (account == null || account.getType() != Account.AccountType.MICROSOFT
                || account.getAccessToken() == null || account.getAccessToken().isBlank()) {
            throw new IOException("需要已登录的微软账号");
        }
        return account.getAccessToken();
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "") + "\"";
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try { return object.get(key).getAsString(); } catch (RuntimeException e) { return ""; }
    }

    private static long longValue(JsonObject object, String key) {
        try {
            return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsLong() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static boolean bool(JsonObject object, String key) {
        try {
            return object.has(key) && !object.get(key).isJsonNull() && object.get(key).getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static final class Realm {
        public final long id;
        public final String name;
        public final String owner;
        public final String motd;
        public final String state;
        public final boolean expired;
        public final int daysLeft;
        public final int maxPlayers;
        public final int activeSlot;

        Realm(long id, String name, String owner, String motd, String state, boolean expired,
              int daysLeft, int maxPlayers, int activeSlot) {
            this.id = id;
            this.name = name == null || name.isBlank() ? "Realm" : name;
            this.owner = owner == null ? "" : owner;
            this.motd = motd == null ? "" : motd;
            this.state = state == null ? "" : state;
            this.expired = expired;
            this.daysLeft = daysLeft;
            this.maxPlayers = maxPlayers;
            this.activeSlot = activeSlot <= 0 ? 1 : activeSlot;
        }
    }

    public static final class Backup {
        public final String id;
        public final String name;
        public final long size;
        public final long modified;

        Backup(String id, String name, long size, long modified) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.size = size;
            this.modified = modified;
        }
    }

    public static final class Invite {
        public final String id;
        public final String worldName;
        public final String owner;

        Invite(String id, String worldName, String owner) {
            this.id = id == null ? "" : id;
            this.worldName = worldName == null ? "" : worldName;
            this.owner = owner == null ? "" : owner;
        }
    }
}
