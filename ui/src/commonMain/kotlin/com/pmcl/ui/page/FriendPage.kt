package com.pmcl.ui.page
import com.pmcl.ui.widget.PmclLazyColumn
import com.pmcl.ui.widget.islandPageClearance

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.friend.FriendIdentity
import com.pmcl.core.friend.FriendIdentityManager
import com.pmcl.core.friend.FriendManager
import com.pmcl.core.friend.FriendStore
import com.pmcl.core.i18n.I18n
import com.pmcl.ui.animation.InlinePageTitle
import com.pmcl.ui.animation.IslandPage
import com.pmcl.ui.animation.LocalPageTitleProvided
import com.pmcl.ui.navigation.PmclIcons
import com.pmcl.ui.theme.glassCardBorder
import com.pmcl.ui.theme.glassCardColors
import com.pmcl.ui.theme.glassCardElevation
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.addSharedMusicTracks
import com.pmcl.ui.viewmodel.dismissNeighborPlan
import com.pmcl.ui.viewmodel.joinFriendMultiplayer
import com.pmcl.ui.viewmodel.neighborAccept
import com.pmcl.ui.viewmodel.neighborInstall
import com.pmcl.ui.viewmodel.playSharedMusic
import com.pmcl.ui.viewmodel.saveSharedPlaylist
import com.pmcl.ui.viewmodel.sharedMusicTrack
import com.pmcl.ui.widget.IdentityCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import com.pmcl.ui.util.decodeSampledBitmap
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

