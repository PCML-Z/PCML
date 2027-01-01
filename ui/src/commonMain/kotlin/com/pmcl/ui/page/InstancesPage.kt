package com.pmcl.ui.page
import com.pmcl.ui.widget.islandPageClearance
import com.pmcl.ui.widget.PmclLazyColumn
import com.pmcl.ui.widget.pmclHorizontalScroll

import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.instance.ForeignLauncherImport
import com.pmcl.ui.animation.LocalPortrait
import com.pmcl.ui.widget.DangerConfirmDialog
import com.pmcl.core.instance.InstanceInfo
import com.pmcl.ui.modloader.installPromptLoaderEntries
import com.pmcl.ui.theme.cardSlot
import com.pmcl.ui.theme.cardSlotColors
import com.pmcl.ui.theme.cardSlotId
import com.pmcl.ui.theme.glassCardBorder
import com.pmcl.ui.theme.glassCardColors
import com.pmcl.ui.theme.glassCardElevation
import com.pmcl.ui.viewmodel.LauncherViewModel
import java.awt.Desktop
import java.awt.FileDialog
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * 独立实例管理页面（Prism/MultiMC 风格）。
 *
 * 实例与版本 ID 解耦：同一个基础版本（如 Fabric-1.20.1）可以创建多个实例，
 * 每个实例有独立的 mods/saves/config 目录，互不干扰。
 *
 * 实例存储于 ~/.pmcl/instances/<instanceId>/，向后兼容旧版 modpack.json。
 */
