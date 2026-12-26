package com.pmcl.ui.page
import com.pmcl.ui.widget.PmclLazyColumn
import com.pmcl.ui.widget.islandPageClearance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.multiplayer.ServerPinger
import com.pmcl.ui.animation.AnimatedPageSwitch
import com.pmcl.ui.animation.IslandPage
import com.pmcl.ui.animation.LauncherIslandTitle
import com.pmcl.ui.animation.LocalPageTitleProvided
import com.pmcl.ui.navigation.PmclIcons
import com.pmcl.ui.theme.cardSlot
import com.pmcl.ui.theme.cardSlotColors
import com.pmcl.ui.theme.cardSlotId
import com.pmcl.ui.theme.glassCardBorder
import com.pmcl.ui.theme.glassCardColors
import com.pmcl.ui.theme.glassCardElevation
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.acceptRealmInvite
import com.pmcl.ui.viewmodel.deleteDedicatedServer
import com.pmcl.ui.viewmodel.installDedicatedServer
import com.pmcl.ui.viewmodel.inviteToRealm
import com.pmcl.ui.viewmodel.joinRealm
import com.pmcl.ui.viewmodel.loadRealmBackups
import com.pmcl.ui.viewmodel.realmWorldDownload
import com.pmcl.ui.viewmodel.refreshDedicatedServers
import com.pmcl.ui.viewmodel.refreshRealms
import com.pmcl.ui.viewmodel.startDedicatedServer
import com.pmcl.ui.viewmodel.stopDedicatedServer
import com.pmcl.ui.viewmodel.loadFavoriteServers
import com.pmcl.ui.viewmodel.pingAllServersFull
import com.pmcl.ui.viewmodel.pingServerFull
import com.pmcl.ui.viewmodel.addFavoriteServer
import com.pmcl.ui.viewmodel.updateFavoriteServer
import com.pmcl.ui.viewmodel.removeFavoriteServer
import com.pmcl.ui.viewmodel.directConnectServer
import com.pmcl.ui.viewmodel.serverStatusKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import com.pmcl.ui.util.decodeSampledBitmap
import java.util.Base64