@Composable
fun FriendPage(vm: LauncherViewModel, sectionId: String = "chat") {
    if (sectionId == "mail") {
        FriendMailPage(Modifier.fillMaxSize().islandPageClearance().padding(16.dp))
        return
    }
    if (sectionId == "server") {
        FriendChatServerPage(vm)
        return
    }
    val friendManager = remember { vm.core.friend() }
    if (friendManager == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(I18n.t("friend.system_unavailable"), style = MaterialTheme.typography.bodyLarge)
        }
        return
    }

    val scope = rememberCoroutineScope()
    var friendSystemState by remember { mutableStateOf(friendManager.state) }
    // 每次状态变化（含账户切换）时重新获取 identityManager 实例
    val identityManager = remember(friendSystemState) { friendManager.identityManager }
    // 账号登录状态：未登录时身份卡片数据留空
    val account by vm.account.collectAsState()
    val hasAccount = account != null

    var friends by remember { mutableStateOf(friendManager.getFriends()) }
    var groups by remember { mutableStateOf(friendManager.groups) }
    var selectedFriendId by remember { mutableStateOf<String?>(null) }
    var selectedGroupId by remember { mutableStateOf<String?>(null) }
    var showCreateGroup by remember { mutableStateOf(false) }
    var shareGroup by remember { mutableStateOf<FriendStore.GroupEntry?>(null) }
    var groupJoinNotice by remember { mutableStateOf<String?>(null) }
    var messages by remember { mutableStateOf<List<FriendStore.StoredMessage>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var addFriendCode by remember { mutableStateOf("") }
    var addFriendError by remember { mutableStateOf<String?>(null) }
    val pendingRequests = remember { mutableStateListOf<FriendManager.PendingRequest>() }
    var mpOffers by remember { mutableStateOf(friendManager.multiplayerSessions) }
    var jumps by remember { mutableStateOf(friendManager.neighborJumps()) }
    val neighborPlan by vm.neighborPlan.collectAsState()

    // 视频通话状态
    var activeCallSession by remember { mutableStateOf<com.pmcl.video.VideoCallSession?>(null) }
    var incomingCall by remember { mutableStateOf<Pair<String, String>?>(null) } // (identity, name)
    var pendingCallerVideoPort by remember { mutableStateOf(0) } // 来电者的视频端口
    var pendingIncomingCallId by remember { mutableStateOf("") }

    // 身份卡片状态
    var cardExpanded by remember { mutableStateOf(false) }
    // 用 identityManager.version 作为 key，账户切换/背景图变化时重新加载
    val identityVersion = identityManager.version
    var bgImagePath by remember(identityVersion) { mutableStateOf(identityManager.backgroundPath) }
    // M46 修复：bgBitmap 仅以 bgImagePath 为 key，外部修改文件内容（路径不变）不会触发重载。
    // 增加 file mtime 作为 key，文件被外部修改后下次重组会重新解码。
    var bgFileMtime by remember(identityVersion) { mutableStateOf(0L) }
    LaunchedEffect(bgImagePath) {
        if (bgImagePath != null) {
            bgFileMtime = withContext(Dispatchers.IO) {
                try { File(bgImagePath).lastModified() } catch (_: Throwable) { 0L }
            }
        } else {
            bgFileMtime = 0L
        }
    }
    val bgBitmap by produceState<ImageBitmap?>(null, bgImagePath, bgFileMtime) {
        if (bgImagePath != null) {
            value = withContext(Dispatchers.IO) {
                try {
                    val file = File(bgImagePath)
                    if (file.exists()) {
                        val bytes = file.readBytes()
                        decodeSampledBitmap(bytes, 512)
                    } else null
                } catch (_: Exception) { null }
            }
        }
    }

    // 选择背景图片（JFileChooser 必须在 EDT 上显示，否则会崩溃）
    val pickBackground: () -> Unit = {
        scope.launch(Dispatchers.IO) {
            var path: String? = null
            try {
                javax.swing.SwingUtilities.invokeAndWait {
                    val chooser = JFileChooser()
                    chooser.dialogTitle = "选择卡片背景图片"
                    chooser.fileFilter = FileNameExtensionFilter("图片文件 (*.png, *.jpg, *.jpeg)", "png", "jpg", "jpeg")
                    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                        path = chooser.selectedFile.absolutePath
                    }
                }
            } catch (e: Exception) {
                System.err.println("[FriendPage] 选择背景图片失败: ${e.message}")
            }
            if (path != null) {
                identityManager.backgroundPath = path
                bgImagePath = path
            }
        }
    }

    // 刷新回调
    val refresh = {
        friends = friendManager.getFriends()
        groups = friendManager.groups
        val key = selectedGroupId?.let { FriendStore.groupKey(it) } ?: selectedFriendId
        if (key != null) {
            messages = friendManager.getMessages(key)
        }
    }

    // 监听事件
    DisposableEffect(friendManager) {
        val listener: (FriendManager.FriendEvent) -> Unit = { event ->
            if (event.type == FriendManager.FriendEvent.Type.STATE_CHANGED) {
                friendSystemState = event.data as? FriendManager.State ?: friendManager.state
            }
            scope.launch {
                when (event.type) {
                    FriendManager.FriendEvent.Type.FRIEND_REQUEST_RECEIVED -> {
                        val request = event.data as? FriendManager.PendingRequest
                        if (request != null) {
                            // 去重：检查是否已存在相同 identity 的请求
                            if (pendingRequests.none { it.identity == request.identity }) {
                                pendingRequests.add(request)
                            }
                        }
                    }
                    FriendManager.FriendEvent.Type.CALL_INVITE_RECEIVED -> {
                        val invite = event.data as? com.pmcl.core.friend.FriendProtocol.CallInvite
                        if (invite != null && activeCallSession == null) {
                            val fromId = invite.from ?: ""
                            if (fromId.isNotEmpty()) {
                                incomingCall = Pair(fromId, invite.fromName?.takeIf { it.isNotEmpty() } ?: fromId)
                                pendingCallerVideoPort = invite.videoPort
                                pendingIncomingCallId = invite.callId ?: ""
                            } else {
                                System.err.println("[FriendPage] CALL_INVITE_RECEIVED 缺少 from")
                            }
                        }
                    }
                    FriendManager.FriendEvent.Type.CALL_ACCEPTED -> {
                        val accept = event.data as? com.pmcl.core.friend.FriendProtocol.CallAccept
                        if (accept != null && activeCallSession != null && accept.videoPort > 0) {
                            activeCallSession?.onRemoteVideoPort(accept.videoPort)
                        }
                        activeCallSession?.startIceNegotiation()
                    }
                    FriendManager.FriendEvent.Type.CALL_REJECTED,
                    FriendManager.FriendEvent.Type.CALL_ENDED -> {
                        activeCallSession?.end()
                        activeCallSession = null
                    }
                    FriendManager.FriendEvent.Type.CALL_ICE_CANDIDATE -> {
                        val ice = event.data as? com.pmcl.core.friend.FriendProtocol.CallIceCandidate
                        if (ice != null && activeCallSession != null) {
                            val candidate = ice.candidate ?: ""
                            if (candidate.isNotEmpty()) {
                                activeCallSession?.addRemoteCandidate(
                                    candidate, ice.ufrag ?: "", ice.pwd ?: "")
                            }
                        }
                    }
                    FriendManager.FriendEvent.Type.FRIEND_REMOVED -> {
                        refresh()
                    }
                    FriendManager.FriendEvent.Type.MP_SESSION,
                    FriendManager.FriendEvent.Type.FRIEND_ONLINE,
                    FriendManager.FriendEvent.Type.FRIEND_OFFLINE -> {
                        mpOffers = friendManager.multiplayerSessions
                        refresh()
                    }
                    FriendManager.FriendEvent.Type.NEIGHBOR_JUMP -> {
                        jumps = friendManager.neighborJumps()
                    }
                    FriendManager.FriendEvent.Type.MESSAGE_RECEIVED -> {
                        val currentId = selectedGroupId?.let { FriendStore.groupKey(it) } ?: selectedFriendId
                        if (currentId != null) {
                            messages = friendManager.getMessages(currentId)
                        }
                    }
                    FriendManager.FriendEvent.Type.GROUP_JOIN_RESULT -> {
                        groupJoinNotice = groupJoinMessage(event.data as? String ?: "unknown")
                        refresh()
                    }
                    else -> {
                        refresh()
                    }
                }
            }
        }
        friendManager.addListener(listener)
        onDispose { friendManager.removeListener(listener) }
    }

    // 视频通话会话生命周期清理：离开页面时强制结束未挂断的通话，
    // 释放 DatagramSocket、ICE 线程、视频编解码线程等原生资源
    DisposableEffect(activeCallSession) {
        val session = activeCallSession
        onDispose {
            if (session != null && session.state != com.pmcl.video.VideoCallSession.State.ENDED) {
                runCatching { session.end() }
            }
        }
    }

    // 默认启动本地网络（进入好友页时自动启动，start() 幂等可安全重复调用）
    LaunchedEffect(Unit) {
        if (friendSystemState != FriendManager.State.RUNNING) {
            withContext(Dispatchers.IO) {
                try { friendManager.start() } catch (e: Exception) {
                    System.err.println("[FriendPage] 自动启动好友网络失败: ${e.message}")
                }
            }
            friendSystemState = friendManager.state
        }
    }

    Column(Modifier.fillMaxSize().islandPageClearance().padding(16.dp)) {
        // 标题栏
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!LocalPageTitleProvided.current) {
                InlinePageTitle(I18n.t("nav.friends"), page = IslandPage.Friends)
            }
            Spacer(Modifier.weight(1f))

            // 清除背景
            if (bgImagePath != null) {
                IconButton(onClick = { bgImagePath = null; identityManager.backgroundPath = null }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.HideImage, I18n.t("friend.clear_background"),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 添加好友按钮
            IconButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Filled.PersonAdd, I18n.t("friend.add_friend"), tint = MaterialTheme.colorScheme.primary)
            }
        }

        groupJoinNotice?.let { notice ->
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(notice, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { groupJoinNotice = null }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Close, I18n.t("common.close"), modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        neighborPlan?.let { plan ->
            NeighborPlanDialog(
                plan = plan,
                friendName = friends.find { it.identity == plan.card.from }?.displayName ?: "",
                onDismiss = { vm.dismissNeighborPlan() },
                onInstall = { vm.neighborInstall(plan.card) }
            )
        }
        if (jumps.isNotEmpty()) {
            NeighborJumpList(
                jumps = jumps,
                friends = friends,
                onOpen = { vm.neighborAccept(it) }
            )
            Spacer(Modifier.height(8.dp))
        }

        if (sectionId == "rooms") {
            FriendRoomsSection(
                offers = mpOffers,
                friends = friends,
                onJoin = { offer ->
                    vm.joinFriendMultiplayer(offer.invitation, offer.backend, offer.mcHost ?: "", offer.mcPort)
                },
                modifier = Modifier.weight(1f)
            )
            return@Column
        }

        if (friends.isEmpty() && pendingRequests.isEmpty()) {
            // 空状态（带身份卡片）
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.PeopleOutline, null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                        Spacer(Modifier.height(8.dp))
                        Text(I18n.t("friend.no_friends"), style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                        Spacer(Modifier.height(4.dp))
                        Text(I18n.t("friend.no_friends_hint"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                    }
                }

                Spacer(Modifier.width(12.dp))

                // 右侧身份卡片
                IdentityCard(
                    identityManager = identityManager,
                    hasAccount = hasAccount,
                    expanded = cardExpanded,
                    onToggleExpand = { cardExpanded = !cardExpanded },
                    backgroundBitmap = bgBitmap,
                    onPickBackground = pickBackground,
                    modifier = Modifier
                        .then(
                            if (cardExpanded) Modifier.weight(2f)
                            else Modifier.width(160.dp)
                        )
                        .fillMaxHeight()
                )
            }
        } else {
            Row(Modifier.fillMaxWidth().weight(1f)) {
                // 左侧：好友列表
                Column(Modifier.width(220.dp).fillMaxHeight()) {
                    if (pendingRequests.isNotEmpty()) {
                        Text(I18n.t("friend.requests"), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 4.dp))
                        pendingRequests.forEach { request ->
                            FriendRequestCard(request,
                                onAccept = {
                                    friendManager.acceptFriendRequest(request)
                                    pendingRequests.remove(request)
                                    refresh()
                                },
                                onReject = {
                                    friendManager.rejectFriendRequest(request)
                                    pendingRequests.remove(request)
                                }
                            )
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(I18n.t("friend.groups"), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f))
                        IconButton(onClick = { showCreateGroup = true }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.GroupAdd, I18n.t("friend.create_group"),
                                modifier = Modifier.size(16.dp))
                        }
                    }
                    Column(Modifier.heightIn(max = 180.dp).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    groups.forEach { group ->
                        GroupListItem(
                            name = group.name ?: group.id,
                            memberCount = group.members?.size ?: 0,
                            selected = selectedGroupId == group.id,
                            onClick = {
                                selectedGroupId = group.id
                                selectedFriendId = null
                                messages = friendManager.getMessages(FriendStore.groupKey(group.id))
                            }
                        )
                    }
                    }
                    if (groups.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    }

                    Text(I18n.t("friend.friends"), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp))

                    PmclLazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        items(friends.toList(), key = { it.identity }) { friend ->
                            FriendListItem(
                                friend = friend,
                                selected = selectedFriendId == friend.identity,
                                onClick = {
                                    selectedFriendId = friend.identity
                                    selectedGroupId = null
                                    messages = friendManager.getMessages(friend.identity)
                                }
                            )
                        }
                    }
                }

                VerticalDivider(Modifier.padding(horizontal = 10.dp))

                // 中间：聊天区（占据主要空间）
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    val activeGroupId = selectedGroupId
                    val activeGroup = groups.find { it.id == activeGroupId }
                    if (activeGroup != null) {
                        ChatView(
                            friendName = activeGroup.name ?: activeGroup.id,
                            friendOnline = false,
                            statusText = I18n.t("friend.group_members")
                                .replace("{0}", (activeGroup.members?.size ?: 0).toString()),
                            showVideo = false,
                            deleteDescription = I18n.t("friend.leave_group"),
                            onShareGroup = { shareGroup = activeGroup },
                            messages = messages,
                            inputText = inputText,
                            onInputChange = { inputText = it },
                            onSend = {
                                if (inputText.isNotBlank()) {
                                    friendManager.sendGroupMessage(activeGroup.id, inputText.trim())
                                    inputText = ""
                                    messages = friendManager.getMessages(FriendStore.groupKey(activeGroup.id))
                                }
                            },
                            onDeleteFriend = {
                                friendManager.leaveGroup(activeGroup.id)
                                selectedGroupId = null
                                refresh()
                            },
                            senderName = { msg -> if (!msg.fromMe) msg.senderName else null }
                        )
                    } else {
                    val activeFriendId = selectedFriendId
                    if (activeFriendId != null) {
                        val selectedFriend = friends.find { it.identity == activeFriendId }
                        ChatView(
                            friendName = selectedFriend?.displayName ?: activeFriendId,
                            friendOnline = selectedFriend?.online ?: false,
                            messages = messages,
                            inputText = inputText,
                            onInputChange = { inputText = it },
                            onSend = {
                                if (inputText.isNotBlank()) {
                                    friendManager.sendMessage(activeFriendId, inputText.trim())
                                    inputText = ""
                                    messages = friendManager.getMessages(activeFriendId)
                                }
                            },
                            onDeleteFriend = {
                                friendManager.removeFriend(activeFriendId)
                                selectedFriendId = null
                                refresh()
                            },
                            onTrack = { share, action ->
                                val tracks = share.tracks.map { sharedMusicTrack(it) }
                                when (action) {
                                    "play" -> vm.playSharedMusic(tracks)
                                    "add" -> {
                                        val added = vm.addSharedMusicTracks(tracks)
                                        if (added >= 0) {
                                            vm._status.value = if (added == 0) I18n.t("friend.track.already")
                                            else I18n.t("friend.track.added", added)
                                        }
                                    }
                                    else -> vm.saveSharedPlaylist(share.playlist ?: "", tracks)
                                }
                            },
                            onVideoCall = {
                                // 发起视频通话
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        com.pmcl.video.VideoCallManager.init()
                                        val friendEntry = selectedFriend
                                        
                                        // 创建视频 socket 并获取端口
                                        val videoSocket = java.net.DatagramSocket()
                                        val videoPort = videoSocket.localPort
                                        
                                        val inviteResult = friendManager.sendCallInvite(activeFriendId, "video", videoPort)
                                        if (inviteResult == null) {
                                            System.err.println("[VideoCall] 无法发送通话邀请：好友无网络地址")
                                            videoSocket.close()
                                            return@withContext
                                        }
                                        val callId = inviteResult
                                        val session = com.pmcl.video.VideoCallSession(
                                            callId, activeFriendId, friendEntry?.displayName ?: "",
                                            true, com.pmcl.video.VideoCallSession.MediaType.AUDIO_VIDEO
                                        )
                                        try {
                                            session.setMediaKey(friendManager.deriveMediaKey(activeFriendId, callId))
                                        } catch (e: Exception) {
                                            System.err.println("[VideoCall] 媒体密钥派生失败: ${e.message}")
                                            videoSocket.close()
                                            session.end()
                                            return@withContext
                                        }
                                        session.addListener(object : com.pmcl.video.VideoCallSession.CallListener {
                                            override fun onStateChanged(state: com.pmcl.video.VideoCallSession.State) {
                                                if (state == com.pmcl.video.VideoCallSession.State.ENDED) {
                                                    activeCallSession = null
                                                }
                                            }
                                            override fun onLocalCandidate(candidateSdp: String, ufrag: String, pwd: String) {
                                                friendManager.sendCallIceCandidate(
                                                    activeFriendId, callId, candidateSdp, 0, "1", ufrag, pwd)
                                            }
                                            override fun onRemoteFrame(frame: java.awt.image.BufferedImage?) {}
                                            override fun onLocalFrame(frame: java.awt.image.BufferedImage?) {}
                                            override fun onVideoPortReady(port: Int) {}
                                            override fun onError(message: String) {
                                                System.err.println("[VideoCall] $message")
                                                activeCallSession = null
                                            }
                                        })
                                        // M47 修复：切换 session 前先结束旧 session，避免资源泄漏（旧 socket/线程未清理）
                                        activeCallSession?.end()
                                        activeCallSession = session
                                        session.attachVideoSocket(videoSocket)
                                        System.out.println("[VideoCall] 通话邀请已发送 callId=$callId -> $activeFriendId")
                                    }
                                }
                            }
                        )
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.AutoMirrored.Filled.Chat, null,
                                    modifier = Modifier.size(56.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
                                Spacer(Modifier.height(12.dp))
                                Text(I18n.t("friend.select_friend_to_chat"),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                            }
                        }
                    }
                    }
                }

                Spacer(Modifier.width(12.dp))

                // 右侧：身份卡片
                IdentityCard(
                    identityManager = identityManager,
                    hasAccount = hasAccount,
                    expanded = cardExpanded,
                    onToggleExpand = { cardExpanded = !cardExpanded },
                    backgroundBitmap = bgBitmap,
                    onPickBackground = pickBackground,
                    modifier = Modifier
                        .then(
                            if (cardExpanded) Modifier.weight(1.5f)
                            else Modifier.width(160.dp)
                        )
                        .fillMaxHeight()
                )
            }
        }
    }

    shareGroup?.let { group ->
        val sharerId = identityManager.identity?.toString()
        if (sharerId != null) {
            GroupShareDialog(group, sharerId, onDismiss = { shareGroup = null })
        }
    }

    if (showCreateGroup) {
        CreateGroupDialog(
            friends = friends,
            onDismiss = { showCreateGroup = false },
            onCreate = { name, ids ->
                val group = friendManager.createGroup(name, ids)
                showCreateGroup = false
                if (group != null) {
                    selectedGroupId = group.id
                    selectedFriendId = null
                    refresh()
                }
            }
        )
    }

    // 添加好友弹窗
    if (showAddDialog) {
        var nearby by remember { mutableStateOf(emptyList<FriendManager.NearbyPeer>()) }
        LaunchedEffect(friendManager) {
            withContext(Dispatchers.IO) { runCatching { friendManager.announcePresence() } }
        }
        LaunchedEffect(friendManager) {
            while (true) {
                nearby = friendManager.nearbyPeers()
                delay(2000)
            }
        }
        AddFriendDialog(
            code = addFriendCode,
            error = addFriendError,
            nearby = nearby,
            onCodeChange = { addFriendCode = it },
            onDismiss = { showAddDialog = false },
            onAddNearby = { peer ->
                friendManager.sendFriendRequest(
                    peer.identity,
                    peer.displayName,
                    peer.ip,
                    peer.port,
                    peer.ed25519,
                    peer.x25519
                )
                addFriendCode = ""
                addFriendError = null
                showAddDialog = false
                refresh()
            },
            onAdd = {
                val share = FriendIdentityManager.parseGroupShare(addFriendCode)
                if (share != null) {
                    val code = friendManager.requestJoinGroup(share.groupId, share.sharerId)
                    if (code == "sent") {
                        addFriendCode = ""
                        addFriendError = null
                        showAddDialog = false
                        groupJoinNotice = groupJoinMessage(code)
                    } else {
                        addFriendError = groupJoinMessage(code)
                    }
                } else {
                    val info = FriendIdentityManager.parseInvite(addFriendCode)
                    if (info != null) {
                        friendManager.sendFriendRequest(
                            info.identity.toString(),
                            info.displayName,
                            "",
                            0,
                            info.ed25519Public,
                            info.x25519Public
                        )
                        addFriendCode = ""
                        addFriendError = null
                        showAddDialog = false
                    } else {
                        addFriendError = I18n.t("friend.invalid_invite_code")
                    }
                }
            },
            onScanStart = {
                scope.launch(Dispatchers.IO) {
                    var selectedFile: java.io.File? = null
                    try {
                        javax.swing.SwingUtilities.invokeAndWait {
                            val chooser = JFileChooser()
                            chooser.dialogTitle = "选择二维码图片"
                            chooser.fileFilter = FileNameExtensionFilter("图片文件 (*.png, *.jpg, *.jpeg, *.bmp, *.gif)", "png", "jpg", "jpeg", "bmp", "gif")
                            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                selectedFile = chooser.selectedFile
                            }
                        }
                    } catch (e: Exception) {
                        System.err.println("[FriendPage] 选择二维码图片失败: ${e.message}")
                    }
                    if (selectedFile != null) {
                        val decoded = FriendIdentityManager.decodeQrCode(selectedFile)
                        if (decoded != null) {
                            val share = FriendIdentityManager.parseGroupShare(decoded)
                            if (share != null) {
                                val code = friendManager.requestJoinGroup(share.groupId, share.sharerId)
                                if (code == "sent") {
                                    addFriendCode = ""
                                    addFriendError = null
                                    showAddDialog = false
                                    groupJoinNotice = groupJoinMessage(code)
                                } else {
                                    addFriendError = groupJoinMessage(code)
                                }
                            } else {
                                val info = FriendIdentityManager.parseInvite(decoded)
                                if (info != null) {
                                    addFriendCode = decoded
                                    addFriendError = null
                                } else {
                                    addFriendError = I18n.t("friend.invalid_image_qr")
                                }
                            }
                        } else {
                            addFriendError = I18n.t("friend.no_qr_in_image")
                        }
                    }
                }
            },
            onScanClipboard = {
                scope.launch(Dispatchers.IO) {
                    try {
                        val clipboard = java.awt.Toolkit.getDefaultToolkit().systemClipboard
                        val contents = clipboard.getContents(null)
                        if (contents != null && contents.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.imageFlavor)) {
                            val img = contents.getTransferData(java.awt.datatransfer.DataFlavor.imageFlavor) as java.awt.Image
                            val bufferedImg = java.awt.image.BufferedImage(
                                img.getWidth(null), img.getHeight(null), java.awt.image.BufferedImage.TYPE_INT_RGB
                            )
                            val g = bufferedImg.createGraphics()
                            g.drawImage(img, 0, 0, null)
                            g.dispose()
                            val decoded = FriendIdentityManager.decodeQrCode(bufferedImg)
                            if (decoded != null) {
                                val share = FriendIdentityManager.parseGroupShare(decoded)
                                if (share != null) {
                                    val code = friendManager.requestJoinGroup(share.groupId, share.sharerId)
                                    if (code == "sent") {
                                        addFriendCode = ""
                                        addFriendError = null
                                        showAddDialog = false
                                        groupJoinNotice = groupJoinMessage(code)
                                    } else {
                                        addFriendError = groupJoinMessage(code)
                                    }
                                } else {
                                    val info = FriendIdentityManager.parseInvite(decoded)
                                    if (info != null) {
                                        addFriendCode = decoded
                                        addFriendError = null
                                    } else {
                                        addFriendError = I18n.t("friend.invalid_clipboard_qr")
                                    }
                                }
                            } else {
                                addFriendError = I18n.t("friend.no_qr_in_clipboard")
                            }
                        } else {
                            addFriendError = I18n.t("friend.no_image_in_clipboard")
                        }
                    } catch (e: Exception) {
                        addFriendError = I18n.t("friend.read_clipboard_failed", e.message ?: "")
                    }
                }
            }
        )
    }

    // 视频通话浮层
    activeCallSession?.let { session ->
        com.pmcl.ui.widget.VideoCallOverlay(
            session = session,
            onEndCall = {
                scope.launch(Dispatchers.IO) {
                    session.end()
                    friendManager.sendCallEnd(session.remoteIdentity, session.callId, I18n.t("friend.user_hangup"))
                    activeCallSession = null
                }
            },
            onToggleMute = { muted -> session.setMute(muted) },
            onToggleCamera = { enabled -> session.setCameraEnabled(enabled) }
        )
    }

    // 来电提示
    incomingCall?.let { (callerId, callerName) ->
        Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            com.pmcl.ui.widget.IncomingCallCard(
                callerName = callerName,
                onAccept = {
                    scope.launch(Dispatchers.IO) {
                        com.pmcl.video.VideoCallManager.init()
                        val callId = pendingIncomingCallId.ifEmpty { java.util.UUID.randomUUID().toString() }
                        val callerPort = pendingCallerVideoPort
                        
                        val session = com.pmcl.video.VideoCallSession(
                            callId, callerId, callerName,
                            false, com.pmcl.video.VideoCallSession.MediaType.AUDIO_VIDEO
                        )
                        try {
                            session.setMediaKey(friendManager.deriveMediaKey(callerId, callId))
                        } catch (e: Exception) {
                            System.err.println("[VideoCall] 媒体密钥派生失败: ${e.message}")
                            incomingCall = null
                            return@launch
                        }
                        
                        // 创建视频 socket
                        val videoSocket = java.net.DatagramSocket()
                        val videoPort = videoSocket.localPort
                        session.attachVideoSocket(videoSocket)

                        // 设置远端视频端口
                        if (callerPort > 0) {
                            session.onRemoteVideoPort(callerPort)
                        }
                        
                        session.addListener(object : com.pmcl.video.VideoCallSession.CallListener {
                            override fun onStateChanged(state: com.pmcl.video.VideoCallSession.State) {
                                if (state == com.pmcl.video.VideoCallSession.State.ENDED) {
                                    activeCallSession = null
                                }
                            }
                            override fun onLocalCandidate(candidateSdp: String, ufrag: String, pwd: String) {
                                friendManager.sendCallIceCandidate(callerId, callId, candidateSdp, 0, "1", ufrag, pwd)
                            }
                            override fun onRemoteFrame(frame: java.awt.image.BufferedImage?) {}
                            override fun onLocalFrame(frame: java.awt.image.BufferedImage?) {}
                            override fun onVideoPortReady(port: Int) {}
                            override fun onError(message: String) {
                                System.err.println("[VideoCall] $message")
                                activeCallSession = null
                            }
                        })
                                        // M47 修复：切换 session 前先结束旧 session，避免资源泄漏
                                        activeCallSession?.end()
                                        activeCallSession = session
                                        friendManager.sendCallAccept(callerId, callId, "", videoPort)
                        incomingCall = null
                        session.startIceNegotiation()
                    }
                },
                onReject = {
                    scope.launch(Dispatchers.IO) {
                        friendManager.sendCallReject(callerId, "", I18n.t("friend.call_rejected"))
                        incomingCall = null
                    }
                }
            )
        }
    }
}

