package com.pmcl.ui.page
import com.pmcl.ui.widget.pmclVerticalScroll

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.multiplayer.RoomStore
import com.pmcl.ui.animation.TypewriterTitle
import com.pmcl.core.multiplayer.EasyTierManager
import com.pmcl.core.multiplayer.MultiplayerManager
import com.pmcl.core.multiplayer.RedstoneClient
import com.pmcl.ui.animation.AnimatedSegmentedSelector
import com.pmcl.ui.theme.cardSlot
import com.pmcl.ui.theme.cardSlotContainer
import com.pmcl.ui.theme.cardSlotId
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.setMpBackend
import com.pmcl.ui.viewmodel.createRoom
import com.pmcl.ui.viewmodel.joinRoom
import com.pmcl.ui.viewmodel.leaveRoom
import com.pmcl.ui.viewmodel.refreshRooms
import com.pmcl.ui.viewmodel.joinSavedRoom
import com.pmcl.ui.viewmodel.neighborJumpRoom
import com.pmcl.ui.viewmodel.renameRoom
import com.pmcl.ui.viewmodel.removeRoom
import com.pmcl.ui.viewmodel.copyInvitation
import com.pmcl.ui.viewmodel.copyToClipboard
import com.pmcl.ui.viewmodel.syncConnectXConfig
import com.pmcl.ui.viewmodel.syncEasyTierConfig
import com.pmcl.ui.viewmodel.syncRedstoneConfig

/**
 * 多人联机页：由二级侧栏切换 创建与加入 / 联机设置 / 使用说明。
 */
@Composable
fun MultiplayerPage(vm: LauncherViewModel, sectionId: String = "room") {
    when (sectionId) {
        "settings" -> MpSettingsSection(vm)
        "help" -> MpHelpSection(vm)
        else -> MpRoomSection(vm)
    }
}