@Composable
fun ServersPage(vm: LauncherViewModel, sectionId: String = "list") {
    // 实时检测：进入页面即刷新当前网络归属（VM 后台亦持续刷新），结果经 StateFlow 推送
    val restrictedState by vm.serverConnectionRestricted.collectAsState()
    val restricted = restrictedState == true
    LaunchedEffect(Unit) { vm.refreshCompliance() }
    val section = when (sectionId) {
        "local", "realms", "opanel" -> sectionId
        else -> "list"
    }
    // 受限时不再加载/测速收藏服务器。切回列表时再测一次。
    LaunchedEffect(restricted, section) {
        if (!restricted && section == "list") {
            vm.loadFavoriteServers()
            vm.pingAllServersFull()
        }
    }

    val servers by vm.favoriteServers.collectAsState()
    val statuses by vm.serverStatuses.collectAsState()
    val pinging by vm.pingingServers.collectAsState()
    var showAddDialog by remember(section, restricted) { mutableStateOf(false) }
    var editIndex by remember(section, restricted) { mutableStateOf<Int?>(null) }
    var deleteIndex by remember(section, restricted) { mutableStateOf<Int?>(null) }
    val sectionTitleKey = when (section) {
        "local" -> "servers.section.local"
        "realms" -> "servers.section.realms"
        "opanel" -> "servers.section.opanel"
        else -> "servers.title"
    }

    Column(Modifier.fillMaxSize().islandPageClearance().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (!LocalPageTitleProvided.current) {
                    LauncherIslandTitle(I18n.t(sectionTitleKey), page = IslandPage.Servers)
                }
            }
            val showListActions = section == "list" && !restricted
            AnimatedVisibility(visible = showListActions, enter = fadeIn(), exit = fadeOut()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { vm.pingAllServersFull() },
                    enabled = showListActions && servers.isNotEmpty()
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = I18n.t("servers.refresh_all"))
                }
                Button(onClick = { showAddDialog = true }, enabled = showListActions) {
                    Icon(Icons.Filled.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("servers.add"))
                }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        AnimatedPageSwitch(section, modifier = Modifier.weight(1f).fillMaxWidth()) { visibleSection ->
        Column(Modifier.fillMaxSize()) {
        // 受限且停留在服务器列表：用大字提示替换列表。本地开服和 OPanel 仍可从二级侧栏进入。
        if (!(restricted && visibleSection == "list")) {
            Text(
                if (visibleSection == "opanel") I18n.t("servers.opanel.hint")
                else if (visibleSection == "local") I18n.t("servers.local.hint")
                else I18n.t("servers.hint"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
            Spacer(Modifier.height(10.dp))
        }

        if (restricted && visibleSection == "list") {
            // 像下载界面一样：大字居中提示，主页面不提供服务器连接服务
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Icon(PmclIcons.Error, null, tint = MaterialTheme.colorScheme.error,
                         modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        I18n.t("servers.connection_restricted_notice"),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else if (visibleSection == "local") {
            LocalServerSection(vm, Modifier.weight(1f))
        } else if (visibleSection == "realms") {
            RealmsSection(vm, Modifier.weight(1f))
        } else if (visibleSection == "opanel") {
            OPanelManagePage(vm, Modifier.weight(1f))
        } else if (servers.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Dns, null, Modifier.size(48.dp),
                         tint = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(12.dp))
                    Text(I18n.t("servers.empty"),
                         style = MaterialTheme.typography.bodyMedium,
                         color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(8.dp))
                    Text(I18n.t("servers.empty_hint"),
                         style = MaterialTheme.typography.labelSmall,
                         color = MaterialTheme.colorScheme.outline)
                }
            }
        } else {
            PmclLazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(servers, key = { _, s -> "${s.host}:${s.port}:${s.name}" }) { index, server ->
                    val key = serverStatusKey(server.host, server.port, server.token)
                    val status = statuses[key]
                    val isPinging = key in pinging
                    ServerCard(
                        name = server.name,
                        host = server.host,
                        port = server.port,
                        hidden = server.token.isNotBlank(),
                        status = status,
                        isPinging = isPinging,
                        onPing = { vm.pingServerFull(server.host, server.port, server.token) },
                        onConnect = {
                            vm.directConnectServer(
                                server.name, server.host, server.port, save = false, token = server.token
                            )
                        },
                        onEdit = { editIndex = index },
                        onDelete = { deleteIndex = index }
                    )
                }
            }
        }
        }
        }
    }

    // 添加对话框
    if (showAddDialog) {
        ServerEditDialog(
            title = I18n.t("servers.add_server"),
            initialName = "",
            initialHost = "",
            initialPort = "25565",
            initialToken = "",
            onConfirm = { name, host, port, token ->
                vm.addFavoriteServer(name, host, port, token)
                showAddDialog = false
                vm.pingServerFull(host, port, token)
            },
            onDirectConnect = { name, host, port, token ->
                vm.directConnectServer(name, host, port, save = true, token = token)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false }
        )
    }

    // 编辑对话框
    editIndex?.let { idx ->
        val s = servers.getOrNull(idx)
        if (s != null) {
            ServerEditDialog(
                title = I18n.t("servers.edit_server"),
                initialName = s.name,
                initialHost = s.host,
                initialPort = s.port.toString(),
                initialToken = s.token,
                onConfirm = { name, host, port, token ->
                    vm.updateFavoriteServer(idx, name, host, port, token)
                    editIndex = null
                    vm.pingServerFull(host, port, token)
                },
                onDirectConnect = { name, host, port, token ->
                    vm.updateFavoriteServer(idx, name, host, port, token)
                    vm.directConnectServer(name, host, port, save = false, token = token)
                    editIndex = null
                },
                onDismiss = { editIndex = null }
            )
        } else {
            editIndex = null
        }
    }

    // 删除确认对话框
    deleteIndex?.let { idx ->
        val s = servers.getOrNull(idx)
        if (s != null) {
            AlertDialog(
                onDismissRequest = { deleteIndex = null },
                title = { Text(I18n.t("servers.delete_title")) },
                text = { Text(I18n.t("servers.delete_confirm", s.name)) },
                confirmButton = {
                    TextButton(onClick = {
                        vm.removeFavoriteServer(idx)
                        deleteIndex = null
                    }) {
                        Text(I18n.t("common.delete"), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteIndex = null }) {
                        Text(I18n.t("common.cancel"))
                    }
                }
            )
        } else {
            deleteIndex = null
        }
    }
}