@Composable
private fun NeighborJumpList(
    jumps: List<com.pmcl.core.friend.FriendProtocol.NeighborJump>,
    friends: List<FriendStore.FriendEntry>,
    onOpen: (com.pmcl.core.friend.FriendProtocol.NeighborJump) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        jumps.forEach { jump ->
            val name = friends.find { it.identity == jump.from }?.displayName ?: jump.from?.take(8).orEmpty()
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(I18n.t("friend.neighbor.card", name, jump.world),
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOf(jump.game, jump.loader).filter { !it.isNullOrBlank() }.joinToString(" "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(onClick = { onOpen(jump) }) {
                        Text(I18n.t("friend.neighbor.name"))
                    }
                }
            }
        }
    }
}

@Composable
private fun NeighborPlanDialog(
    plan: com.pmcl.ui.viewmodel.NeighborPlan,
    friendName: String,
    onDismiss: () -> Unit,
    onInstall: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("friend.neighbor.name")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(I18n.t("friend.neighbor.mismatch", friendName, plan.card.world))
                if (plan.missing.isNotEmpty()) {
                    Text(plan.missing.joinToString("\n") { it.name },
                        style = MaterialTheme.typography.labelSmall, maxLines = 8,
                        overflow = TextOverflow.Ellipsis)
                }
                if (plan.manualNames.isNotEmpty()) {
                    Text(I18n.t("friend.neighbor.manual", plan.manualNames.size),
                        style = MaterialTheme.typography.labelSmall)
                }
                if (!plan.versionReady) {
                    Text(I18n.t("friend.neighbor.need_version", plan.card.game))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onInstall,
                enabled = plan.versionReady && plan.missing.isNotEmpty()
            ) { Text(I18n.t("friend.neighbor.install")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}

// =============================================================================
// 好友联机：一键加入对方房间
// =============================================================================

@Composable
private fun FriendRoomsSection(
    offers: List<com.pmcl.core.friend.FriendProtocol.MpSession>,
    friends: List<FriendStore.FriendEntry>,
    onJoin: (com.pmcl.core.friend.FriendProtocol.MpSession) -> Unit,
    modifier: Modifier = Modifier
) {
    PmclLazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(offers, key = { it.from }) { offer ->
            val name = friends.find { it.identity == offer.from }?.displayName ?: offer.from.take(8)
            val backendLabel = when (offer.backend) {
                "TERRACOTTA" -> I18n.t("mp.terracotta_official")
                "EASYTIER" -> "EasyTier"
                "CONNECTX" -> "ConnectX"
                else -> offer.backend
            }
            val detail = if (!offer.mcHost.isNullOrBlank() && offer.mcPort > 0) {
                "$backendLabel · ${offer.mcHost}:${offer.mcPort}"
            } else {
                backendLabel
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(detail, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(onClick = { onJoin(offer) }) {
                        Text(I18n.t("friend.mp.join"))
                    }
                }
            }
        }
    }
}

// =============================================================================
// 好友列表项
// =============================================================================

@Composable
private fun FriendListItem(
    friend: FriendStore.FriendEntry,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            // 头像 + 在线状态角标
            Box(contentAlignment = Alignment.BottomEnd) {
                Surface(
                    modifier = Modifier.size(38.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = friend.displayName.take(1).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
                // 在线状态小圆点叠加在头像右下角
                Surface(
                    modifier = Modifier.size(11.dp),
                    shape = CircleShape,
                    color = if (friend.online) Color(0xFF4CAF50) else Color(0xFFBDBDBD),
                    border = androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.surface)
                ) {}
            }

            Spacer(Modifier.width(10.dp))

            Column(Modifier.weight(1f)) {
                Text(friend.displayName, style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (friend.online) I18n.t("friend.online") else I18n.t("friend.offline"),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (friend.online) Color(0xFF4CAF50)
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// =============================================================================
// 好友请求卡片
// =============================================================================

@Composable
private fun FriendRequestCard(
    request: FriendManager.PendingRequest,
    onAccept: () -> Unit,
    onReject: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).glassCardBorder(),
        colors = glassCardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        elevation = glassCardElevation(),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            // 头像首字母
            Surface(
                modifier = Modifier.size(32.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        request.displayName.take(1).uppercase(),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(request.displayName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    request.identity.toString().take(13) + "...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.6f),
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onAccept, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Filled.Check, I18n.t("friend.accept"),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = onReject, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Filled.Close, I18n.t("friend.reject"),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

// =============================================================================
// 聊天视图
// =============================================================================

@Composable
private fun ChatView(
    friendName: String,
    friendOnline: Boolean,
    messages: List<FriendStore.StoredMessage>,
    inputText: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onDeleteFriend: () -> Unit,
    onVideoCall: () -> Unit = {},
    onTrack: (com.pmcl.core.friend.FriendProtocol.TrackShare, String) -> Unit = { _, _ -> },
    statusText: String? = null,
    showVideo: Boolean = true,
    deleteDescription: String = I18n.t("friend.remove_friend"),
    senderName: (FriendStore.StoredMessage) -> String? = { null },
    onShareGroup: (() -> Unit)? = null
) {
    val listState = rememberLazyListState()
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val canSend = inputText.isNotBlank()

    Column(Modifier.fillMaxSize()) {
        // 聊天头部：好友信息 + 操作
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        friendName.take(1).uppercase(),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(friendName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    statusText ?: if (friendOnline) I18n.t("friend.online") else I18n.t("friend.offline"),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (statusText == null && friendOnline) Color(0xFF4CAF50)
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
            if (onShareGroup != null) {
                IconButton(onClick = onShareGroup, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.QrCode2, I18n.t("friend.group_share"),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (showVideo) {
            IconButton(onClick = onVideoCall, modifier = Modifier.size(32.dp), enabled = friendOnline) {
                Icon(Icons.Filled.Videocam, I18n.t("friend.video_call"),
                    modifier = Modifier.size(18.dp),
                    tint = if (friendOnline) MaterialTheme.colorScheme.primary
                           else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
            }
            }
            IconButton(onClick = onDeleteFriend, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.PersonRemove, deleteDescription,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f))
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))

        // 消息列表
        PmclLazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
        ) {
            items(messages.toList(), key = { it.id }) { msg ->
                MessageBubble(
                    text = msg.text,
                    trackJson = msg.track,
                    time = timeFormat.format(Date(msg.timestamp)),
                    fromMe = msg.fromMe,
                    sender = senderName(msg),
                    onTrack = onTrack,
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(250, easing = FastOutSlowInEasing),
                        placementSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                )
            }
        }

        LaunchedEffect(messages.size) {
            if (messages.isNotEmpty()) {
                listState.animateScrollToItem(messages.size - 1)
            }
        }

        // 统一输入区：圆角容器包裹输入框 + 发送按钮
        Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ) {
            Row(
                Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = onInputChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(I18n.t("friend.input_message_placeholder"), style = MaterialTheme.typography.bodyMedium) },
                    singleLine = false,
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent
                    )
                )
                Spacer(Modifier.width(4.dp))
                SendButton(canSend = canSend, onClick = onSend)
            }
        }
    }
}

// =============================================================================
// 发送按钮（带按压缩放动画）
// =============================================================================

@Composable
private fun SendButton(canSend: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && canSend) 0.82f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessHigh),
        label = "sendScale"
    )

    Surface(
        modifier = Modifier.size(38.dp).clip(CircleShape)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = canSend,
                onClick = onClick
            ),
        shape = CircleShape,
        color = if (canSend) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surface
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                Icons.AutoMirrored.Filled.Send, I18n.t("friend.send"),
                modifier = Modifier.size(18.dp),
                tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                       else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
            )
        }
    }
}

