package com.pmcl.ui.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import com.pmcl.core.compliance.DownloadCompliance
import com.pmcl.core.i18n.I18n

/**
 * M29 拆分：多人联机 / 收藏服务器域。
 *
 * 状态字段与 FavoriteServer 保留在 LauncherViewModel（@PublishedApi）。
 */

/** 将偏好中的 ConnectX / EasyTier / 红石联机配置同步到 MultiplayerManager（启动与设置保存时调用） */
fun LauncherViewModel.syncConnectXConfig() {
    core.multiplayer().configureConnectX(
        preferences.getConnectxBinaryPath(),
        preferences.getConnectxServerAddress(),
        preferences.getConnectxServerPort()
    )
    core.multiplayer().configureEasyTierPeer(preferences.getEasytierPeer())
    syncRedstoneConfig()
}

/** 同步 EasyTier 共享节点配置 */
fun LauncherViewModel.syncEasyTierConfig() {
    core.multiplayer().configureEasyTierPeer(preferences.getEasytierPeer())
}

/** 同步红石联机的中继、本机端口和密钥。 */
fun LauncherViewModel.syncRedstoneConfig() {
    core.multiplayer().configureRedstone(
        preferences.getRedstoneRelay(),
        preferences.getRedstoneLocalPort(),
        preferences.getRedstoneMaxPlayers(),
        preferences.getRedstoneApiKey()
    )
}

fun LauncherViewModel.setMpBackend(b: com.pmcl.core.multiplayer.MultiplayerManager.Backend) {
    if (_mpState.value == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTING ||
        _mpState.value == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED) {
        _status.value = I18n.t("status.leave_room_before_switch_backend")
        return
    }
    if (_mpBackend.value == b) return
    val name = when (b) {
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX -> "CONNECTX"
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.EASYTIER -> "EASYTIER"
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA -> "TERRACOTTA"
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE -> "REDSTONE"
    }
    preferences.setMpBackend(name)
    core.multiplayer().setBackend(b)
    _mpBackend.value = b
    val label = when (b) {
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX -> "ConnectX"
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.EASYTIER -> "EasyTier"
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA -> "Terracotta 陶瓦联机"
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE -> "红石联机"
    }
    _status.value = I18n.t("status.mp_backend_switched", label)
}