/** 单个服务器卡片，展示完整状态信息 */
@Composable
private fun ServerCard(
    name: String,
    host: String,
    port: Int,
    hidden: Boolean,
    status: ServerPinger.ServerStatus?,
    isPinging: Boolean,
    onPing: () -> Unit,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val serverSlot = cardSlotId("server", name)
    Card(Modifier.fillMaxWidth().glassCardBorder().cardSlot(serverSlot, name), colors = cardSlotColors(serverSlot), elevation = glassCardElevation()) {
        Column(Modifier.padding(12.dp)) {
            // 第一行：图标 + 名称 + 地址 + 操作按钮
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 服务器图标（从 Base64 favicon 解码）
                ServerIcon(status?.iconBase64, 40)
                Spacer(Modifier.width(12.dp))

                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall,
                         fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$host:$port", style = MaterialTheme.typography.labelSmall,
                             color = MaterialTheme.colorScheme.outline, fontFamily = FontFamily.Monospace)
                        if (hidden) {
                            Spacer(Modifier.width(6.dp))
                            StatusChip(I18n.t("servers.hidden_chip"), MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                // 单独 ping
                IconButton(onClick = onPing, enabled = !isPinging) {
                    if (isPinging) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Speed, I18n.t("servers.ping"), Modifier.size(18.dp))
                    }
                }
                // 连接
                IconButton(onClick = onConnect) {
                    Icon(Icons.Filled.PlayArrow, I18n.t("servers.connect"), Modifier.size(18.dp),
                         tint = MaterialTheme.colorScheme.primary)
                }
                // 编辑
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, I18n.t("common.edit"), Modifier.size(18.dp))
                }
                // 删除
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, I18n.t("common.delete"), Modifier.size(18.dp),
                         tint = MaterialTheme.colorScheme.error)
                }
            }

            // 第二行：状态信息（MOTD / 延迟 / 人数 / 版本）
            if (status != null && status.isOnline) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))

                // MOTD
                if (status.motd.isNotEmpty()) {
                    Text(status.motd,
                         style = MaterialTheme.typography.bodySmall,
                         maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                }

                // 标签行：延迟 + 人数 + 版本
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 延迟标签
                    StatusChip(
                        text = "${status.latency}ms",
                        color = when {
                            status.latency < 100 -> MaterialTheme.colorScheme.primary
                            status.latency < 300 -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.outline
                        }
                    )
                    // 在线人数
                    StatusChip(
                        text = I18n.t("servers.players_count", status.onlinePlayers, status.maxPlayers),
                        color = MaterialTheme.colorScheme.secondary
                    )
                    // 版本
                    if (status.versionName.isNotEmpty()) {
                        StatusChip(
                            text = status.versionName,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            } else if (status != null && !status.isOnline) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Dns, null, Modifier.size(14.dp),
                         tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (status.latency == ServerPinger.TIMEOUT) I18n.t("servers.timeout")
                        else I18n.t("servers.offline"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (status.error.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Text(status.error.take(40),
                             style = MaterialTheme.typography.labelSmall,
                             color = MaterialTheme.colorScheme.outline,
                             maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else if (isPinging) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(I18n.t("servers.pinging"),
                         style = MaterialTheme.typography.labelSmall,
                         color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

/** 服务器图标（从 Base64 编码的 PNG 解码） */
@Composable
private fun ServerIcon(iconBase64: String?, sizeDp: Int) {
    var imageBitmap by remember(iconBase64) {
        mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    }
    LaunchedEffect(iconBase64) {
        if (iconBase64 == null || iconBase64.isEmpty()) {
            imageBitmap = null
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            try {
                // favicon 格式为 "data:image/png;base64,<base64>"，需去掉前缀
                val b64 = if (iconBase64.contains(",")) {
                    iconBase64.substring(iconBase64.indexOf(',') + 1)
                } else {
                    iconBase64
                }
                val bytes = Base64.getDecoder().decode(b64)
                imageBitmap = decodeSampledBitmap(bytes, 64)
            } catch (_: Throwable) {
                imageBitmap = null
            }
        }
    }
    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap!!,
            contentDescription = null,
            modifier = Modifier.size(sizeDp.dp).clip(RoundedCornerShape(6.dp))
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.size(sizeDp.dp)
        ) {
            Icon(Icons.Filled.Dns, null, Modifier.padding(8.dp).size((sizeDp - 16).dp),
                 tint = MaterialTheme.colorScheme.outline)
        }
    }
}

/** 状态标签芯片 */
@Composable
private fun StatusChip(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = RoundedCornerShape(4.dp)
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** 添加/编辑服务器对话框 */
@Composable
private fun ServerEditDialog(
    title: String,
    initialName: String,
    initialHost: String,
    initialPort: String,
    initialToken: String,
    onConfirm: (String, String, Int, String) -> Unit,
    onDirectConnect: (String, String, Int, String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var host by remember { mutableStateOf(initialHost) }
    var port by remember { mutableStateOf(initialPort) }
    var token by remember { mutableStateOf(initialToken) }
    var showToken by remember { mutableStateOf(false) }
    val address = com.pmcl.core.gamecontent.GameServerList.parse(
        host,
        port.toIntOrNull() ?: 25565
    )
    val canSave = name.isNotBlank() && address != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text(I18n.t("servers.server_name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = host, onValueChange = { host = it },
                    label = { Text(I18n.t("servers.server_host")) },
                    placeholder = { Text("play.example.com:25565") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = port, onValueChange = {
                        if (it.isEmpty() || it.toIntOrNull() != null) port = it
                    },
                    label = { Text(I18n.t("servers.server_port")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(I18n.t("servers.connection_id")) },
                    placeholder = { Text(I18n.t("servers.connection_id_placeholder")) },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None
                    else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = I18n.t("servers.connection_id")
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    I18n.t("servers.connection_id_hint"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    I18n.t("servers.direct_connect_hint"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    onClick = {
                        val parsed = address ?: return@TextButton
                        onDirectConnect(name.trim(), parsed.host, parsed.port, token.trim())
                    },
                    enabled = address != null
                ) {
                    Text(I18n.t("servers.direct_connect"))
                }
                TextButton(
                    onClick = {
                        val parsed = address ?: return@TextButton
                        onConfirm(name.trim(), parsed.host, parsed.port, token.trim())
                    },
                    enabled = canSave
                ) {
                    Text(I18n.t("common.confirm"))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(I18n.t("common.cancel"))
            }
        }
    )
}

@Composable
fun LocalServerSection(vm: LauncherViewModel, modifier: Modifier = Modifier) {
    val servers by vm.dedicatedServers.collectAsState()
    val log by vm.dedicatedLog.collectAsState()
    val selectedVersion by vm.selectedVersion.collectAsState()
    var name by remember { mutableStateOf("本地服务器") }
    var version by remember(selectedVersion) {
        mutableStateOf(
            com.pmcl.core.version.MinecraftVersionIds.gameVersion(selectedVersion ?: "")
                .ifBlank { "1.20.1" }
        )
    }
    var loader by remember { mutableStateOf("vanilla") }
    var loaderVersion by remember { mutableStateOf("") }
    var memory by remember { mutableStateOf("2048") }
    var eula by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshDedicatedServers() }
    Column(
        modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            name, { name = it },
            label = { Text(I18n.t("servers.local.name")) },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            version, { version = it },
            label = { Text(I18n.t("servers.local.version")) },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("vanilla", "fabric", "forge", "neoforge").forEach { kind ->
                FilterChip(selected = loader == kind, onClick = { loader = kind }, label = { Text(kind) })
            }
        }
        if (loader != "vanilla") {
            OutlinedTextField(
                loaderVersion, { loaderVersion = it },
                label = { Text(I18n.t("servers.local.loader_version")) },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
        }
        OutlinedTextField(
            memory, { memory = it.filter { ch -> ch.isDigit() }.take(5) },
            label = { Text(I18n.t("servers.local.memory")) },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = eula, onCheckedChange = { eula = it })
            Text(I18n.t("servers.local.eula"), style = MaterialTheme.typography.bodySmall)
        }
        Button(
            onClick = {
                vm.installDedicatedServer(
                    name, version, loader, loaderVersion, memory.toIntOrNull() ?: 2048, eula
                )
            },
            enabled = eula && name.isNotBlank() && version.isNotBlank()
        ) { Text(I18n.t("common.install")) }
        servers.forEach { server ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(server.name, fontWeight = FontWeight.Bold)
                    Text(
                        listOf(server.gameVersion, server.loader, server.loaderVersion)
                            .filter { it.isNotBlank() }.joinToString(" "),
                        style = MaterialTheme.typography.labelSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (server.running) {
                            OutlinedButton(onClick = { vm.stopDedicatedServer(server.id) }) {
                                Text(I18n.t("servers.local.stop"))
                            }
                        } else {
                            Button(
                                onClick = { vm.startDedicatedServer(server.id) },
                                enabled = server.eulaAccepted
                            ) { Text(I18n.t("servers.local.start")) }
                        }
                        TextButton(onClick = { vm.deleteDedicatedServer(server.id) }) {
                            Text(I18n.t("common.delete"))
                        }
                    }
                }
            }
        }
        if (log.isNotBlank()) {
            Text(log, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun RealmsSection(vm: LauncherViewModel, modifier: Modifier = Modifier) {
    val worlds by vm.realmsWorlds.collectAsState()
    val invites by vm.realmInvites.collectAsState()
    val backups by vm.realmBackups.collectAsState()
    val download by vm.realmBackupUrl.collectAsState()
    var player by remember { mutableStateOf("") }
    var openRealm by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { vm.refreshRealms() }
    Column(
        modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.refreshRealms() }) { Text(I18n.t("common.refresh")) }
        }
        invites.forEach { invite ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${invite.worldName} · ${invite.owner}", modifier = Modifier.weight(1f))
                Button(onClick = { vm.acceptRealmInvite(invite.id) }) {
                    Text(I18n.t("servers.realms.accept"))
                }
            }
        }
        if (worlds.isEmpty()) {
            Text(I18n.t("servers.realms.empty"), color = MaterialTheme.colorScheme.outline)
        }
        worlds.forEach { realm ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(realm.name, fontWeight = FontWeight.Bold)
                    Text(realm.owner, style = MaterialTheme.typography.labelSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.joinRealm(realm.id) }) { Text(I18n.t("servers.realms.join")) }
                        OutlinedButton(onClick = {
                            openRealm = realm.id
                            vm.loadRealmBackups(realm.id)
                        }) { Text(I18n.t("servers.realms.backups")) }
                        OutlinedButton(onClick = { vm.realmWorldDownload(realm.id, realm.activeSlot) }) {
                            Text(I18n.t("servers.realms.download"))
                        }
                    }
                    OutlinedTextField(
                        player, { player = it },
                        label = { Text(I18n.t("servers.realms.player")) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = { vm.inviteToRealm(realm.id, player) },
                        enabled = player.isNotBlank()
                    ) { Text(I18n.t("servers.realms.invite")) }
                    if (openRealm == realm.id) {
                        backups.forEach { backup ->
                            Text(
                                listOf(backup.name, backup.id).filter { it.isNotBlank() }.joinToString(" "),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }
        if (download.isNotBlank()) {
            Text(download, style = MaterialTheme.typography.labelSmall)
        }
    }
}
