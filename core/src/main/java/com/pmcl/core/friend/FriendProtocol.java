package com.pmcl.core.friend;

import com.google.gson.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 好友系统消息协议：JSON 行，经 {@link FriendSecureChannel} AES-GCM 加密后传输。
 * <p>
 * 消息类型：
 * <ul>
 *   <li>{@code discover}    — UDP 广播：声明自己在线（仍为明文发现；连接后全部加密）</li>
 *   <li>{@code msg}         — 一对一聊天消息</li>
 *   <li>{@code group_upsert} — 创建或更新聊天组</li>
 *   <li>{@code group_msg}  — 聊天组消息</li>
 *   <li>{@code group_leave} — 退出聊天组</li>
 *   <li>{@code friend_req}  — 好友请求（携带公钥，不含共享密钥）</li>
 *   <li>{@code friend_ack}  — 好友请求应答</li>
 *   <li>{@code status}      — 在线状态变更</li>
 *   <li>{@code mp_session}  — 当前联机房间（仅已是好友的加密信道）</li>
 *   <li>{@code neighbor_jump} — 比邻跳跃对局卡片（没有存档和 jar）</li>
 *   <li>{@code call_*}      — 通话信令</li>
 * </ul>
 */
public final class FriendProtocol {

    private static final Gson GSON = new GsonBuilder().create();

    /** 最大消息长度（字节），防止 DoS */
    public static final int MAX_MESSAGE_LENGTH = 65536;