fun LauncherViewModel.createRoom() {
    val s = _mpState.value
    if (s == com.pmcl.core.multiplayer.MultiplayerManager.State.DOWNLOADING ||
        s == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTING ||
        s == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED) {
        _status.value = I18n.t("status.already_in_room")
        return
    }
    val backend = mpBackend
    _mpState.value = com.pmcl.core.multiplayer.MultiplayerManager.State.DOWNLOADING
    _mpProgress.value = I18n.t("mp.progress.preparing")
    _status.value = when (backend) {
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX -> I18n.t("status.creating_connectx_room")
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA -> I18n.t("status.creating_terracotta_room")
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.EASYTIER -> I18n.t("status.creating_mp_room")
        com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE -> I18n.t("status.creating_redstone_room")
    }
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                when (backend) {
                    com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX -> {
                        val binPath = preferences.getConnectxBinaryPath()
                        val serverAddr = preferences.getConnectxServerAddress()
                        val serverPort = preferences.getConnectxServerPort()
                        core.multiplayer().createRoomConnectX(
                            { msg -> _mpProgress.value = msg },
                            binPath, serverAddr, serverPort
                        ).join()
                    }
                    com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE -> {
                        val detected = detectMinecraftLanPort()
                        val port = if (detected in 1..65535) detected else preferences.getRedstoneLocalPort()
                        if (detected in 1..65535) preferences.setRedstoneLocalPort(detected)
                        var key = preferences.getRedstoneApiKey()
                        if (!com.pmcl.core.multiplayer.RedstoneClient.isApiKey(key)) {
                            key = com.pmcl.core.multiplayer.RedstoneClient.generateApiKey()
                            preferences.setRedstoneApiKey(key)
                        }
                        core.multiplayer().configureRedstone(
                            preferences.getRedstoneRelay(),
                            port,
                            preferences.getRedstoneMaxPlayers(),
                            key
                        )
                        core.multiplayer().createRoom({
                            _mpProgress.value = I18n.t("mp.state.requesting_tunnel")
                            _mpState.value = core.multiplayer().state
                        }, 0).join()
                    }
                    else -> {
                        // Terracotta / EasyTier 都走 createRoom
                        if (backend == com.pmcl.core.multiplayer.MultiplayerManager.Backend.EASYTIER) {
                            syncEasyTierConfig()
                        }
                        val lanPortHint = if (
                            backend == com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA
                        ) {
                            detectMinecraftLanPort()
                        } else {
                            0
                        }
                        core.multiplayer().createRoom({ msg ->
                            _mpProgress.value = msg
                            // 跟随后端状态，避免 UI 一直停在 DOWNLOADING / 「正在连接」
                            _mpState.value = core.multiplayer().state
                        }, lanPortHint).join()
                    }
                }
            }
            refreshMpState()
            val finalState = core.multiplayer().state
            _status.value = when (finalState) {
                com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED -> {
                    val friendWarn = startFriendSubsystemQuiet()
                    rememberCurrentRoom()
                    val base = when (backend) {
                        com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA ->
                            I18n.t("status.room_created_with_code", core.multiplayer().currentRoomCode)
                        com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX ->
                            I18n.t("status.connectx_room_created")
                        com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE ->
                            I18n.t("status.redstone_room_created", core.multiplayer().currentRoomCode)
                        else ->
                            I18n.t("status.room_created_with_vip", core.multiplayer().virtualIp)
                    }
                    if (friendWarn != null) "$base · $friendWarn" else base
                }
                com.pmcl.core.multiplayer.MultiplayerManager.State.FAILED ->
                    I18n.t(
                        "status.create_room_failed",
                        core.multiplayer().lastError.ifBlank { I18n.t("common.unknown") }
                    )
                com.pmcl.core.multiplayer.MultiplayerManager.State.DISCONNECTED -> return@launch
                else -> I18n.t("status.room_started_waiting")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            try { withContext(Dispatchers.IO) { core.multiplayer().leaveRoom() } } catch (_: Throwable) {}
            refreshMpState()
            throw e
        } catch (e: Throwable) {
            _mpState.value = com.pmcl.core.multiplayer.MultiplayerManager.State.FAILED
            _status.value = I18n.t("status.create_room_failed", e.message ?: I18n.t("common.unknown"))
        } finally {
            _mpProgress.value = ""
        }
    }
}