@Composable
fun InstancesPage(vm: LauncherViewModel) {
    val instances by vm.instances.collectAsState()
    val status by vm.instanceStatus.collectAsState()
    val instanceLaunching by vm.instanceLaunching.collectAsState()
    val localInfos by vm.localVersionInfos.collectAsState()

    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<InstanceInfo?>(null) }
    var copyTarget by remember { mutableStateOf<InstanceInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<InstanceInfo?>(null) }
    var accountTarget by remember { mutableStateOf<InstanceInfo?>(null) }
    var importResult by remember { mutableStateOf<com.pmcl.core.instance.InstanceImporter.ImportResult?>(null) }
    var showForeignImport by remember { mutableStateOf(false) }
    val accounts by vm.accounts.collectAsState()
    val scope = rememberCoroutineScope()

    // 首次进入加载实例列表
    LaunchedEffect(Unit) { vm.loadInstances() }

    Column(Modifier.fillMaxSize().islandPageClearance().padding(16.dp)) {
        val onImport: () -> Unit = {
            val fd = FileDialog(java.awt.Frame(), I18n.t("instance.import_select_file"), FileDialog.LOAD)
            fd.setFilenameFilter { _, name -> name.lowercase().endsWith(".pmcl-instance") || name.lowercase().endsWith(".zip") }
            fd.isVisible = true
            val selectedFile = fd.file
            val selectedDir = fd.directory
            if (selectedFile != null && selectedDir != null) {
                val path = java.nio.file.Paths.get(selectedDir, selectedFile)
                // C10: 勿在 EDT 上 runBlocking；大整合包导入会卡死 UI
                scope.launch {
                    importResult = vm.importInstance(path)
                }
            }
        }
        // 顶部标题栏。竖屏把导入和新建放到下一行，避免和标题挤出窗口。
        if (LocalPortrait.current) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    I18n.t("instance.title"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { vm.loadInstances() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = I18n.t("common.refresh"))
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onImport, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("instance.import"), maxLines = 1)
                }
                Button(onClick = { showCreateDialog = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("instance.create"), maxLines = 1)
                }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                I18n.t("instance.title"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { vm.loadInstances() }) {
                Icon(Icons.Filled.Refresh, contentDescription = I18n.t("common.refresh"))
            }
            OutlinedButton(onClick = onImport, modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(I18n.t("instance.import"))
            }
            Button(
                onClick = { showCreateDialog = true },
                modifier = Modifier.padding(start = 8.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(I18n.t("instance.create"))
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { showForeignImport = true }) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(I18n.t("instance.import_other"), maxLines = 1)
        }

        Spacer(Modifier.height(8.dp))

        // 状态提示
        if (status.isNotEmpty()) {
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }

        if (instances.isEmpty()) {
            // 空状态
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Filled.Dashboard,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        I18n.t("instance.empty"),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        I18n.t("instance.empty_hint"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
        } else {
            PmclLazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(
                    items = instances,
                    key = {
                        it.getInstanceDir()?.toAbsolutePath()?.normalize()?.toString()
                            ?: it.getInstanceId()
                    }
                ) { info ->
                    InstanceCard(
                        info = info,
                        isLaunching = instanceLaunching == info.getInstanceId(),
                        boundAccountName = vm.getBoundAccount(info)?.getUsername(),
                        vm = vm,
                        onLaunch = { vm.launchInstance(info) },
                        onCopy = { copyTarget = info },
                        onRename = { renameTarget = info },
                        onDelete = { deleteTarget = info },
                        onBindAccount = { accountTarget = info },
                        onOpenDir = {
                            try {
                                val dir = info.getInstanceDir()
                                if (dir != null && java.nio.file.Files.isDirectory(dir)) {
                                    Desktop.getDesktop().open(dir.toFile())
                                }
                            } catch (_: Throwable) {}
                        },
                        onExport = {
                            val fd = FileDialog(java.awt.Frame(), I18n.t("instance.export_save_as"), FileDialog.SAVE)
                            fd.file = info.getName().replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".pmcl-instance"
                            fd.isVisible = true
                            val selectedFile = fd.file
                            val selectedDir = fd.directory
                            if (selectedFile != null && selectedDir != null) {
                                val path = java.nio.file.Paths.get(selectedDir, selectedFile)
                                vm.exportInstance(info.getInstanceId(), path)
                            }
                        }
                    )
                }
            }
        }
    }

    // 创建实例对话框
    if (showCreateDialog) {
        CreateInstanceDialog(
            localVersionIds = localInfos.map { it.getId() }.filter { it.isNotEmpty() },
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, version, loader, loaderVersion ->
                vm.createInstance(name, version, loader, loaderVersion)
                showCreateDialog = false
            }
        )
    }

    // 重命名对话框
    renameTarget?.let { target ->
        RenameDialog(
            title = I18n.t("instance.rename_title"),
            initialName = target.getName(),
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                vm.renameInstance(target.getInstanceId(), newName)
                renameTarget = null
            }
        )
    }

    // 复制对话框
    copyTarget?.let { target ->
        RenameDialog(
            title = I18n.t("instance.copy_title"),
            initialName = target.getName() + " (copy)",
            onDismiss = { copyTarget = null },
            onConfirm = { newName ->
                vm.copyInstance(target.getInstanceId(), newName)
                copyTarget = null
            }
        )
    }

    // 删除确认对话框
    deleteTarget?.let { target ->
        DangerConfirmDialog(
            title = I18n.t("instance.delete_title"),
            message = I18n.t("instance.delete_confirm", arrayOf(target.getName())),
            onDismiss = { deleteTarget = null },
            onConfirm = {
                vm.deleteInstance(target.getInstanceId())
                deleteTarget = null
            }
        )
    }

    if (showForeignImport) {
        ForeignLauncherDialog(vm, onDismiss = { showForeignImport = false })
    }

    // 导入结果显示对话框（展示模组清单，提示用户重新下载模组）
    importResult?.let { result ->
        AlertDialog(
            onDismissRequest = { importResult = null },
            title = { Text(I18n.t("instance.import_success_title")) },
            text = {
                Column {
                    Text(I18n.t("instance.import_success_desc", arrayOf(result.info.getName())))
                    if (result.mods.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            I18n.t("instance.import_mod_list", arrayOf(result.mods.size)),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            I18n.t("instance.import_mod_hint"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Spacer(Modifier.height(8.dp))
                        // 模组清单列表（限制高度，避免过长）
                        PmclLazyColumn(
                            modifier = Modifier.heightIn(max = 200.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(result.mods) { mod ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (mod.disabled) Icons.Filled.Block else Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (mod.disabled) MaterialTheme.colorScheme.outline
                                               else MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "${mod.name.ifEmpty { mod.modId }} ${mod.version}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { importResult = null }) {
                    Text(I18n.t("common.ok"))
                }
            }
        )
    }

    // 绑定账户对话框
    accountTarget?.let { target ->
        BindAccountDialog(
            instanceName = target.getName(),
            accounts = accounts,
            selectedUuid = target.getBoundAccountUuid(),
            onDismiss = { accountTarget = null },
            onConfirm = { uuid ->
                vm.bindAccountToInstance(target.getInstanceId(), uuid)
                accountTarget = null
            }
        )
    }
}

/**
 * 单个实例卡片：显示名称、版本、加载器、游玩信息，提供操作按钮。
 */
@Composable
private fun InstanceCard(
    info: InstanceInfo,
    isLaunching: Boolean,
    boundAccountName: String?,
    vm: LauncherViewModel,
    onLaunch: () -> Unit,
    onCopy: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onBindAccount: () -> Unit,
    onOpenDir: () -> Unit,
    onExport: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().glassCardBorder().cardSlot(cardSlotId("instance", info.getName()), info.getName()),
        shape = RoundedCornerShape(12.dp),
        colors = cardSlotColors(cardSlotId("instance", info.getName())),
        elevation = glassCardElevation()
    ) {
        val portrait = LocalPortrait.current
        Column(Modifier.padding(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 图标：优先显示自定义图标，无则按类型显示 Material 图标
            // H43: 文件存在性检查与位图解码移出 composition，避免同步 IO 卡顿
            var iconBitmap by remember(info) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
            LaunchedEffect(info) {
                iconBitmap = null
                iconBitmap = withContext(Dispatchers.IO) {
                    try {
                        val iconFile = vm.getInstanceIconFile(info) ?: return@withContext null
                        iconFile.toFile().inputStream().use { loadImageBitmap(it) }
                    } catch (_: Throwable) { null }
                }
            }
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    imageVector = if (info.getType() == InstanceInfo.Type.MODPACK)
                        Icons.Filled.Inventory2 else Icons.Filled.Dashboard,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.width(12.dp))

            // 信息列
            Column(modifier = Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        info.getName(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(8.dp))
                    // 类型标签
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                when {
                                    info.nativeClientId.isNotBlank() -> I18n.t("instance.type_community")
                                    info.getType() == InstanceInfo.Type.MODPACK -> I18n.t("instance.type_modpack")
                                    else -> I18n.t("instance.type_custom")
                                },
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        modifier = Modifier.height(22.dp)
                    )
                }
                Spacer(Modifier.height(2.dp))
                // 版本与加载器
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val baseVer = info.getBaseVersionId()
                    if (info.nativeClientId.isNotBlank() && baseVer.isNullOrEmpty()) {
                        Text(
                            I18n.t("instance.community_version"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (baseVer.isNullOrEmpty()) {
                        Text(
                            I18n.t("instance.missing_version"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Text(
                            baseVer,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    info.getLoader()?.let { loader ->
                        if (loader.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "· $loader" + (info.getLoaderVersion()?.let { " $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                // 绑定账户
                if (!boundAccountName.isNullOrEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Person,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            boundAccountName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                // 游玩信息
                if (info.getLastPlayedAt() > 0 || info.getTotalPlayTimeSeconds() > 0) {
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (info.getLastPlayedAt() > 0) {
                            Text(
                                I18n.t("instance.last_played", arrayOf(formatTime(info.getLastPlayedAt()))),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        } else {
                            Text(
                                I18n.t("instance.never_played"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                        if (info.getTotalPlayTimeSeconds() > 0) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                I18n.t("instance.play_time", arrayOf(formatDuration(info.getTotalPlayTimeSeconds()))),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }

            if (!portrait) InstanceCardActions(
                info, isLaunching, boundAccountName, vm,
                onLaunch, onCopy, onRename, onDelete, onBindAccount, onOpenDir, onExport
            )
            }
            if (portrait) {
                Spacer(Modifier.height(8.dp))
                InstanceCardActions(
                    info, isLaunching, boundAccountName, vm,
                    onLaunch, onCopy, onRename, onDelete, onBindAccount, onOpenDir, onExport
                )
            }
        }
    }
}

@Composable
private fun InstanceCardActions(
    info: InstanceInfo,
    isLaunching: Boolean,
    boundAccountName: String?,
    vm: LauncherViewModel,
    onLaunch: () -> Unit,
    onCopy: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onBindAccount: () -> Unit,
    onOpenDir: () -> Unit,
    onExport: () -> Unit,
) {
            Row(
                if (LocalPortrait.current) {
                    Modifier.pmclHorizontalScroll(androidx.compose.foundation.rememberScrollState())
                } else {
                    Modifier
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 打开目录
                IconButton(onClick = onOpenDir, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Folder, contentDescription = I18n.t("instance.open_dir"),
                        modifier = Modifier.size(18.dp))
                }
                // 绑定账户
                IconButton(onClick = onBindAccount, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Person, contentDescription = I18n.t("instance.bind_account"),
                        modifier = Modifier.size(18.dp),
                        tint = if (boundAccountName.isNullOrEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                               else MaterialTheme.colorScheme.primary)
                }
                // 更换图标
                IconButton(onClick = {
                    // 弹出文件选择器
                    val fd = FileDialog(java.awt.Frame(), I18n.t("instance.select_icon"), FileDialog.LOAD)
                    fd.setFilenameFilter { _, name -> name.lowercase().matches(Regex(".*\\.(png|jpg|jpeg|gif|webp)$")) }
                    fd.isVisible = true
                    val selectedFile = fd.file
                    val selectedDir = fd.directory
                    if (selectedFile != null && selectedDir != null) {
                        val path = java.nio.file.Paths.get(selectedDir, selectedFile)
                        vm.setInstanceIcon(info.getInstanceId(), path)
                    }
                }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Image, contentDescription = I18n.t("instance.change_icon"),
                        modifier = Modifier.size(18.dp),
                        tint = if (info.getIconPath().isNullOrEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                               else MaterialTheme.colorScheme.primary)
                }
                // 复制
                IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = I18n.t("instance.copy"),
                        modifier = Modifier.size(18.dp))
                }
                // 导出
                IconButton(onClick = onExport, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.IosShare, contentDescription = I18n.t("instance.export"),
                        modifier = Modifier.size(18.dp))
                }
                // 重命名
                IconButton(onClick = onRename, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Edit, contentDescription = I18n.t("instance.rename"),
                        modifier = Modifier.size(18.dp))
                }
                // 删除
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = I18n.t("instance.delete"),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.error)
                }
                // 启动按钮
                Button(
                    onClick = onLaunch,
                    enabled = info.isLaunchable() && !isLaunching,
                    modifier = Modifier.padding(start = 4.dp)
                ) {
                    if (isLaunching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null,
                            modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("instance.launch"))
                }
            }
}

/**
 * 创建实例对话框：输入名称、选择基础版本、可选加载器。
 * 加载器名单与安装窗口相同，包含 Forbric、ECXP-Forbric+ 以及其余已接入的加载器。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateInstanceDialog(
    localVersionIds: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (name: String, baseVersionId: String, loader: String?, loaderVersion: String?) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var selectedVersion by remember { mutableStateOf(localVersionIds.firstOrNull() ?: "") }
    var expanded by remember { mutableStateOf(false) }
    var loaderExpanded by remember { mutableStateOf(false) }
    val loaderEntries = remember { installPromptLoaderEntries() }
    var selectedLoader by remember { mutableStateOf(0) }
    var loaderVersion by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("instance.create_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    I18n.t("instance.create_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // 实例名称
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(I18n.t("instance.name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                // 基础版本下拉。整栏可点，不只是右侧箭头。
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = selectedVersion,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(I18n.t("instance.base_version")) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        modifier = Modifier.heightIn(max = 320.dp)
                    ) {
                        localVersionIds.forEach { vid ->
                            DropdownMenuItem(
                                text = { Text(vid) },
                                onClick = {
                                    selectedVersion = vid
                                    expanded = false
                                }
                            )
                        }
                    }
                }
                // 模组加载器下拉，名单与安装窗口一致。
                ExposedDropdownMenuBox(
                    expanded = loaderExpanded,
                    onExpandedChange = { loaderExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = loaderEntries[selectedLoader].label,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(I18n.t("instance.loader")) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = loaderExpanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = loaderExpanded,
                        onDismissRequest = { loaderExpanded = false },
                        modifier = Modifier.heightIn(max = 320.dp)
                    ) {
                        loaderEntries.forEachIndexed { idx, entry ->
                            DropdownMenuItem(
                                text = { Text(entry.label) },
                                onClick = {
                                    selectedLoader = idx
                                    loaderExpanded = false
                                }
                            )
                        }
                    }
                }
                // 加载器版本（仅当选择了具体加载器时显示）
                if (selectedLoader > 0) {
                    OutlinedTextField(
                        value = loaderVersion,
                        onValueChange = { loaderVersion = it },
                        label = { Text(I18n.t("instance.loader_version")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isBlank() || selectedVersion.isBlank()) return@Button
                    val loaderName = loaderEntries[selectedLoader].loader?.displayName
                    val lVer = if (loaderName != null && loaderVersion.isNotBlank()) loaderVersion else null
                    onConfirm(name.trim(), selectedVersion, loaderName, lVer)
                },
                enabled = name.isNotBlank() && selectedVersion.isNotBlank()
            ) {
                Text(I18n.t("common.confirm"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(I18n.t("common.cancel"))
            }
        }
    )
}

/**
 * 通用重命名/复制输入对话框。
 */
@Composable
private fun RenameDialog(
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(I18n.t("instance.name")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(I18n.t("common.confirm"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(I18n.t("common.cancel"))
            }
        }
    )
}

/**
 * 绑定账户对话框：选择一个已登录账户绑定到实例，或清除绑定。
 */
@Composable
private fun BindAccountDialog(
    instanceName: String,
    accounts: List<com.pmcl.core.auth.Account>,
    selectedUuid: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var selected by remember { mutableStateOf(selectedUuid) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("instance.bind_account_title", arrayOf(instanceName))) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    I18n.t("instance.bind_account_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                // 不绑定（使用全局默认账户）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selected.isEmpty(),
                        onClick = { selected = "" }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(I18n.t("instance.bind_account_default"))
                }
                // 已登录账户列表
                if (accounts.isEmpty()) {
                    Text(
                        I18n.t("instance.bind_account_no_accounts"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    accounts.forEach { acc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected == acc.getUuid(),
                                onClick = { selected = acc.getUuid() }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    acc.getUsername(),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    acc.getType().toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selected) }) {
                Text(I18n.t("common.confirm"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(I18n.t("common.cancel"))
            }
        }
    )
}

/** 格式化时间戳为 yyyy-MM-dd */
private fun formatTime(millis: Long): String {
    if (millis <= 0) return ""
    val cal = java.util.Calendar.getInstance()
    cal.timeInMillis = millis
    return String.format(
        "%04d-%02d-%02d",
        cal.get(java.util.Calendar.YEAR),
        cal.get(java.util.Calendar.MONTH) + 1,
        cal.get(java.util.Calendar.DAY_OF_MONTH)
    )
}

/** 格式化秒数为 xh xm xs */
private fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "0s"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return buildString {
        if (h > 0) append("${h}h ")
        if (m > 0) append("${m}m ")
        if (s > 0 || (h == 0L && m == 0L)) append("${s}s")
    }.trim()
}

@Composable
private fun ForeignLauncherDialog(vm: LauncherViewModel, onDismiss: () -> Unit) {
    var extra by remember { mutableStateOf<java.nio.file.Path?>(null) }
    var found by remember { mutableStateOf<List<ForeignLauncherImport.Found>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var scanning by remember { mutableStateOf(true) }
    LaunchedEffect(extra) {
        scanning = true
        val result = withContext(Dispatchers.IO) {
            val dirs = ForeignLauncherImport.suggest(
                java.nio.file.Paths.get(System.getProperty("user.home"))
            ).toMutableList()
            val picked = extra
            if (picked != null && dirs.none { it.toAbsolutePath().normalize() == picked.toAbsolutePath().normalize() }) {
                dirs.add(picked)
            }
            val all = linkedMapOf<String, ForeignLauncherImport.Found>()
            for (dir in dirs) {
                for (item in ForeignLauncherImport.scan(dir)) {
                    all.putIfAbsent(item.gameDir.toAbsolutePath().normalize().toString(), item)
                }
            }
            all.values.toList()
        }
        found = result
        val still = result.map { it.gameDir.toAbsolutePath().normalize().toString() }.toSet()
        selected = selected.intersect(still)
        scanning = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("instance.import_foreign_title")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    I18n.t("instance.import_foreign_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    val chooser = javax.swing.JFileChooser()
                    chooser.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
                    chooser.dialogTitle = I18n.t("instance.import_foreign_pick")
                    if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                        extra = chooser.selectedFile.toPath()
                    }
                }) { Text(I18n.t("instance.import_foreign_pick")) }
                Spacer(Modifier.height(8.dp))
                if (scanning) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(I18n.t("instance.import_foreign_scanning"))
                    }
                } else if (found.isEmpty()) {
                    Text(I18n.t("instance.import_foreign_empty"))
                } else {
                    found.forEach { item ->
                        val key = item.gameDir.toAbsolutePath().normalize().toString()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = key in selected,
                                onCheckedChange = { checked ->
                                    selected = if (checked) selected + key else selected - key
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOf(item.sourceLabel(), item.gameVersion, item.loader)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !scanning && selected.isNotEmpty(),
                onClick = {
                    val chosen = found.filter { it.gameDir.toAbsolutePath().normalize().toString() in selected }
                    vm.importForeignLaunchers(chosen)
                    onDismiss()
                }
            ) { Text(I18n.t("instance.import_foreign_go")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}
