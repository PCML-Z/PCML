package com.pmcl.core.instance;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.auth.Account;
import com.pmcl.core.auth.AuthService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 从 HMCL、PCL、Prism、CurseForge App、Modrinth App 或官方游戏目录搬实例。
 * 只复制存档、模组、配置和服务器列表。微软登录票据不带走，需要在 PMCL 里重新登录。
 */
public final class ForeignLauncherImport {

    private static final Set<String> COPY_DIRS = Set.of(
            "mods", "saves", "config", "resourcepacks", "shaderpacks", "schematics", "screenshots");
    private static final Set<String> COPY_FILES = Set.of(
            "options.txt", "optionsof.txt", "optionsshaders.txt", "servers.dat");
    private static final Set<String> SKIP_DIRS = Set.of(
            "logs", "crash-reports", "cache", ".cache", "downloads", "natives", "debug",
            "assets", "libraries", "versions", "runtime");
    private static final int MAX_VISITS = 4000;

    private ForeignLauncherImport() {}

    /** 本机上常见的启动器数据目录。不存在的路径不会返回。 */
    public static List<Path> suggest(Path home) {
        List<Path> candidates = new ArrayList<>();
        if (home == null) return List.of();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        candidates.add(home.resolve(".minecraft"));
        candidates.add(home.resolve(".hmcl"));
        if (os.contains("mac")) {
            Path app = home.resolve("Library/Application Support");
            candidates.add(app.resolve("minecraft"));
            candidates.add(app.resolve("HMCL"));
            candidates.add(app.resolve("hmcl"));
            candidates.add(app.resolve("PrismLauncher"));
            candidates.add(app.resolve("PrismLauncher/instances"));
            candidates.add(app.resolve("PolyMC"));
            candidates.add(app.resolve("com.modrinth.theseus"));
            candidates.add(app.resolve("com.modrinth.theseus/profiles"));
            candidates.add(home.resolve("Documents/curseforge/minecraft/Instances"));
        } else if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) {
                Path roaming = Path.of(appData);
                candidates.add(roaming.resolve(".minecraft"));
                candidates.add(roaming.resolve("PrismLauncher"));
                candidates.add(roaming.resolve("PrismLauncher/instances"));
                candidates.add(roaming.resolve(".hmcl"));
                candidates.add(roaming.resolve("com.modrinth.theseus"));
                candidates.add(roaming.resolve("com.modrinth.theseus/profiles"));
            }
            candidates.add(home.resolve("curseforge/minecraft/Instances"));
        } else {
            candidates.add(home.resolve(".local/share/PrismLauncher"));
            candidates.add(home.resolve(".local/share/PrismLauncher/instances"));
            candidates.add(home.resolve(".local/share/PolyMC"));
            candidates.add(home.resolve(".local/share/hmcl"));
            candidates.add(home.resolve(".local/share/com.modrinth.theseus"));
            candidates.add(home.resolve(".local/share/com.modrinth.theseus/profiles"));
        }
        List<Path> existing = new ArrayList<>();
        for (Path candidate : candidates) {
            if (candidate != null && Files.isDirectory(candidate) && !existing.contains(candidate)) {
                existing.add(candidate);
            }
        }
        return existing;
    }

    public static List<Found> scan(Path root) {
        Map<String, Found> byDir = new LinkedHashMap<>();
        if (root == null || !Files.isDirectory(root)) return List.of();
        int[] visits = {0};
        consider(root, byDir);
        walk(root, 0, byDir, visits);
        return List.copyOf(byDir.values());
    }

    /** 把选中的实例复制进 PMCL。账号只返回离线账号和皮肤站账号，微软账号只留名字。 */
    public static Result importAll(List<Found> selected, InstanceManager instances) throws IOException {
        List<InstanceInfo> created = new ArrayList<>();
        List<Account> accounts = new ArrayList<>();
        List<String> microsoftNames = new ArrayList<>();
        if (selected == null || instances == null) {
            return new Result(created, accounts, microsoftNames);
        }
        java.util.LinkedHashSet<Path> accountRoots = new java.util.LinkedHashSet<>();
        for (Found found : selected) {
            if (found == null || found.gameDir == null || !Files.isDirectory(found.gameDir)) continue;
            String version = found.gameVersion == null || found.gameVersion.isBlank()
                    ? "unknown" : found.gameVersion;
            InstanceInfo info = instances.createInstance(found.name, version, emptyToNull(found.loader),
                    emptyToNull(found.loaderVersion));
            info.setDescription(found.sourceLabel() + " · " + found.gameDir);
            instances.saveInstanceInfo(info);
            try {
                copyGame(found.gameDir, info.getInstanceDir());
            } catch (IOException e) {
                try {
                    instances.deleteInstance(info.getInstanceId());
                } catch (IOException ignored) {
                }
                throw e;
            }
            created.add(info);
            if (found.accountsRoot != null) {
                accountRoots.add(found.accountsRoot.toAbsolutePath().normalize());
            }
        }
        java.util.LinkedHashSet<String> seenAccounts = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> seenMicrosoft = new java.util.LinkedHashSet<>();
        for (Path root : accountRoots) {
            AccountRead read = readAccounts(root);
            for (Account account : read.accounts) {
                if (seenAccounts.add(account.getType() + "\n" + account.getUuid())) accounts.add(account);
            }
            for (String name : read.microsoftNames) {
                if (seenMicrosoft.add(name)) microsoftNames.add(name);
            }
        }
        return new Result(created, accounts, microsoftNames);
    }

    public static AccountRead readAccounts(Path root) {
        List<Account> accounts = new ArrayList<>();
        List<String> microsoft = new ArrayList<>();
        if (root == null) return new AccountRead(accounts, microsoft);
        for (Path file : List.of(root.resolve("accounts.json"), root.getParent() == null
                ? root.resolve("missing") : root.getParent().resolve("accounts.json"))) {
            if (!Files.isRegularFile(file)) continue;
            parseAccounts(file, accounts, microsoft);
            if (!accounts.isEmpty() || !microsoft.isEmpty()) break;
        }
        return new AccountRead(accounts, microsoft);
    }

    private static void walk(Path dir, int depth, Map<String, Found> out, int[] visits) {
        if (depth > 4 || visits[0] > MAX_VISITS) return;
        List<Path> children;
        try (var stream = Files.list(dir)) {
            children = stream.filter(Files::isDirectory).filter(path -> !Files.isSymbolicLink(path)).toList();
        } catch (IOException e) {
            return;
        }
        for (Path child : children) {
            if (++visits[0] > MAX_VISITS) return;
            String name = child.getFileName().toString();
            if (name.startsWith(".")) continue;
            boolean container = name.equals("versions") || name.equals("instances")
                    || name.equals("Instances") || name.equals("profiles");
            if (SKIP_DIRS.contains(name) && !container) continue;
            consider(child, out);
            if (container || depth < 2) walk(child, depth + 1, out, visits);
        }
    }

    private static void consider(Path dir, Map<String, Found> out) {
        Found found = recognize(dir);
        if (found == null) return;
        String key = found.gameDir.toAbsolutePath().normalize().toString();
        out.putIfAbsent(key, found);
    }

    private static Found recognize(Path dir) {
        if (Files.isRegularFile(dir.resolve("instance.cfg"))) {
            return prism(dir);
        }
        if (Files.isRegularFile(dir.resolve("minecraftinstance.json"))) {
            return curseForge(dir);
        }
        if (Files.isRegularFile(dir.resolve("profile.json"))) {
            Found modrinth = modrinth(dir);
            if (modrinth != null) return modrinth;
        }
        if (Files.isDirectory(dir.resolve("versions")) && hasGameContent(dir)
                && !Files.isRegularFile(dir.resolve("instance.cfg"))) {
            return sharedMinecraft(dir);
        }
        Path versionJson = versionJson(dir);
        boolean isolated = Files.isDirectory(dir.resolve("mods"))
                || Files.isRegularFile(dir.resolve("hmclversion.cfg"))
                || Files.isDirectory(dir.resolve("PCL"));
        if (versionJson != null && isolated) {
            String version = minecraftVersion(versionJson);
            String source = Files.isDirectory(dir.resolve("PCL")) ? "pcl" : "hmcl";
            return new Found(source, dir.getFileName().toString(), version, "", "", dir, dir.getParent());
        }
        return null;
    }

    private static Found prism(Path dir) {
        String name = value(readText(dir.resolve("instance.cfg")), "name");
        if (name.isBlank()) name = dir.getFileName().toString();
        String game = "";
        String loader = "";
        String loaderVersion = "";
        Path pack = dir.resolve("mmc-pack.json");
        if (Files.isRegularFile(pack)) {
            try {
                JsonObject root = JsonParser.parseString(readText(pack)).getAsJsonObject();
                if (root.has("components") && root.get("components").isJsonArray()) {
                    for (JsonElement element : root.getAsJsonArray("components")) {
                        if (!element.isJsonObject()) continue;
                        JsonObject component = element.getAsJsonObject();
                        String uid = text(component, "uid");
                        String version = text(component, "version");
                        if ("net.minecraft".equals(uid)) game = version;
                        else if ("net.fabricmc.fabric-loader".equals(uid)) {
                            loader = "fabric";
                            loaderVersion = version;
                        } else if ("org.quiltmc.quilt-loader".equals(uid)) {
                            loader = "quilt";
                            loaderVersion = version;
                        } else if ("net.neoforged".equals(uid) || "net.neoforged.neoforge".equals(uid)) {
                            loader = "neoforge";
                            loaderVersion = version;
                        } else if ("net.minecraftforge".equals(uid)) {
                            loader = "forge";
                            loaderVersion = version;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        Path gameDir = Files.isDirectory(dir.resolve("minecraft")) ? dir.resolve("minecraft") : dir;
        Path accounts = dir.getParent() == null ? dir : dir.getParent().getParent();
        return new Found("prism", name, game, loader, loaderVersion, gameDir, accounts);
    }

    private static Found curseForge(Path dir) {
        String name = dir.getFileName().toString();
        String game = "";
        String loader = "";
        String loaderVersion = "";
        try {
            JsonObject root = JsonParser.parseString(readText(dir.resolve("minecraftinstance.json"))).getAsJsonObject();
            if (!text(root, "name").isBlank()) name = text(root, "name");
            game = text(root, "gameVersion");
            if (root.has("baseModLoader") && root.get("baseModLoader").isJsonObject()) {
                JsonObject base = root.getAsJsonObject("baseModLoader");
                if (game.isBlank()) game = text(base, "minecraftVersion");
                String loaderName = text(base, "name");
                String[] split = splitLoader(loaderName);
                loader = split[0];
                loaderVersion = split[1];
            }
        } catch (RuntimeException ignored) {
        }
        Path gameDir = Files.isDirectory(dir.resolve("minecraft")) ? dir.resolve("minecraft") : dir;
        return new Found("curseforge", name, game, loader, loaderVersion, gameDir, dir.getParent());
    }

    private static Found modrinth(Path dir) {
        try {
            JsonObject root = JsonParser.parseString(readText(dir.resolve("profile.json"))).getAsJsonObject();
            String game = firstText(root, "game_version", "gameVersion");
            if (game.isBlank() && !root.has("loader") && !root.has("modloader")) return null;
            String name = firstText(root, "name");
            if (name.isBlank()) name = dir.getFileName().toString();
            String loader = firstText(root, "loader", "modloader");
            String loaderVersion = "";
            if (root.has("loader_version") && root.get("loader_version").isJsonPrimitive()) {
                loaderVersion = root.get("loader_version").getAsString();
            } else if (root.has("loader_version") && root.get("loader_version").isJsonObject()) {
                loaderVersion = text(root.getAsJsonObject("loader_version"), "id");
            }
            return new Found("modrinth", name, game, loader, loaderVersion, dir, dir.getParent());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Found sharedMinecraft(Path dir) {
        String version = newestMinecraftVersion(dir.resolve("versions"));
        String source = Files.isRegularFile(dir.resolve("hmcl.json"))
                || Files.isDirectory(dir.getParent() == null ? dir : dir.getParent().resolve(".hmcl"))
                ? "hmcl" : "minecraft";
        return new Found(source, dir.getFileName().toString(), version, "", "", dir, dir);
    }

    private static void copyGame(Path source, Path dest) throws IOException {
        Path sourceAbs = source.toAbsolutePath().normalize();
        Path destAbs = dest.toAbsolutePath().normalize();
        for (String name : COPY_DIRS) {
            Path from = sourceAbs.resolve(name);
            if (Files.isDirectory(from) && !Files.isSymbolicLink(from)) {
                copyTree(from, destAbs.resolve(name));
            }
        }
        for (String name : COPY_FILES) {
            Path from = sourceAbs.resolve(name);
            if (Files.isRegularFile(from) && !Files.isSymbolicLink(from)) {
                Files.copy(from, destAbs.resolve(name));
            }
        }
    }

    private static void copyTree(Path source, Path dest) throws IOException {
        try (var walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                if (Files.isSymbolicLink(path)) continue;
                Path rel = source.relativize(path);
                if (skips(rel)) continue;
                Path target = dest.resolve(rel).normalize();
                if (!target.startsWith(dest.normalize())) {
                    throw new IOException("复制路径越界: " + rel);
                }
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(path)) {
                    if (target.getParent() != null) Files.createDirectories(target.getParent());
                    Files.copy(path, target);
                }
            }
        }
    }

    private static boolean skips(Path rel) {
        for (Path part : rel) {
            if (SKIP_DIRS.contains(part.toString())) return true;
        }
        return false;
    }

    private static void parseAccounts(Path file, List<Account> accounts, List<String> microsoft) {
        String text = readText(file).strip();
        if (text.isEmpty() || (text.charAt(0) != '{' && text.charAt(0) != '[')) return;
        JsonElement root;
        try {
            root = JsonParser.parseString(text);
        } catch (RuntimeException e) {
            return;
        }
        JsonArray list = null;
        if (root.isJsonArray()) list = root.getAsJsonArray();
        else if (root.isJsonObject() && root.getAsJsonObject().has("accounts")
                && root.getAsJsonObject().get("accounts").isJsonArray()) {
            list = root.getAsJsonObject().getAsJsonArray("accounts");
        }
        if (list == null) return;
        AuthService auth = new AuthService();
        for (JsonElement element : list) {
            if (!element.isJsonObject()) continue;
            JsonObject account = element.getAsJsonObject();
            String type = text(account, "type").toLowerCase(Locale.ROOT);
            String username = firstText(account, "username", "name");
            JsonObject profile = account.has("profile") && account.get("profile").isJsonObject()
                    ? account.getAsJsonObject("profile") : null;
            if (username.isBlank() && profile != null) username = text(profile, "name");
            if (type.contains("microsoft") || type.equals("msa")) {
                if (!username.isBlank()) microsoft.add(username);
                continue;
            }
            if (type.contains("offline") || type.isBlank() && text(account, "accessToken").isBlank()
                    && username.isBlank() == false && !account.has("authServerUrl")) {
                if (!username.isBlank() && (type.contains("offline") || type.isBlank())) {
                    accounts.add(auth.offline(username));
                }
                continue;
            }
            String server = firstText(account, "authServerUrl", "server", "apiUrl");
            if ((type.contains("ygg") || type.contains("ely") || type.contains("authlib") || !server.isBlank())
                    && !username.isBlank() && !server.isBlank()) {
                String token = firstText(account, "accessToken", "token");
                String uuid = firstText(account, "uuid");
                if (uuid.isBlank() && profile != null) uuid = text(profile, "id");
                if (uuid.isBlank()) uuid = auth.offline(username).getUuid();
                accounts.add(new Account(username, uuid, token, Account.AccountType.YGGDRASIL,
                        "", "classic", "", server));
            } else if (type.contains("offline") && !username.isBlank()) {
                accounts.add(auth.offline(username));
            }
        }
    }

    private static boolean hasGameContent(Path dir) {
        for (String name : List.of("mods", "saves", "config")) {
            Path child = dir.resolve(name);
            if (!Files.isDirectory(child)) continue;
            try (var stream = Files.list(child)) {
                if (stream.findAny().isPresent()) return true;
            } catch (IOException ignored) {
            }
        }
        return false;
    }

    private static String newestMinecraftVersion(Path versions) {
        if (!Files.isDirectory(versions)) return "";
        try (var stream = Files.list(versions)) {
            return stream.filter(Files::isDirectory)
                    .sorted(Comparator.comparingLong(ForeignLauncherImport::mtime).reversed())
                    .map(ForeignLauncherImport::versionJson)
                    .filter(path -> path != null)
                    .map(ForeignLauncherImport::minecraftVersion)
                    .filter(version -> !version.isBlank())
                    .findFirst()
                    .orElse("");
        } catch (IOException e) {
            return "";
        }
    }

    private static Path versionJson(Path dir) {
        if (dir == null || dir.getFileName() == null) return null;
        Path named = dir.resolve(dir.getFileName().toString() + ".json");
        if (Files.isRegularFile(named)) return named;
        Path plain = dir.resolve("version.json");
        return Files.isRegularFile(plain) ? plain : null;
    }

    private static String minecraftVersion(Path json) {
        try {
            JsonObject root = JsonParser.parseString(readText(json)).getAsJsonObject();
            String inherits = text(root, "inheritsFrom");
            if (looksLikeMinecraft(inherits)) return inherits;
            String id = text(root, "id");
            if (looksLikeMinecraft(id)) return id;
            String client = text(root, "clientVersion");
            if (looksLikeMinecraft(client)) return client;
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    private static boolean looksLikeMinecraft(String value) {
        return value != null && value.matches("\\d+\\.\\d+(?:\\.\\d+)?(?:[-+].*)?");
    }

    private static String[] splitLoader(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String kind = "";
        if (lower.startsWith("neoforge")) kind = "neoforge";
        else if (lower.startsWith("forge")) kind = "forge";
        else if (lower.startsWith("fabric")) kind = "fabric";
        else if (lower.startsWith("quilt")) kind = "quilt";
        int dash = name == null ? -1 : name.indexOf('-');
        String version = dash >= 0 && dash + 1 < name.length() ? name.substring(dash + 1) : "";
        return new String[] {kind, version};
    }

    private static String value(String text, String key) {
        for (String line : text.split("\\R")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            if (line.substring(0, eq).trim().equals(key)) return line.substring(eq + 1).trim();
        }
        return "";
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString().strip();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String firstText(JsonObject object, String... keys) {
        for (String key : keys) {
            String value = text(object, key);
            if (!value.isBlank()) return value;
        }
        return "";
    }

    private static String readText(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > 2_000_000) return "";
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static long mtime(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public static final class Found {
        public final String source;
        public final String name;
        public final String gameVersion;
        public final String loader;
        public final String loaderVersion;
        public final Path gameDir;
        final Path accountsRoot;

        Found(String source, String name, String gameVersion, String loader, String loaderVersion,
              Path gameDir, Path accountsRoot) {
            this.source = source == null ? "" : source;
            this.name = name == null || name.isBlank() ? "Minecraft" : name;
            this.gameVersion = gameVersion == null ? "" : gameVersion;
            this.loader = loader == null ? "" : loader;
            this.loaderVersion = loaderVersion == null ? "" : loaderVersion;
            this.gameDir = gameDir;
            this.accountsRoot = accountsRoot;
        }

        public String sourceLabel() {
            return switch (source) {
                case "prism" -> "Prism";
                case "curseforge" -> "CurseForge";
                case "modrinth" -> "Modrinth";
                case "hmcl" -> "HMCL";
                case "pcl" -> "PCL";
                default -> "Minecraft";
            };
        }
    }

    public static final class AccountRead {
        public final List<Account> accounts;
        public final List<String> microsoftNames;

        AccountRead(List<Account> accounts, List<String> microsoftNames) {
            this.accounts = List.copyOf(accounts);
            this.microsoftNames = List.copyOf(microsoftNames);
        }
    }

    public static final class Result {
        public final List<InstanceInfo> instances;
        public final List<Account> accounts;
        public final List<String> microsoftNames;

        Result(List<InstanceInfo> instances, List<Account> accounts, List<String> microsoftNames) {
            this.instances = List.copyOf(instances);
            this.accounts = List.copyOf(accounts);
            this.microsoftNames = List.copyOf(microsoftNames);
        }
    }
}