/** 从本次游戏进程日志提取“对局域网开放”后的端口。 */
private fun LauncherViewModel.detectMinecraftLanPort(): Int {
    if (!_gameRunning.value) return 0
    val patterns = listOf(
        Regex("""(?i)Started serving on\s+(\d{1,5})"""),
        Regex("""(?i)Local game hosted on port\s+(\d{1,5})"""),
        Regex("""本地游戏.*?端口\D*(\d{1,5})""")
    )
    for (entry in _gameLogs.value.asReversed()) {
        for (pattern in patterns) {
            val port = pattern.find(entry.text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (port != null && port in 1..65535) return port
        }
    }
    return 0
}

/** 通过邀请码/房间码加入房间 */
fun LauncherViewModel.joinRoom(invitation: String) {
    if (invitation.isBlank()) {
        _status.value = I18n.t("status.enter_room_code_or_invitation")
        return
    }
    val joinState = _mpState.value
    if (joinState == com.pmcl.core.multiplayer.MultiplayerManager.State.DOWNLOADING ||
        joinState == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTING ||
        joinState == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED) {
        _status.value = I18n.t("status.already_in_room")
        return
    }
    val isConnectX = invitation.trim().startsWith("connectx-")
    val isRedstone = mpBackend == com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE
    val isTerracotta = !isRedstone && (invitation.trim().startsWith("U/") ||
        mpBackend == com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA)
    _mpState.value = com.pmcl.core.multiplayer.MultiplayerManager.State.DOWNLOADING
    _mpProgress.value = I18n.t("mp.progress.parsing_code")
    _status.value = I18n.t("status.joining_room")
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                if (isConnectX) {
                    val binPath = preferences.getConnectxBinaryPath()
                    val serverAddr = preferences.getConnectxServerAddress()
                    val serverPort = preferences.getConnectxServerPort()
                    core.multiplayer().joinRoomConnectX(invitation, { msg ->
                        _mpProgress.value = msg
                    }, binPath, serverAddr, serverPort).join()
                } else if (isRedstone) {
                    core.multiplayer().joinRoom(invitation) { msg ->
                        _mpProgress.value = msg
                        _mpState.value = core.multiplayer().state
                    }.join()
                } else {
                    if (!isTerracotta) syncEasyTierConfig()
                    core.multiplayer().joinRoom(invitation) { msg ->
                        _mpProgress.value = msg
                        _mpState.value = core.multiplayer().state
                    }.join()
                }
            }
            refreshMpState()
            val finalState = core.multiplayer().state
            _status.value = when (finalState) {
                com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED -> {
                    val friendWarn = startFriendSubsystemQuiet()
                    rememberCurrentRoom()
                    if (isRedstone) {
                        val endpoint = com.pmcl.core.multiplayer.RedstoneClient.publicEndpoint(
                            core.multiplayer().currentRoomCode
                        )
                        if (endpoint != null) setDirectConnectServer(endpoint.host(), endpoint.port())
                    }
                    val base = when {
                        isRedstone -> I18n.t(
                            "status.redstone_address_saved",
                            core.multiplayer().currentRoomCode
                        )
                        isTerracotta && core.multiplayer().localMcAddr.isNotEmpty() ->
                            I18n.t("status.joined_room_mc_addr", core.multiplayer().localMcAddr)
                        else -> I18n.t("status.joined_room_vip", core.multiplayer().virtualIp)
                    }
                    if (friendWarn != null) "$base · $friendWarn" else base
                }
                com.pmcl.core.multiplayer.MultiplayerManager.State.FAILED ->
                    I18n.t(
                        "status.join_room_failed",
                        core.multiplayer().lastError.ifBlank { I18n.t("common.unknown") }
                    )
                com.pmcl.core.multiplayer.MultiplayerManager.State.DISCONNECTED -> return@launch
                else -> I18n.t("status.connecting_room")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            try { withContext(Dispatchers.IO) { core.multiplayer().leaveRoom() } } catch (_: Throwable) {}
            refreshMpState()
            throw e
        } catch (e: Throwable) {
            _mpState.value = com.pmcl.core.multiplayer.MultiplayerManager.State.FAILED
            _status.value = I18n.t("status.join_room_failed", e.message ?: I18n.t("common.unknown"))
        } finally {
            _mpProgress.value = ""
        }
    }
}

/**
 * 启动好友子系统；失败时返回用户可见警告文案（房间连接本身仍视为成功）。
 */