// =============================================================================
// 消息气泡（带滑入动画）
// =============================================================================

@Composable
private fun MessageBubble(
    text: String,
    time: String,
    fromMe: Boolean,
    sender: String? = null,
    trackJson: String? = null,
    onTrack: (com.pmcl.core.friend.FriendProtocol.TrackShare, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val share = remember(trackJson) {
        if (trackJson.isNullOrBlank()) null
        else try {
            com.pmcl.core.friend.FriendProtocol.TrackShare.sanitize(
                com.pmcl.core.friend.FriendProtocol.TrackShare.fromJson(trackJson))
        } catch (_: Throwable) {
            null
        }
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = if (fromMe) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(
                topStart = 14.dp, topEnd = 14.dp,
                bottomStart = if (fromMe) 14.dp else 4.dp,
                bottomEnd = if (fromMe) 4.dp else 14.dp
            ),
            color = if (fromMe) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                    else MaterialTheme.colorScheme.surfaceVariant
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!sender.isNullOrBlank()) {
                    Text(sender, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                }
                if (share != null) {
                    TrackShareCard(share, onTrack)
                } else if (!trackJson.isNullOrBlank()) {
                    Text(I18n.t("friend.track.unplayable"), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(text, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}

@Composable
private fun TrackShareCard(
    share: com.pmcl.core.friend.FriendProtocol.TrackShare,
    onTrack: (com.pmcl.core.friend.FriendProtocol.TrackShare, String) -> Unit
) {
    val title = share.playlist?.takeIf { it.isNotBlank() } ?: share.tracks.firstOrNull()?.title.orEmpty()
    val count = share.tracks?.size ?: 0
    Column {
        Text(I18n.t("friend.track.send"), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(2.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!share.playlist.isNullOrBlank()) {
            Text(I18n.t("music.track_count", count), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val one = share.tracks.firstOrNull()
            if (one != null) {
                Text(
                    listOf(one.uploader, one.sourceType).filter { !it.isNullOrBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (share.omitted > 0) {
            Text(I18n.t("friend.track.omitted", share.omitted), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row {
            TextButton(onClick = { onTrack(share, "play") }) { Text(I18n.t("friend.track.play")) }
            TextButton(onClick = { onTrack(share, "add") }) { Text(I18n.t("friend.track.add")) }
            TextButton(onClick = { onTrack(share, "save") }) { Text(I18n.t("friend.track.save")) }
        }
    }
}

@Composable
private fun GroupListItem(
    name: String,
    memberCount: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                else Color.Transparent
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Groups, null, modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    I18n.t("friend.group_members").replace("{0}", memberCount.toString()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}

internal fun groupJoinMessage(code: String): String = when (code) {
    "sent" -> I18n.t("friend.group_join_sent")
    "ok" -> I18n.t("friend.group_join_ok")
    "not_friend" -> I18n.t("friend.group_join_not_friend")
    "already" -> I18n.t("friend.group_already")
    "full" -> I18n.t("friend.group_full")
    "unknown" -> I18n.t("friend.group_join_unknown")
    "self" -> I18n.t("friend.group_join_self")
    else -> I18n.t("friend.group_qr_invalid")
}

@Composable
internal fun GroupShareDialog(
    group: FriendStore.GroupEntry,
    sharerId: String,
    onDismiss: () -> Unit
) {
    val text = remember(group.id, group.name, sharerId) {
        FriendIdentityManager.groupShareText(group.id, group.name ?: "", sharerId)
    }
    val bitmap = remember(text) {
        if (text.isEmpty()) null
        else runCatching { SkiaImage.makeFromEncoded(FriendIdentityManager.encodeQrPng(text)).toComposeImageBitmap() }.getOrNull()
    }
    var copied by remember(text) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("friend.group_share_title"), fontWeight = FontWeight.Bold) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    I18n.t("friend.group_share_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = I18n.t("friend.group_share"),
                        modifier = Modifier.size(220.dp)
                    )
                } else {
                    Text(I18n.t("friend.group_qr_invalid"), color = MaterialTheme.colorScheme.error)
                }
                if (text.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isEmpty()) return@TextButton
                    try {
                        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                            java.awt.datatransfer.StringSelection(text), null)
                        copied = true
                    } catch (_: Exception) {
                    }
                },
                enabled = text.isNotEmpty()
            ) { Text(if (copied) I18n.t("friend.group_copied") else I18n.t("friend.group_copy")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.close")) }
        }
    )
}

@Composable
private fun CreateGroupDialog(
    friends: List<FriendStore.FriendEntry>,
    onDismiss: () -> Unit,
    onCreate: (String, List<String>) -> Unit
) {
    var name by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<String>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("friend.create_group"), fontWeight = FontWeight.Bold) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 24) name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(I18n.t("friend.group_name")) }
                )
                Spacer(Modifier.height(8.dp))
                Text(I18n.t("friend.group_pick"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.heightIn(max = 240.dp).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    friends.forEach { friend ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = picked.contains(friend.identity),
                                onCheckedChange = { on ->
                                    if (on) {
                                        if (picked.size < 11) picked.add(friend.identity)
                                    } else {
                                        picked.remove(friend.identity)
                                    }
                                }
                            )
                            Text(friend.displayName ?: friend.identity, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(name.trim(), picked.toList()) },
                enabled = name.isNotBlank() && picked.isNotEmpty()
            ) { Text(I18n.t("friend.create_group")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}

internal fun chatConnectStatus(result: FriendManager.ChatConnectResult): Pair<String, Boolean> {
    val name = result.peerName.ifBlank { result.identity }
    return when (result.code) {
        "connected" -> I18n.t("friend.connect_chat.connected", name) to false
        "request_sent" -> I18n.t("friend.connect_chat.request_sent", name) to false
        else -> (when (result.code) {
            "self" -> I18n.t("friend.connect_chat.self")
            "mismatch" -> I18n.t("friend.connect_chat.mismatch")
            "unavailable" -> I18n.t("friend.connect_chat.unavailable")
            "invalid" -> I18n.t("friend.connect_chat.invalid")
            else -> I18n.t("friend.connect_chat.failed")
        }) to true
    }
}

@Composable
private fun FriendChatServerPage(vm: LauncherViewModel) {
    val friendManager = remember { vm.core.friend() }
    if (friendManager == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(I18n.t("friend.system_unavailable"), style = MaterialTheme.typography.bodyLarge)
        }
        return
    }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(friendManager.state == FriendManager.State.RUNNING) }
    var address by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var localAddress by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (friendManager.state != FriendManager.State.RUNNING) {
            withContext(Dispatchers.IO) {
                runCatching { friendManager.start() }
                    .onFailure { System.err.println("[FriendPage] 启动聊天服务器失败: ${it.message}") }
            }
        }
        running = friendManager.state == FriendManager.State.RUNNING
        localAddress = withContext(Dispatchers.IO) {
            runCatching { friendManager.localChatAddress() }.getOrDefault("")
        }
    }

    val connect: () -> Unit = {
        val target = address.trim()
        if (!busy && target.isNotEmpty()) {
            scope.launch {
                busy = true
                val result = withContext(Dispatchers.IO) {
                    runCatching { friendManager.connectChatServer(target) }
                        .onFailure { System.err.println("[FriendPage] 连接聊天服务器失败: ${it.message}") }
                        .getOrNull()
                }
                busy = false
                localAddress = withContext(Dispatchers.IO) {
                    runCatching { friendManager.localChatAddress() }.getOrDefault("")
                }
                if (result == null) {
                    error = true
                    status = I18n.t("friend.connect_chat.failed")
                } else {
                    val shown = chatConnectStatus(result)
                    status = shown.first
                    error = shown.second
                    if (!shown.second) address = ""
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().islandPageClearance().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(PmclIcons.Globe, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(I18n.t("friend.connect_chat"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            I18n.t("friend.connect_chat.page"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (!running || localAddress.isBlank()) I18n.t("friend.connect_chat.local_off")
                else I18n.t("friend.connect_chat.local", localAddress),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (localAddress.isNotBlank()) {
                TextButton(onClick = {
                    try {
                        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                            java.awt.datatransfer.StringSelection(localAddress), null)
                        status = I18n.t("friend.connect_chat.copied")
                        error = false
                    } catch (_: Exception) {
                        status = I18n.t("friend.connect_chat.failed")
                        error = true
                    }
                }) {
                    Text(I18n.t("friend.connect_chat.copy"))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = address,
                onValueChange = {
                    address = it
                    status = null
                },
                modifier = Modifier.widthIn(max = 420.dp).weight(1f),
                placeholder = { Text(I18n.t("friend.connect_chat.hint")) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { connect() })
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = connect, enabled = !busy && address.isNotBlank()) {
                Text(I18n.t("friend.connect_chat"))
            }
        }
        if (status != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                status!!,
                style = MaterialTheme.typography.bodySmall,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// =============================================================================
// 添加好友弹窗
// =============================================================================

@Composable
private fun AddFriendDialog(
    code: String,
    error: String?,
    nearby: List<FriendManager.NearbyPeer>,
    onCodeChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onAddNearby: (FriendManager.NearbyPeer) -> Unit,
    onAdd: () -> Unit,
    onScanStart: () -> Unit,
    onScanClipboard: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("friend.add_friend"), fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(I18n.t("friend.lan_title"),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                if (nearby.isEmpty()) {
                    Text(I18n.t("friend.lan_empty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(
                        Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())
                    ) {
                        nearby.forEach { peer ->
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        peer.displayName.ifBlank { peer.identity },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        peer.ip,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = { onAddNearby(peer) }) {
                                    Text(I18n.t("friend.add"))
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(I18n.t("friend.add_friend_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = onCodeChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(I18n.t("friend.paste_or_scan")) },
                    singleLine = false,
                    minLines = 2
                )
                error?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onScanStart, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                        Icon(Icons.Filled.Image, I18n.t("friend.scan_image"), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(I18n.t("friend.scan_image"), style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(onClick = onScanClipboard, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                        Icon(Icons.Filled.ContentPaste, I18n.t("friend.clipboard"), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(I18n.t("friend.clipboard"), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAdd, enabled = code.isNotBlank()) {
                Text(I18n.t("friend.add"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(I18n.t("common.cancel"))
            }
        }
    )
}