@Composable
private fun MpRoomSection(vm: LauncherViewModel) {
    val state by vm.mpState.collectAsState()
    val progress by vm.mpProgress.collectAsState()
    val virtualIp by vm.mpVirtualIp.collectAsState()
    val invitation by vm.mpInvitation.collectAsState()
    val mcAddr by vm.mpLocalMcAddr.collectAsState()
    val backend by vm.mpBackendState.collectAsState()

    var joinCode by remember { mutableStateOf("") }

    val isConnectX = backend == MultiplayerManager.Backend.CONNECTX
    val isTerracotta = backend == MultiplayerManager.Backend.TERRACOTTA
    val isRedstone = backend == MultiplayerManager.Backend.REDSTONE
    val busy = state == MultiplayerManager.State.DOWNLOADING ||
        state == MultiplayerManager.State.CONNECTING
    val inRoom = state == MultiplayerManager.State.CONNECTING ||
        state == MultiplayerManager.State.CONNECTED
    val failed = state == MultiplayerManager.State.FAILED

    val archSupported = EasyTierManager.isEasyTierSupportedOnCurrentArch()
    val canStart = archSupported || isRedstone

    val stateText = when (state) {
        MultiplayerManager.State.IDLE -> I18n.t("mp.state.idle")
        MultiplayerManager.State.DOWNLOADING -> when {
            isConnectX -> I18n.t("mp.state.connecting_server")
            isTerracotta -> I18n.t("mp.state.downloading_terracotta")
            isRedstone -> I18n.t("mp.state.requesting_tunnel")
            else -> I18n.t("mp.state.downloading_easytier")
        }
        MultiplayerManager.State.CONNECTING -> when {
            isTerracotta -> I18n.t("mp.state.scanning_lan")
            isRedstone -> I18n.t("mp.state.requesting_tunnel")
            else -> I18n.t("mp.state.connecting")
        }
        MultiplayerManager.State.CONNECTED -> I18n.t("mp.state.connected")
        MultiplayerManager.State.DISCONNECTED -> I18n.t("mp.state.disconnected")
        MultiplayerManager.State.FAILED -> I18n.t("mp.state.failed")
    }
    val stateColor = when (state) {
        MultiplayerManager.State.CONNECTED -> MaterialTheme.colorScheme.primary
        MultiplayerManager.State.CONNECTING,
        MultiplayerManager.State.DOWNLOADING -> MaterialTheme.colorScheme.tertiary
        MultiplayerManager.State.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }

    val backends = listOf(
        I18n.t("mp.terracotta_official") to MultiplayerManager.Backend.TERRACOTTA,
        "EasyTier" to MultiplayerManager.Backend.EASYTIER,
        "ConnectX" to MultiplayerManager.Backend.CONNECTX,
        I18n.t("mp.redstone") to MultiplayerManager.Backend.REDSTONE
    )

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .pmclVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Share, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            TypewriterTitle(
                I18n.t("mp.section.room"),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            Surface(
                color = stateColor.copy(alpha = 0.15f),
                shape = RoundedCornerShape(20.dp)
            ) {
                Text(
                    stateText,
                    style = MaterialTheme.typography.labelMedium,
                    color = stateColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        if (!archSupported && !isRedstone) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.Warning,
                        null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        I18n.t("mp.arch_unsupported"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        if (!inRoom) {
            Text(
                I18n.t("mp.backend"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outline
            )
            AnimatedSegmentedSelector(
                items = backends.map { it.first },
                selectedIndex = backends.indexOfFirst { it.second == backend }.coerceAtLeast(0),
                onSelect = { idx -> vm.setMpBackend(backends[idx].second) },
                modifier = Modifier.fillMaxWidth(),
                fillWidth = true,
                height = 36.dp
            )

            Button(
                onClick = { vm.createRoom() },
                enabled = !busy && canStart,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (busy) I18n.t("common.processing") else I18n.t("mp.create_room"),
                    style = MaterialTheme.typography.titleSmall
                )
            }
            if (isTerracotta || isRedstone) {
                Text(
                    I18n.t(if (isRedstone) "mp.redstone_create_tip" else "mp.terracotta_create_tip"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = joinCode,
                    onValueChange = { joinCode = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            when {
                                isRedstone -> I18n.t("mp.placeholder.redstone")
                                isConnectX -> I18n.t("mp.placeholder.connectx")
                                isTerracotta -> I18n.t("mp.placeholder.terracotta")
                                else -> I18n.t("mp.placeholder.easytier")
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    enabled = !busy && canStart,
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = { vm.joinRoom(joinCode) },
                    enabled = !busy && joinCode.isNotBlank() && canStart,
                    modifier = Modifier.height(56.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("mp.join_room"))
                }
            }

            Text(
                I18n.t(if (isRedstone) "mp.redstone_idle_hint" else "mp.idle_hint"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        } else {
            val primaryLabel: String
            val primaryValue: String
            val primaryHint: String
            when {
                isRedstone && invitation.isNotEmpty() -> {
                    primaryLabel = I18n.t("mp.public_address")
                    primaryValue = invitation
                    primaryHint = I18n.t("mp.redstone_share_hint")
                }
                isTerracotta && invitation.isNotEmpty() -> {
                    primaryLabel = I18n.t("mp.room_code")
                    primaryValue = invitation
                    primaryHint = I18n.t("mp.share_room_code_hint")
                }
                isConnectX && invitation.isNotEmpty() -> {
                    primaryLabel = I18n.t("mp.invite_code")
                    primaryValue = invitation
                    primaryHint = I18n.t("mp.desc.connectx")
                }
                virtualIp.isNotEmpty() -> {
                    primaryLabel = I18n.t("mp.virtual_ip")
                    primaryValue = virtualIp
                    primaryHint = I18n.t("mp.virtual_ip_hint")
                }
                invitation.isNotEmpty() -> {
                    primaryLabel = I18n.t("mp.invite_code")
                    primaryValue = invitation
                    primaryHint = I18n.t("mp.desc.easytier")
                }
                else -> {
                    primaryLabel = I18n.t("mp.current_room")
                    primaryValue = stateText
                    primaryHint = I18n.t("mp.ip_acquiring")
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        primaryLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            primaryValue,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = {
                            if (primaryValue == virtualIp) vm.copyToClipboard(virtualIp)
                            else vm.copyInvitation()
                        }) {
                            Icon(
                                Icons.Filled.ContentCopy,
                                I18n.t("mp.copy_invite"),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Text(
                        primaryHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
            }

            if (mcAddr.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                I18n.t("mp.local_mc_addr"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                mcAddr,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        IconButton(onClick = { vm.copyToClipboard(mcAddr) }) {
                            Icon(
                                Icons.Filled.ContentCopy,
                                I18n.t("mp.copy_addr"),
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            Button(
                onClick = { vm.leaveRoom() },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.ExitToApp, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(I18n.t("mp.leave_room"))
            }
        }

        MpRoomList(vm, invitation = invitation, inRoom = inRoom)

        if (busy || progress.isNotEmpty()) {
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
            if (progress.isNotEmpty()) {
                Text(
                    progress,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        val lastError = vm.mpLastError
        if (failed && lastError.isNotEmpty()) {
            Text(
                lastError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun MpSettingsSection(vm: LauncherViewModel) {
    var easytierPeer by remember { mutableStateOf(vm.preferences.getEasytierPeer() ?: "") }
    var connectxBinPath by remember { mutableStateOf(vm.preferences.getConnectxBinaryPath() ?: "") }
    var connectxServer by remember { mutableStateOf(vm.preferences.getConnectxServerAddress() ?: "") }
    var connectxPort by remember { mutableStateOf(vm.preferences.getConnectxServerPort().toString()) }
    var redstoneRelay by remember { mutableStateOf(vm.preferences.getRedstoneRelay()) }
    var redstonePort by remember { mutableStateOf(vm.preferences.getRedstoneLocalPort().toString()) }
    var redstoneMax by remember { mutableStateOf(vm.preferences.getRedstoneMaxPlayers().toString()) }
    var savedFlash by remember { mutableStateOf(false) }
    var settingsError by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .pmclVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TypewriterTitle(
            I18n.t("mp.section.settings"),
            style = MaterialTheme.typography.titleLarge
        )

        Text(
            I18n.t("mp.easytier_peer"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = easytierPeer,
            onValueChange = { easytierPeer = it },
            placeholder = { Text("tcp://your.host:11010") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.easytier_peer_hint"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )

        HorizontalDivider()

        Text(
            I18n.t("mp.connectx_settings"),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            I18n.t("mp.connectx_binary"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = connectxBinPath,
            onValueChange = { connectxBinPath = it },
            placeholder = { Text("/path/to/ConnectX.ClientConsole") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.connectx_server"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = connectxServer,
            onValueChange = { connectxServer = it },
            placeholder = { Text("192.168.1.100") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.connectx_port"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = connectxPort,
            onValueChange = { connectxPort = it },
            placeholder = { Text("3535") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.connectx_about"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )

        HorizontalDivider()

        Text(
            I18n.t("mp.redstone"),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            I18n.t("mp.redstone_relay"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = redstoneRelay,
            onValueChange = { redstoneRelay = it },
            placeholder = { Text(RedstoneClient.DEFAULT_RELAY) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.redstone_relay_hint"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
        Text(
            I18n.t("mp.redstone_local_port"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = redstonePort,
            onValueChange = { redstonePort = it },
            placeholder = { Text("25565") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.redstone_local_port_hint"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
        Text(
            I18n.t("mp.redstone_max_players"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        OutlinedTextField(
            value = redstoneMax,
            onValueChange = { redstoneMax = it },
            placeholder = { Text("8") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        Text(
            I18n.t("mp.redstone_max_players_hint"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )

        Button(
            onClick = {
                val parsedRelay = runCatching {
                    RedstoneClient.canonicalRelay(redstoneRelay.ifBlank { RedstoneClient.DEFAULT_RELAY })
                }
                val relay = parsedRelay.getOrNull()
                val port = redstonePort.toIntOrNull()
                val max = redstoneMax.toIntOrNull()
                if (relay == null) {
                    settingsError = parsedRelay.exceptionOrNull()?.message ?: I18n.t("mp.redstone_relay")
                    savedFlash = false
                } else if (port == null || port !in 1..65535) {
                    settingsError = I18n.t("mp.redstone_bad_port")
                    savedFlash = false
                } else if (max == null || max !in 1..50) {
                    settingsError = I18n.t("mp.redstone_bad_max")
                    savedFlash = false
                } else {
                    settingsError = ""
                    vm.preferences.setEasytierPeer(easytierPeer)
                    vm.preferences.setConnectxBinaryPath(connectxBinPath)
                    vm.preferences.setConnectxServerAddress(connectxServer)
                    vm.preferences.setConnectxServerPort(connectxPort.toIntOrNull() ?: 3535)
                    vm.preferences.setRedstoneRelay(relay)
                    vm.preferences.setRedstoneLocalPort(port)
                    vm.preferences.setRedstoneMaxPlayers(max)
                    vm.syncConnectXConfig()
                    vm.syncEasyTierConfig()
                    vm.syncRedstoneConfig()
                    savedFlash = true
                }
            },
            modifier = Modifier.fillMaxWidth().height(44.dp)
        ) {
            Text(I18n.t("common.save"))
        }
        if (settingsError.isNotEmpty()) {
            Text(
                settingsError,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error
            )
        } else if (savedFlash) {
            Text(
                I18n.t("common.save") + " ✓",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun MpHelpSection(vm: LauncherViewModel) {
    val backend by vm.mpBackendState.collectAsState()
    val lines = when (backend) {
        MultiplayerManager.Backend.TERRACOTTA -> listOf(
            I18n.t("mp.host_label"),
            I18n.t("mp.usage.terracotta.host.1"),
            I18n.t("mp.usage.terracotta.host.2"),
            I18n.t("mp.usage.terracotta.host.3"),
            "",
            I18n.t("mp.guest_label"),
            I18n.t("mp.usage.terracotta.guest.1"),
            I18n.t("mp.usage.terracotta.guest.2"),
            I18n.t("mp.usage.terracotta.guest.3"),
            "",
            I18n.t("mp.usage.terracotta.note")
        )
        MultiplayerManager.Backend.REDSTONE -> listOf(
            I18n.t("mp.host_label"),
            I18n.t("mp.usage.redstone.host.1"),
            I18n.t("mp.usage.redstone.host.2"),
            I18n.t("mp.usage.redstone.host.3"),
            "",
            I18n.t("mp.guest_label"),
            I18n.t("mp.usage.redstone.guest.1"),
            "",
            I18n.t("mp.usage.redstone.note")
        )
        MultiplayerManager.Backend.CONNECTX -> listOf(
            I18n.t("mp.usage.connectx.1"),
            I18n.t("mp.usage.connectx.2"),
            I18n.t("mp.usage.connectx.3"),
            I18n.t("mp.usage.connectx.4"),
            I18n.t("mp.usage.connectx.5"),
            "",
            I18n.t("mp.usage.connectx.note")
        )
        else -> listOf(
            I18n.t("mp.usage.easytier.1"),
            I18n.t("mp.usage.easytier.2"),
            I18n.t("mp.usage.easytier.3"),
            I18n.t("mp.usage.easytier.4"),
            I18n.t("mp.usage.easytier.5"),
            "",
            I18n.t("mp.usage.easytier.warning"),
            I18n.t("mp.usage.easytier.note")
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .pmclVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TypewriterTitle(
            I18n.t("mp.section.help"),
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            when (backend) {
                MultiplayerManager.Backend.TERRACOTTA -> I18n.t("mp.terracotta_official")
                MultiplayerManager.Backend.CONNECTX -> "ConnectX"
                MultiplayerManager.Backend.REDSTONE -> I18n.t("mp.redstone")
                else -> "EasyTier"
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        lines.forEach { line ->
            if (line.isEmpty()) Spacer(Modifier.height(4.dp))
            else Text(line, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ============ 我的房间 ============

/**
 * 房间存档列表：创建/加入过的房间保存在本地，可一键重连、复制邀请码、重命名、删除。
 * 当前所在的房间会标记出来，不再显示「加入」。
 */
@Composable
private fun MpRoomList(vm: LauncherViewModel, invitation: String, inRoom: Boolean) {
    val rooms by vm.mpRooms.collectAsState()
    LaunchedEffect(Unit) { vm.refreshRooms() }
    var renameTarget by remember { mutableStateOf<RoomStore.Room?>(null) }

    HorizontalDivider()
    Text(
        I18n.t("mp.rooms.title"),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold
    )
    if (rooms.isEmpty()) {
        Text(
            I18n.t("mp.rooms.empty"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
    } else {
        rooms.forEach { room ->
            RoomCard(
                vm = vm,
                room = room,
                isCurrent = inRoom && invitation.isNotBlank() && room.joinCode == invitation,
                onRename = { renameTarget = room }
            )
        }
    }
    renameTarget?.let { room ->
        RenameRoomDialog(vm, room, onDismiss = { renameTarget = null })
    }
}

@Composable
private fun RoomCard(
    vm: LauncherViewModel,
    room: RoomStore.Room,
    isCurrent: Boolean,
    onRename: () -> Unit
) {
    val roomSlot = cardSlotId("multiplayer.room", room.getName().ifBlank { "room" })
    Surface(
        color = cardSlotContainer(roomSlot, MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).cardSlot(roomSlot, room.getName().ifBlank { "联机房间" })
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        room.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            roomBackendLabel(room.backend),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    roomMetaLine(room),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val code = room.joinCode.ifBlank { room.address }
            IconButton(onClick = { vm.copyToClipboard(code) }) {
                Icon(Icons.Filled.ContentCopy, I18n.t("mp.copy_invite"), Modifier.size(16.dp))
            }
            IconButton(onClick = onRename) {
                Icon(Icons.Filled.Edit, I18n.t("mp.rooms.rename"), Modifier.size(16.dp))
            }
            IconButton(onClick = { vm.removeRoom(room.id) }) {
                Icon(Icons.Filled.Delete, I18n.t("mp.rooms.delete"), Modifier.size(16.dp))
            }
            TextButton(onClick = { vm.neighborJumpRoom(room) }) {
                Text(I18n.t("friend.neighbor.name"))
            }
            if (isCurrent) {
                Text(
                    I18n.t("mp.rooms.current"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp)
                )
            } else {
                TextButton(onClick = { vm.joinSavedRoom(room) }) {
                    Text(I18n.t("mp.rooms.join"))
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun RenameRoomDialog(vm: LauncherViewModel, room: RoomStore.Room, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(room.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("mp.rooms.rename_title")) },
        text = {
            Column {
                Text(
                    I18n.t("mp.rooms.name_label"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.renameRoom(room.id, name)
                onDismiss()
            }) { Text(I18n.t("common.save")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}

private fun roomBackendLabel(backend: String): String = when (backend) {
    "CONNECTX" -> "ConnectX"
    "EASYTIER" -> "EasyTier"
    "REDSTONE" -> I18n.t("mp.redstone")
    else -> I18n.t("mp.terracotta_official")
}

private fun roomMetaLine(room: RoomStore.Room): String {
    val code = room.joinCode.ifBlank { room.address }
    val short = if (code.length > 24) code.take(24) + "…" else code
    return listOfNotNull(
        short.ifBlank { null },
        I18n.t("mp.rooms.last_used", formatRoomTime(room.lastUsedAt))
    ).joinToString(" · ")
}

private fun formatRoomTime(epochMilli: Long): String =
    java.time.Instant.ofEpochMilli(epochMilli)
        .atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