private suspend fun LauncherViewModel.startFriendSubsystemQuiet(): String? {
    return withContext(Dispatchers.IO) {
        try {
            core.friend()?.start()
            null
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            System.err.println("[LauncherVM] 启动好友系统失败: ${e.message}")
            I18n.t("status.friend_start_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 离开当前房间 */
fun LauncherViewModel.leaveRoom() {
    val redstoneAddress = if (mpBackend == com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE) {
        core.multiplayer().currentRoomCode
    } else {
        ""
    }
    scope.launch {
        try {
            // 好友发现继续开着，离开房间后同一局域网的人还能在添加好友里看到自己。
            withContext(Dispatchers.IO) { core.multiplayer().leaveRoom() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            refreshMpState()
            _status.value = I18n.t("status.leave_room_failed", e.message ?: I18n.t("common.unknown"))
            return@launch
        }
        refreshMpState()
        // core leaveRoom 清理失败时设 FAILED 且不抛异常——不得伪装成「已离开」
        if (core.multiplayer().state == com.pmcl.core.multiplayer.MultiplayerManager.State.FAILED) {
            val err = core.multiplayer().lastError.ifBlank { I18n.t("common.unknown") }
            _status.value = I18n.t("status.leave_room_failed", err)
            return@launch
        }
        _mpInvitation.value = ""
        _mpVirtualIp.value = ""
        _mpLocalMcAddr.value = ""
        val endpoint = com.pmcl.core.multiplayer.RedstoneClient.publicEndpoint(redstoneAddress)
        if (endpoint != null
            && preferences.getGameServerHost() == endpoint.host()
            && preferences.getGameServerPort() == endpoint.port()
        ) {
            preferences.setGameServerHost("")
        }
        val backend = mpBackend
        _status.value = when (backend) {
            com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX ->
                I18n.t("status.left_connectx_room")
            com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE ->
                I18n.t("status.left_redstone_room")
            com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA ->
                I18n.t("status.left_terracotta_room")
            else -> I18n.t("status.left_terracotta_room")
        }
    }
}

/** 把当前房间发给在线好友；离开房间时发空邀请码。 */
fun LauncherViewModel.publishFriendMpSession() {
    val fm = core.friend() ?: return
    val mgr = core.multiplayer()
    if (mgr.state != com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED) {
        fm.publishMultiplayer("", "", "", 0)
        if (pendingNeighborOffer != null &&
            (mgr.state == com.pmcl.core.multiplayer.MultiplayerManager.State.DISCONNECTED ||
                mgr.state == com.pmcl.core.multiplayer.MultiplayerManager.State.FAILED)) {
            fm.publishNeighborJump(null)
            pendingNeighborOffer = null
            pendingNeighborMemory = null
        }
        return
    }
    var host = ""
    var port = 0
    if (mgr.backend == com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE) {
        val endpoint = com.pmcl.core.multiplayer.RedstoneClient.publicEndpoint(mgr.currentRoomCode)
        if (endpoint != null) {
            host = endpoint.host()
            port = endpoint.port()
        }
    } else if (mgr.backend != com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA) {
        host = mgr.virtualIp
        port = detectMinecraftLanPort()
    }
    fm.publishMultiplayer(mgr.backend.name, mgr.generateInvitation(), host, port)
    val offer = pendingNeighborOffer
    if (offer != null) {
        offer.backend = mgr.backend.name
        offer.invitation = mgr.generateInvitation()
        fm.publishNeighborJump(offer)
    }
}

/**
 * 好友界面一键加入：房间码不同则先入房；EasyTier/ConnectX 有虚拟地址时写成启动直连。
 */
fun LauncherViewModel.joinFriendMultiplayer(invitation: String, backend: String, mcHost: String, mcPort: Int) {
    val mgr = core.multiplayer()
    val same = mgr.state == com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED
        && mgr.generateInvitation() == invitation
    if (!same) {
        val target = when (backend) {
            "CONNECTX" -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX
            "EASYTIER" -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.EASYTIER
            "REDSTONE" -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE
            else -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA
        }
        if (mgr.state != com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTING
            && mgr.state != com.pmcl.core.multiplayer.MultiplayerManager.State.DOWNLOADING
            && mgr.state != com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED) {
            setMpBackend(target)
        }
        joinRoom(invitation)
    }
    if (backend != "TERRACOTTA" && mcHost.isNotBlank() && mcPort in 1..65535) {
        setDirectConnectServer(mcHost, mcPort)
    }
}

/** 刷新当前房间状态 / 邀请码 / 虚拟 IP 到 StateFlow */
fun LauncherViewModel.refreshMpState() {
    val mgr = core.multiplayer()
    _mpState.value = mgr.state
    _mpVirtualIp.value = mgr.virtualIp
    _mpInvitation.value = if (mgr.isInRoom) mgr.generateInvitation() else ""
    _mpLocalMcAddr.value = mgr.localMcAddr
    publishFriendMpSession()
}

// ============ 我的房间（房间存档列表） ============

/** 刷新「我的房间」列表 */
fun LauncherViewModel.refreshRooms() {
    _mpRooms.value = core.roomStore().list()
}

/** 创建/加入成功后把当前房间写进存档，重连时可直接一键加入。 */
private fun LauncherViewModel.rememberCurrentRoom() {
    val mgr = core.multiplayer()
    if (!mgr.isInRoom) return
    val backend = mgr.backend.name
    val invite = mgr.generateInvitation()
    val address = if (backend == "REDSTONE") mgr.currentRoomCode else mgr.virtualIp
    runCatching {
        val saved = core.roomStore().remember(
            backend, invite, address, preferences.getRedstoneMaxPlayers(),
            roomDisplayName(backend)
        )
        pendingNeighborMemory?.let { memory ->
            com.pmcl.core.neighbor.NeighborJump.rememberRoom(config.workDir, saved.id, memory)
        }
    }.onFailure {
        System.err.println("[LauncherVM] 保存联机房间失败: ${it.message}")
        _status.value = I18n.t("mp.rooms.unreadable")
    }
    refreshRooms()
}

/** 新建房间的缺省名：后端 + 创建时间；重连同名房间时存档保留用户改过的名字。 */
private fun LauncherViewModel.roomDisplayName(backend: String): String {
    val label = when (backend) {
        "CONNECTX" -> "ConnectX"
        "EASYTIER" -> "EasyTier"
        "REDSTONE" -> I18n.t("mp.redstone")
        else -> I18n.t("mp.terracotta_official")
    }
    val time = java.time.LocalDateTime.now()
        .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    return "$label · $time"
}

/** 从「我的房间」一键加入：先切到房间所属后端，再走普通加入流程。 */
fun LauncherViewModel.joinSavedRoom(room: com.pmcl.core.multiplayer.RoomStore.Room) {
    val mgr = core.multiplayer()
    if (mgr.isInRoom || mgr.isBusy) {
        _status.value = I18n.t("mp.rooms.leave_first")
        return
    }
    val code = room.joinCode.ifBlank { room.address }
    if (code.isBlank()) {
        _status.value = I18n.t("status.enter_room_code_or_invitation")
        return
    }
    setMpBackend(
        when (room.backend) {
            "CONNECTX" -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.CONNECTX
            "EASYTIER" -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.EASYTIER
            "REDSTONE" -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.REDSTONE
            else -> com.pmcl.core.multiplayer.MultiplayerManager.Backend.TERRACOTTA
        }
    )
    joinRoom(code)
}

/** 重命名存档房间 */
fun LauncherViewModel.renameRoom(id: String, name: String) {
    if (name.isBlank()) return
    try {
        core.roomStore().rename(id, name)
    } catch (e: Exception) {
        _status.value = I18n.t("mp.rooms.unreadable")
        return
    }
    refreshRooms()
    _status.value = I18n.t("mp.rooms.renamed")
}

/** 删除存档房间（不影响当前连接） */
fun LauncherViewModel.removeRoom(id: String) {
    val name = core.roomStore().find(id)?.name ?: ""
    try {
        core.roomStore().remove(id)
    } catch (e: Exception) {
        _status.value = I18n.t("mp.rooms.unreadable")
        return
    }
    refreshRooms()
    _status.value = I18n.t("mp.rooms.deleted", name)
}

/** 复制邀请码到系统剪贴板 */
fun LauncherViewModel.copyInvitation() {
    val code = core.multiplayer().generateInvitation()
    if (code.isEmpty()) {
        _status.value = I18n.t("status.no_invitation_to_share")
        return
    }
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                java.awt.Toolkit.getDefaultToolkit()
                    .systemClipboard.setContents(
                        java.awt.datatransfer.StringSelection(code), null
                    )
            }
            _status.value = I18n.t("status.invitation_copied")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("status.copy_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 复制任意文本到系统剪贴板 */
fun LauncherViewModel.copyToClipboard(text: String) {
    if (text.isBlank()) return
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                java.awt.Toolkit.getDefaultToolkit()
                    .systemClipboard.setContents(
                        java.awt.datatransfer.StringSelection(text), null
                    )
            }
            _status.value = I18n.t("status.copied", text)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.copy_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

// ============ 收藏服务器列表 + ping 延迟 ============

/** 加载收藏服务器列表 */
fun LauncherViewModel.loadFavoriteServers() {
    _favoriteServers.value = preferences.getFavoriteServers().map {
        LauncherViewModel.FavoriteServer(
            it[0], it[1], it[2].toIntOrNull() ?: 25565,
            if (it.size > 3) it[3] else ""
        )
    }
}

fun serverStatusKey(host: String, port: Int, token: String = ""): String {
    val id = token.trim()
    if (id.isEmpty()) return "$host:$port"
    return "$host:$port#" + Integer.toHexString(id.hashCode())
}

/** 添加收藏服务器 */
fun LauncherViewModel.addFavoriteServer(name: String, host: String, port: Int, token: String = "") {
    preferences.addFavoriteServer(name, host, port, token)
    loadFavoriteServers()
}

/** 删除收藏服务器 */
fun LauncherViewModel.removeFavoriteServer(index: Int) {
    preferences.removeFavoriteServer(index)
    loadFavoriteServers()
}

/** 将服务器设为直连目标（写入 gameServerHost/Port） */
fun LauncherViewModel.setDirectConnectServer(host: String, port: Int, token: String = "") {
    preferences.setGameServerHost(host)
    preferences.setGameServerPort(port)
    preferences.setGameServerToken(token)
    _status.value = I18n.t("status.direct_connect_server_set", "$host:$port")
}

/**
 * 写入当前实例的 servers.dat，设为启动直连，然后启动游戏。
 * @param save 为 true 时，列表里还没有这台服务器就先收藏。
 */
fun LauncherViewModel.directConnectServer(
    name: String, host: String, port: Int, save: Boolean, token: String = ""
) {
    // 中国大陆网络地址：不再提供服务器连接服务
    if (DownloadCompliance.isServerConnectionRestricted()) {
        _status.value = I18n.t("servers.connection_restricted_notice")
        return
    }
    val address = com.pmcl.core.gamecontent.GameServerList.parse(host, port) ?: run {
        _status.value = I18n.t("servers.bad_address")
        return
    }
    val display = name.trim().ifBlank { address.host }
    if (save && favoriteServers.value.none { it.host.equals(address.host, ignoreCase = true) && it.port == address.port }) {
        addFavoriteServer(display, address.host, address.port, token)
    }
    setDirectConnectServer(address.host, address.port, token)
    val instance = selectedInstanceId.value?.let { id ->
        instances.value.find { it.instanceId == id && it.isLaunchable }
    }
    val gameDir = instance?.instanceDir ?: selectedVersion.value?.let {
        core.profileBuilder().resolveGameDirectory(it)
    }
    scope.launch {
        if (gameDir != null) {
            try {
                withContext(Dispatchers.IO) {
                    com.pmcl.core.gamecontent.GameServerList.add(
                        gameDir, display, address.host, address.port, token)
                }
            } catch (_: Throwable) {
                _status.value = I18n.t("status.server_link_failed")
            }
        }
        if (instance != null) launchInstance(instance.instanceId) else launch()
    }
}

/** ping 单个服务器 */
fun LauncherViewModel.pingServer(host: String, port: Int, token: String = "") {
    val key = serverStatusKey(host, port, token)
    scope.launch {
        try {
            val latency = withContext(Dispatchers.IO) {
                com.pmcl.core.multiplayer.ServerPinger.ping(host, port, 3000, token)
            }
            // 使用 update 原子更新，避免并发 ping 完成时读-改-写丢失更新
            _serverPings.update { it + (key to latency) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            _serverPings.update { it + (key to com.pmcl.core.multiplayer.ServerPinger.UNREACHABLE) }
        }
    }
}

/** 批量 ping 所有收藏服务器 */
fun LauncherViewModel.pingAllServers() {
    val servers = _favoriteServers.value
    scope.launch {
        val semaphore = Semaphore(8)
        coroutineScope {
            servers.forEach { s ->
                launch {
                    semaphore.withPermit {
                        val key = serverStatusKey(s.host, s.port, s.token)
                        try {
                            val latency = withContext(Dispatchers.IO) {
                                com.pmcl.core.multiplayer.ServerPinger.ping(s.host, s.port, 3000, s.token)
                            }
                            _serverPings.update { it + (key to latency) }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            _serverPings.update {
                                it + (key to com.pmcl.core.multiplayer.ServerPinger.UNREACHABLE)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ===== 服务器完整状态 ping（MOTD/在线人数/版本） =====

/** 完整 ping 单个服务器，返回 MOTD/在线人数/版本等完整信息 */
fun LauncherViewModel.pingServerFull(host: String, port: Int, token: String = "") {
    val key = serverStatusKey(host, port, token)
    _pingingServers.update { it + key }
    scope.launch {
        try {
            val status = withContext(Dispatchers.IO) {
                com.pmcl.core.multiplayer.ServerPinger.pingFull(host, port, 3000, token)
            }
            _serverStatuses.update { it + (key to status) }
            // 同步更新延迟 Map，保持与旧 API 兼容
            _serverPings.update { it + (key to status.latency) }
        } catch (e: Throwable) {
            val err = com.pmcl.core.multiplayer.ServerPinger.ServerStatus(
                com.pmcl.core.multiplayer.ServerPinger.UNREACHABLE, "", 0, 0, "", 0, null, e.message)
            _serverStatuses.update { it + (key to err) }
        } finally {
            _pingingServers.update { it - key }
        }
    }
}

/** 批量完整 ping 所有收藏服务器 */
fun LauncherViewModel.pingAllServersFull() {
    val servers = _favoriteServers.value
    scope.launch {
        val semaphore = Semaphore(8)
        coroutineScope {
            servers.forEach { s ->
                launch {
                    semaphore.withPermit {
                        val key = serverStatusKey(s.host, s.port, s.token)
                        _pingingServers.update { it + key }
                        try {
                            val status = withContext(Dispatchers.IO) {
                                com.pmcl.core.multiplayer.ServerPinger.pingFull(s.host, s.port, 3000, s.token)
                            }
                            _serverStatuses.update { it + (key to status) }
                            _serverPings.update { it + (key to status.latency) }
                        } catch (e: Throwable) {
                            val err = com.pmcl.core.multiplayer.ServerPinger.ServerStatus(
                                com.pmcl.core.multiplayer.ServerPinger.UNREACHABLE,
                                "", 0, 0, "", 0, null, e.message)
                            _serverStatuses.update { it + (key to err) }
                        } finally {
                            _pingingServers.update { it - key }
                        }
                    }
                }
            }
        }
    }
}

/** 更新收藏服务器（名称/地址/端口） */
fun LauncherViewModel.updateFavoriteServer(
    index: Int, name: String, host: String, port: Int, token: String = ""
) {
    preferences.updateFavoriteServer(index, name, host, port, token)
    loadFavoriteServers()
}