    /**
     * 有界读行：按字节读取直到 {@code \n}；忽略 {@code \r}；超过 {@code maxBytes} 立即失败。
     * 避免 {@code BufferedReader.readLine} 先分配整行再校验导致的堆耗尽。
     *
     * @return UTF-8 解码后的一行（不含换行）；EOF 且无内容时返回 null
     */
    public static String readLineBounded(java.io.InputStream in, int maxBytes)
            throws java.io.IOException {
        if (in == null) throw new java.io.IOException("input is null");
        if (maxBytes <= 0) throw new java.io.IOException("maxBytes must be positive");
        java.io.ByteArrayOutputStream buf =
                new java.io.ByteArrayOutputStream(Math.min(256, maxBytes));
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c == '\r') continue;
            if (buf.size() >= maxBytes) {
                throw new java.io.IOException("message exceeds max length " + maxBytes);
            }
            buf.write(c);
        }
        if (c == -1 && buf.size() == 0) return null;
        return buf.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** UDP 广播内容（Ed25519 签名；未签名/验签失败的报文一律忽略） */
    public static final class DiscoverMessage {
        public String type = "discover";
        public String identity;
        public String name;
        public int port;
        /** Ed25519 公钥 Base64URL (SPKI) */
        public String ed;
        /** X25519 公钥 Base64URL (SPKI)。旧报文没有这一项。 */
        public String x;
        /** 签名时间戳（毫秒） */
        public long ts;
        /** Ed25519 签名 Base64URL：PMCL-DISCOVER\\n id\\n name\\n port\\n ts，有 X25519 时再加一行公钥。 */
        public String sig;

        public static DiscoverMessage fromJson(String json) {
            return GSON.fromJson(json, DiscoverMessage.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }

        /** 没有 X25519 的旧报文。 */
        public static byte[] signingPayload(String identity, String name, int port, long ts) {
            return signingPayload(identity, name, port, ts, null);
        }

        /** 带 X25519 时把公钥放进签名，避免被人换掉。 */
        public static byte[] signingPayload(String identity, String name, int port, long ts, String x) {
            String n = name != null ? name : "";
            String body = "PMCL-DISCOVER\n" + identity + "\n" + n + "\n" + port + "\n" + ts;
            if (x != null && !x.isBlank()) body = body + "\n" + x;
            return body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /** 聊天消息 */
    public static final class ChatMessage {
        public String type = "msg";
        public String id;
        public String text;
        public long timestamp;
        /** 发送方身份 ID（用于服务器路径识别来源） */
        public String from;
        /** 发送方显示名称 */
        public String fromName;

        public static ChatMessage fromJson(String json) {
            return GSON.fromJson(json, ChatMessage.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 聊天组创建或成员更新。成员身份只在加密信道里传递。 */
    public static final class GroupUpsert {
        public String type = "group_upsert";
        public String groupId;
        public String name;
        public List<String> members;

        public static GroupUpsert fromJson(String json) {
            return GSON.fromJson(json, GroupUpsert.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 聊天组消息。接收方只认加密信道上的对端，不认报文里的 from。 */
    public static final class GroupMessage {
        public String type = "group_msg";
        public String groupId;
        public String id;
        public String text;
        public long timestamp;
        public String fromName;

        public static GroupMessage fromJson(String json) {
            return GSON.fromJson(json, GroupMessage.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 退出聊天组。 */
    public static final class GroupLeave {
        public String type = "group_leave";
        public String groupId;

        public static GroupLeave fromJson(String json) {
            return GSON.fromJson(json, GroupLeave.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 请求加入聊天组。只发给二维码上的分享者，成员名单仍走加密信道。 */
    public static final class GroupJoin {
        public String type = "group_join";
        public String groupId;

        public static GroupJoin fromJson(String json) {
            return GSON.fromJson(json, GroupJoin.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 分享者对加入请求的回复。status 只取 ok、full、unknown。 */
    public static final class GroupJoinResult {
        public String type = "group_join_result";
        public String groupId;
        public String status;

        public static GroupJoinResult fromJson(String json) {
            return GSON.fromJson(json, GroupJoinResult.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 好友请求 */
    public static final class FriendRequest {
        public String type = "friend_req";
        public String identity;
        public String name;
        /** 发送方的聊天服务器端口 */
        public int port;
        /**
         * @deprecated 禁止在明文/信道中传输共享密钥；保留字段仅为反序列化兼容，发送端必须为 null。
         */
        @Deprecated
        public String authSecret;
        /** 发送方 Ed25519 公钥（Base64URL SPKI） */
        public String ed25519Pub;
        /** 发送方 X25519 公钥（Base64URL SPKI） */
        public String x25519Pub;

        public static FriendRequest fromJson(String json) {
            return GSON.fromJson(json, FriendRequest.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 好友请求应答 */
    public static final class FriendAck {
        public String type = "friend_ack";
        public String identity;
        public String name;
        public boolean accepted;
        /** 发送方的聊天服务器端口 */
        public int port;
        /** @deprecated 见 {@link FriendRequest#authSecret} */
        @Deprecated
        public String authSecret;
        public String ed25519Pub;
        public String x25519Pub;

        public static FriendAck fromJson(String json) {
            return GSON.fromJson(json, FriendAck.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 在线状态 */
    public static final class StatusMessage {
        public String type = "status";
        public boolean online;
        /** 发送方身份 ID（用于服务器路径识别来源） */
        public String from;
        /** 已知在线的好友身份列表（批量同步） */
        public List<String> knownPeers;

        public static StatusMessage fromJson(String json) {
            return GSON.fromJson(json, StatusMessage.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /**
     * 好友当前联机房间。邀请码只走已建立的加密信道。
     * {@code invitation} 为空表示对方已离开房间。
     */
    public static final class MpSession {
        public String type = "mp_session";
        public String from;
        public String backend;
        public String invitation;
        public String mcHost;
        public int mcPort;
        public long ts;

        public static MpSession fromJson(String json) {
            return GSON.fromJson(json, MpSession.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }

        /**
         * 只接受三种后端、有限长度邀请码，以及可直连的非本机地址。
         * 不合法时返回 null；邀请码为空表示离房。
         */
        public static MpSession sanitize(MpSession raw, String fromIdentity) {
            if (raw == null || fromIdentity == null || fromIdentity.isBlank()) return null;
            String inv = raw.invitation == null ? "" : raw.invitation.trim();
            if (inv.length() > 512) return null;
            String backend = raw.backend == null ? "" : raw.backend.trim().toUpperCase(java.util.Locale.ROOT);
            if (!backend.equals("TERRACOTTA") && !backend.equals("EASYTIER") && !backend.equals("CONNECTX")) {
                if (!inv.isEmpty()) return null;
                backend = "";
            }
            String host = raw.mcHost == null ? "" : raw.mcHost.trim();
            int port = raw.mcPort;
            if (!isShareableHost(host) || port < 1 || port > 65535) {
                host = "";
                port = 0;
            }
            MpSession out = new MpSession();
            out.from = fromIdentity;
            out.backend = backend;
            out.invitation = inv;
            out.mcHost = host;
            out.mcPort = port;
            out.ts = System.currentTimeMillis();
            return out;
        }

        /** 拒绝回环、通配和带路径的地址，避免把本机隧道地址当成别人的服务器。 */
        public static boolean isShareableHost(String host) {
            if (host == null || host.isEmpty() || host.length() > 64) return false;
            for (int i = 0; i < host.length(); i++) {
                char c = host.charAt(i);
                if (c <= ' ' || c == '/' || c == '\\' || c == ':' || c == '@') return false;
            }
            String h = host.toLowerCase(java.util.Locale.ROOT);
            if (h.equals("localhost") || h.equals("0.0.0.0") || h.startsWith("127.")) return false;
            return h.matches("[a-z0-9._-]+");
        }
    }

    /** 通话邀请 */
    public static final class CallInvite {
        public String type = "call_invite";
        public String callId;
        public String from;
        public String fromName;
        /** 媒体类型：video / audio / screen */
        public String mediaType;
        /** 发起方的视频 UDP 端口 */
        public int videoPort;

        public static CallInvite fromJson(String json) {
            return GSON.fromJson(json, CallInvite.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 接受通话 */
    public static final class CallAccept {
        public String type = "call_accept";
        public String callId;
        public String from;
        public boolean accept = true;
        /** SDP Offer（信令先于媒体层实现，可能为空字符串） */
        public String sdpOffer;
        /** 接受方的视频 UDP 端口 */
        public int videoPort;

        public static CallAccept fromJson(String json) {
            return GSON.fromJson(json, CallAccept.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 拒绝通话 */
    public static final class CallReject {
        public String type = "call_reject";
        public String callId;
        public String from;
        public String reason;

        public static CallReject fromJson(String json) {
            return GSON.fromJson(json, CallReject.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** 结束通话 */
    public static final class CallEnd {
        public String type = "call_end";
        public String callId;
        public String from;
        public String reason;

        public static CallEnd fromJson(String json) {
            return GSON.fromJson(json, CallEnd.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /** ICE 候选交换 */
    public static final class CallIceCandidate {
        public String type = "call_ice";
        public String callId;
        public String from;
        /** SDP 候选字符串（信令先于媒体层实现，可能为空字符串） */
        public String candidate;
        public int sdpMLineIndex;
        public String sdpMid;
        /** 本地 ICE ufrag（首次发送候选时带上，用于远端设置） */
        public String ufrag;
        /** 本地 ICE password（首次发送候选时带上，用于远端设置） */
        public String pwd;

        public static CallIceCandidate fromJson(String json) {
            return GSON.fromJson(json, CallIceCandidate.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }
    }

    /**
     * 比邻跳跃对局。只描述要玩的版本和模组，不携带存档。
     * {@code world} 为空表示这局已经结束。
     */
    public static final class NeighborJump {
        public String type = "neighbor_jump";
        public String from;
        public String world = "";
        public String folder = "";
        public String game = "";
        public String loader = "";
        public String loaderVersion = "";
        public String versionId = "";
        public String backend = "";
        public String invitation = "";
        public List<Mod> mods = new ArrayList<>();
        public long ts;

        public static NeighborJump fromJson(String json) {
            return GSON.fromJson(json, NeighborJump.class);
        }

        public String toJson() {
            return GSON.toJson(this);
        }

        public static final class Mod {
            public String name = "";
            public String sha1 = "";
            public String url = "";
        }
    }

    /** 提取消息类型 */
    public static String peekType(String json) {
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            JsonElement elem = obj.get("type");
            return elem != null ? elem.getAsString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 将完整 JSON 行包装为消息行（追加换行） */
    public static String toLine(String json) {
        return json + "\n";
    }
}
