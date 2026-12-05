package com.pmcl.core.friend;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.pmcl.core.auth.TokenEncryptor;
import com.pmcl.core.util.FileUtils;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * 好友与聊天记录持久化存储（JSON 文件）。
 * <p>
 * 数据文件：
 * <ul>
 *   <li>{@code friends.json} — 好友列表及其元数据</li>
 *   <li>{@code messages/<identity-id>.json} — 每个好友的聊天记录</li>
 * </ul>
 */
public final class FriendStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_MESSAGES_PER_CONVERSATION = 500;

    private final Path dataDir;
    private final Path friendsFile;
    private final Path messagesDir;
    private final Map<String, FriendEntry> friends = new ConcurrentHashMap<>();
    private final Map<String, GroupEntry> groups = new ConcurrentHashMap<>();
    private final Map<String, List<StoredMessage>> conversations = new ConcurrentHashMap<>();
    private final Path groupsFile;
    /** 对应文件解析失败后为 false，拒绝把空列表写回去。 */
    private boolean friendsWritable = true;
    private boolean groupsWritable = true;
    /** 某条聊天记录解析失败后，禁止用新消息覆盖那个文件。 */
    private final Set<String> blockedConversations = ConcurrentHashMap.newKeySet();

    public FriendStore(Path dataDir) {
        this.dataDir = dataDir;
        this.friendsFile = dataDir.resolve("friends.json");
        this.groupsFile = dataDir.resolve("groups.json");
        this.messagesDir = dataDir.resolve("messages");
    }

    // ---------------------------------------------------------------------------
    // 初始化 & 持久化
    // ---------------------------------------------------------------------------

    /** 从磁盘加载所有数据 */
    public void load() {
        try {
            Files.createDirectories(dataDir);
            Files.createDirectories(messagesDir);
        } catch (IOException e) {
            throw new RuntimeException("无法创建好友存储目录", e);
        }

        // 加载好友列表
        if (Files.exists(friendsFile)) {
            try {
                String json = Files.readString(friendsFile, StandardCharsets.UTF_8);
                Type type = new TypeToken<List<FriendEntry>>() {}.getType();
                List<FriendEntry> entries = GSON.fromJson(json, type);
                if (entries == null) throw new IOException("好友列表无法解析");
                boolean needsResave = false;
                for (FriendEntry entry : entries) {
                        if (entry.identity != null && FriendIdentity.isValid(entry.identity)) {
                            if (entry.authSecret != null && !entry.authSecret.isEmpty()) {
                                if (!TokenEncryptor.isEncrypted(entry.authSecret)) {
                                    needsResave = true;
                                }
                                String plain = TokenEncryptor.decrypt(entry.authSecret);
                                if (TokenEncryptor.isEncrypted(entry.authSecret) && (plain == null || plain.isEmpty())) {
                                    System.err.println("[FriendStore] 好友 authSecret 解密失败，清空: "
                                            + entry.identity);
                                }
                                entry.authSecret = plain != null ? plain : "";
                            }
                            friends.put(entry.identity, entry);
                        }
                }
                friendsWritable = true;
                if (needsResave) {
                    System.err.println("[FriendStore] 迁移 friends.json authSecret 为加密存储");
                    saveFriends();
                }
            } catch (Exception e) {
                friends.clear();
                friendsWritable = false;
                FileUtils.copyCorruptSibling(friendsFile);
                System.err.println("[FriendStore] 好友列表无法解析，已保留原文件: " + e.getMessage());
            }
        }

        loadGroups();

        // 加载聊天记录
        try (var stream = Files.list(messagesDir)) {
            Path[] msgFiles = stream
                    .filter(p -> p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".json"))
                    .toArray(Path[]::new);
            for (Path file : msgFiles) {
                String fileName = file.getFileName().toString();
                if (fileName.startsWith("g-") && fileName.endsWith(".json")) {
                    String hex = fileName.substring(2, fileName.length() - 5);
                    String groupId = groupIdFromHex(hex);
                    if (groupId == null) continue;
                    loadConversationFile(file, groupKey(groupId));
                    continue;
                }
                String fileIdentity = fileName.substring(0, fileName.length() - 5); // 去掉 .json（无连字符）
                // 文件名是无连字符格式，需还原为带连字符的 identity 作为 conversations 的键
                String identity;
                try {
                    identity = FriendIdentity.parse(fileIdentity).toString();
                } catch (IllegalArgumentException e) {
                    System.err.println("[FriendStore] 跳过无效身份的聊天记录文件: " + fileName);
                    continue;
                }
                loadConversationFile(file, identity);
            }
        } catch (IOException e) {
            System.err.println("[FriendStore] 列出聊天记录文件失败: " + e.getMessage());
        }
    }

    /** 保存好友列表（authSecret 经 TokenEncryptor 加密落盘；内存保持明文） */
    public synchronized void saveFriends() {
        if (!friendsWritable) {
            System.err.println("[FriendStore] 好友列表无法解析，拒绝覆盖");
            return;
        }
        try {
            List<FriendEntry> toWrite = new ArrayList<>();
            for (FriendEntry src : friends.values()) {
                FriendEntry copy = copyEntry(src);
                if (copy.authSecret != null && !copy.authSecret.isEmpty()) {
                    String enc = TokenEncryptor.encrypt(copy.authSecret);
                    if (enc.isEmpty()) {
                        throw new IOException("authSecret 加密失败，拒绝明文落盘: " + copy.identity);
                    }
                    copy.authSecret = enc;
                }
                toWrite.add(copy);
            }
            String json = GSON.toJson(toWrite);
            atomicWrite(friendsFile, json);
        } catch (IOException e) {
            System.err.println("[FriendStore] 保存好友列表失败: " + e.getMessage());
        }
    }

    private static FriendEntry copyEntry(FriendEntry src) {
        FriendEntry e = new FriendEntry();
        e.identity = src.identity;
        e.displayName = src.displayName;
        e.lastIp = src.lastIp;
        e.lastPort = src.lastPort;
        e.online = src.online;
        e.addedAt = src.addedAt;
        e.lastSeen = src.lastSeen;
        e.authSecret = src.authSecret;
        e.ed25519Pub = src.ed25519Pub;
        e.x25519Pub = src.x25519Pub;
        return e;
    }

    /** 保存某好友或聊天组的聊天记录 */
    public synchronized void saveMessages(String identity) {
        if (blockedConversations.contains(identity)) {
            System.err.println("[FriendStore] 聊天记录无法解析，拒绝覆盖: " + identity);
            return;
        }
        try {
            List<StoredMessage> msgs = conversations.getOrDefault(identity, Collections.emptyList());
            String json = GSON.toJson(msgs);
            String fileName = identity.startsWith("g:")
                    ? "g-" + identity.substring(2).replace("-", "") + ".json"
                    : identity.replace("-", "") + ".json";
            atomicWrite(messagesDir.resolve(fileName), json);
        } catch (IOException e) {
            System.err.println("[FriendStore] 保存聊天记录失败 (" + identity + "): " + e.getMessage());
        }
    }

    private void loadConversationFile(Path file, String key) {
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Type type = new TypeToken<List<StoredMessage>>() {}.getType();
            List<StoredMessage> msgs = GSON.fromJson(json, type);
            if (msgs == null) throw new IOException("聊天记录无法解析");
            conversations.put(key, new CopyOnWriteArrayList<>(msgs));
            blockedConversations.remove(key);
        } catch (Exception e) {
            conversations.remove(key);
            blockedConversations.add(key);
            FileUtils.copyCorruptSibling(file);
            System.err.println("[FriendStore] 聊天记录无法解析，已保留原文件 (" + key + "): " + e.getMessage());
        }
    }

    private void loadGroups() {
        if (!Files.exists(groupsFile)) return;
        try {
            String json = Files.readString(groupsFile, StandardCharsets.UTF_8);
            Type type = new TypeToken<List<GroupEntry>>() {}.getType();
            List<GroupEntry> entries = GSON.fromJson(json, type);
            if (entries == null) throw new IOException("聊天组无法解析");
            for (GroupEntry entry : entries) {
                if (entry == null || entry.id == null || entry.name == null) continue;
                if (entry.members == null) entry.members = new ArrayList<>();
                groups.put(entry.id, entry);
            }
            groupsWritable = true;
        } catch (Exception e) {
            groups.clear();
            groupsWritable = false;
            FileUtils.copyCorruptSibling(groupsFile);
            System.err.println("[FriendStore] 聊天组无法解析，已保留原文件: " + e.getMessage());
        }
    }

    public synchronized void saveGroups() {
        if (!groupsWritable) {
            System.err.println("[FriendStore] 聊天组无法解析，拒绝覆盖");
            return;
        }
        try {
            String json = GSON.toJson(new ArrayList<>(groups.values()));
            atomicWrite(groupsFile, json);
        } catch (IOException e) {
            System.err.println("[FriendStore] 保存聊天组失败: " + e.getMessage());
        }
    }

    public static String groupKey(String groupId) {
        return "g:" + groupId;
    }

    private static String groupIdFromHex(String hex) {
        if (hex == null || hex.length() != 32) return null;
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-"
                + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20);
    }

    /** 原子写入：先写临时文件，再原子移动覆盖目标文件。移动后加固权限为 0600。 */
    private void atomicWrite(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        // 加固权限：好友数据/聊天记录含隐私信息，限制为 0600
        com.pmcl.core.auth.TokenEncryptor.hardenFilePermissions(target);
    }

    // ---------------------------------------------------------------------------
    // 好友管理
    // ---------------------------------------------------------------------------

    /** 获取全部好友 */
    public List<FriendEntry> getAllFriends() {
        return friends.values().stream()
                .sorted(Comparator.comparing(f -> f.displayName))
                .collect(Collectors.toList());
    }

    /** 获取指定好友 */
    public FriendEntry getFriend(String identity) {
        return friends.get(identity);
    }

    /** 是否已是好友 */
    public boolean isFriend(String identity) {
        return friends.containsKey(identity);
    }

    /** 添加好友 */
    public void addFriend(String identity, String displayName, String ip, int port) {
        if (!friendsWritable) {
            System.err.println("[FriendStore] 好友列表无法解析，拒绝添加");
            return;
        }
        friends.computeIfAbsent(identity, k -> {
            FriendEntry entry = new FriendEntry();
            entry.identity = identity;
            entry.displayName = displayName;
            entry.addedAt = System.currentTimeMillis();
            return entry;
        });
        FriendEntry entry = friends.get(identity);
        if (entry != null) {
            // 不用空值覆盖已有的有效值
            if (ip != null && !ip.isEmpty()) {
                entry.lastIp = ip;
            }
            if (port > 0) {
                entry.lastPort = port;
            }
            entry.lastSeen = System.currentTimeMillis();
        }
        saveFriends();
    }

    /** 用对端报上来的名字替换占位名。空名、过长或带控制字符的不写。 */
    public void setDisplayName(String identity, String displayName) {
        if (identity == null || displayName == null) return;
        String clean = displayName.trim();
        if (clean.isEmpty() || clean.length() > 48) return;
        for (int i = 0; i < clean.length(); i++) {
            if (clean.charAt(i) < 0x20) return;
        }
        FriendEntry entry = friends.get(identity);
        if (entry == null || clean.equals(entry.displayName)) return;
        entry.displayName = clean;
        saveFriends();
    }

    /** 设置/更新与好友共享的握手密钥 */
    public void setAuthSecret(String identity, String secret) {
        if (identity == null || secret == null || secret.isBlank()) return;
        FriendEntry entry = friends.get(identity);
        if (entry == null) return;
        if (secret.equals(entry.authSecret)) return;
        entry.authSecret = secret;
        saveFriends();
    }

    /** 获取与好友共享的握手密钥；无则 null */
    public String getAuthSecret(String identity) {
        FriendEntry entry = friends.get(identity);
        if (entry == null) return null;
        String s = entry.authSecret;
        return (s == null || s.isBlank()) ? null : s;
    }

    /** 保存好友长期公钥（来自邀请 QR / 安全握手） */
    public void setPeerPublicKeys(String identity, byte[] ed25519Pub, byte[] x25519Pub) {
        if (identity == null || ed25519Pub == null || x25519Pub == null) return;
        FriendEntry entry = friends.get(identity);
        if (entry == null) return;
        entry.ed25519Pub = FriendCrypto.b64(ed25519Pub);
        entry.x25519Pub = FriendCrypto.b64(x25519Pub);
        saveFriends();
    }

    public FriendSecureChannel.PeerStaticKeys getPeerStaticKeys(String identity) {
        FriendEntry entry = friends.get(identity);
        if (entry == null) return null;
        if (entry.ed25519Pub == null || entry.x25519Pub == null
                || entry.ed25519Pub.isBlank() || entry.x25519Pub.isBlank()) {
            return null;
        }
        try {
            return new FriendSecureChannel.PeerStaticKeys(
                    FriendCrypto.b64d(entry.ed25519Pub),
                    FriendCrypto.b64d(entry.x25519Pub));
        } catch (Exception e) {
            return null;
        }
    }

    /** 更新好友在线状态，返回状态是否实际变化 */
    public boolean updateOnlineStatus(String identity, boolean online, String ip, int port) {
        FriendEntry entry = friends.get(identity);
        if (entry == null) return false;
        boolean changed = entry.online != online;
        entry.online = online;
        if (online) {
            changed = changed || !Objects.equals(entry.lastIp, ip) || entry.lastPort != port;
            entry.lastIp = ip;
            entry.lastPort = port;
            entry.lastSeen = System.currentTimeMillis();
        }
        if (changed) {
            saveFriends();
        }
        return changed;
    }

    /** 删除好友 */
    public void removeFriend(String identity) {
        if (!friendsWritable) {
            System.err.println("[FriendStore] 好友列表无法解析，拒绝在删除时覆盖");
            return;
        }
        friends.remove(identity);
        conversations.remove(identity);
        saveFriends();
        if (blockedConversations.contains(identity)) {
            System.err.println("[FriendStore] 聊天记录无法解析，未删除原文件: " + identity);
            return;
        }
        try {
            Files.deleteIfExists(messagesDir.resolve(identity.replace("-", "") + ".json"));
        } catch (IOException e) {
            System.err.println("[FriendStore] 删除聊天记录失败 (" + identity + "): " + e.getMessage());
        }
    }

    public List<GroupEntry> getGroups() {
        return groups.values().stream()
                .sorted(Comparator.comparing(g -> g.name != null ? g.name : ""))
                .collect(Collectors.toList());
    }

    public GroupEntry getGroup(String id) {
        return groups.get(id);
    }

    public void putGroup(GroupEntry entry) {
        if (!groupsWritable) {
            System.err.println("[FriendStore] 聊天组无法解析，拒绝添加");
            return;
        }
        if (entry == null || entry.id == null) return;
        groups.put(entry.id, entry);
        saveGroups();
    }

    public void removeGroup(String id) {
        if (!groupsWritable) {
            System.err.println("[FriendStore] 聊天组无法解析，拒绝在删除时覆盖");
            return;
        }
        groups.remove(id);
        String key = groupKey(id);
        conversations.remove(key);
        saveGroups();
        if (blockedConversations.contains(key)) {
            System.err.println("[FriendStore] 聊天组记录无法解析，未删除原文件: " + id);
            return;
        }
        try {
            Files.deleteIfExists(messagesDir.resolve("g-" + id.replace("-", "") + ".json"));
        } catch (IOException e) {
            System.err.println("[FriendStore] 删除聊天组记录失败 (" + id + "): " + e.getMessage());
        }
    }

    /** 好友被删除后，从各个聊天组里去掉这个人。 */
    public void removeMemberFromGroups(String identity) {
        boolean changed = false;
        for (GroupEntry group : groups.values()) {
            if (group.members != null && group.members.remove(identity)) changed = true;
        }
        if (changed) saveGroups();
    }

    /** 重置所有好友为离线状态 */
    public void resetAllOnline() {
        for (FriendEntry entry : friends.values()) {
            entry.online = false;
        }
        saveFriends();
    }

    // ---------------------------------------------------------------------------
    // 消息管理
    // ---------------------------------------------------------------------------

    /** 获取与某好友的聊天记录（按时间排序）。返回新副本，确保 UI 状态能感知变化 */
    public List<StoredMessage> getMessages(String identity) {
        List<StoredMessage> msgs = conversations.get(identity);
        return msgs != null ? new ArrayList<>(msgs) : Collections.emptyList();
    }

    /** 添加一条消息 */
    public synchronized void addMessage(String peerIdentity, String msgId, String text, long timestamp, boolean fromMe) {
        addMessage(peerIdentity, msgId, text, timestamp, fromMe, null, null, null);
    }

    public synchronized void addMessage(String peerIdentity, String msgId, String text, long timestamp,
                                        boolean fromMe, String sender, String senderName) {
        addMessage(peerIdentity, msgId, text, timestamp, fromMe, sender, senderName, null);
    }

    public synchronized void addMessage(String peerIdentity, String msgId, String text, long timestamp,
                                        boolean fromMe, String sender, String senderName, String trackJson) {
        StoredMessage msg = new StoredMessage();
        msg.id = msgId;
        msg.text = text;
        msg.timestamp = timestamp;
        msg.fromMe = fromMe;
        msg.sender = sender;
        msg.senderName = senderName;
        msg.track = trackJson;

        List<StoredMessage> msgs = conversations.computeIfAbsent(peerIdentity, k -> new CopyOnWriteArrayList<>());

        // 消息去重：检查 msgId 是否已存在
        for (StoredMessage existing : msgs) {
            if (msgId != null && msgId.equals(existing.id)) {
                return; // 已存在，不重复添加
            }
        }

        msgs.add(msg);

        // 限制最多 500 条
        if (msgs.size() > MAX_MESSAGES_PER_CONVERSATION) {
            msgs.remove(0);
        }

        saveMessages(peerIdentity);
    }

    // ---------------------------------------------------------------------------
    // 内部类型
    // ---------------------------------------------------------------------------

    /** 好友条目 */
    public static final class FriendEntry {
        public String identity;
        public volatile String displayName;
        public volatile String lastIp;
        public volatile int lastPort;
        public volatile boolean online;
        public volatile long addedAt;
        public volatile long lastSeen;
        /** 与该好友共享的握手 HMAC 密钥（本地由 ECDH 派生，禁止明文上网传输） */
        public volatile String authSecret;
        /** 好友 Ed25519 公钥（SPKI，Base64URL）——带外/邀请交换 */
        public volatile String ed25519Pub;
        /** 好友 X25519 公钥（SPKI，Base64URL）——带外/邀请交换 */
        public volatile String x25519Pub;
    }

    /** 聊天消息 */
    public static final class StoredMessage {
        public String id;
        public String text;
        public long timestamp;
        public boolean fromMe;
        /** 一对一消息为空。聊天组里是发送者身份。 */
        public String sender;
        public String senderName;
        /** 送曲卡片的 JSON。普通文字消息为空。 */
        public String track;
    }

    /** 聊天组。成员是好友身份 ID，包含自己。 */
    public static final class GroupEntry {
        public String id;
        public String name;
        public List<String> members = new ArrayList<>();
        public long createdAt;
    }
}
