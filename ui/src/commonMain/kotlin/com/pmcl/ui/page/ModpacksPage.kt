package com.pmcl.ui.page
import com.pmcl.ui.widget.islandPageClearance
import com.pmcl.ui.widget.PmclLazyColumn
import com.pmcl.ui.widget.pmclVerticalScroll

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.ui.widget.DangerConfirmDialog
import com.pmcl.core.install.InstallProgress
import com.pmcl.core.modpack.ModpackManager
import com.pmcl.core.modpack.ThirdPartyPackCatalog
import com.pmcl.ui.animation.TypewriterTitle
import com.pmcl.ui.theme.LocalThemeState
import com.pmcl.ui.theme.cardSlot
import com.pmcl.ui.theme.cardSlotColors
import com.pmcl.ui.theme.cardSlotId
import com.pmcl.ui.theme.glassCardBorder
import com.pmcl.ui.theme.glassCardColors
import com.pmcl.ui.theme.glassCardElevation
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.installCatalogPack
import com.pmcl.ui.viewmodel.loadCatalogReleases
import com.pmcl.ui.viewmodel.searchPackCatalog
import java.awt.FileDialog
import java.awt.Frame
import java.io.FilenameFilter

@Composable
fun ModpacksPage(vm: LauncherViewModel) {
    val modpacks by vm.modpacks.collectAsState()
    val status by vm.status.collectAsState()
    val progress by vm.modpackProgress.collectAsState()
    val busy by vm.modpackBusy.collectAsState()
    val selectedVersion by vm.selectedVersion.collectAsState()
    val contentTarget by vm.contentTarget.collectAsState()
    val manageVersion = contentTarget?.versionId?.takeIf { it.isNotBlank() } ?: selectedVersion
    val updateChecking by vm.modpackUpdateChecking.collectAsState()
    val updateResult by vm.modpackUpdateResult.collectAsState()

    var showImportDialog by remember { mutableStateOf(false) }
    var showCatalog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    // 详情对话框状态
    var detailModpack by remember { mutableStateOf<ModpackManager.InstalledModpack?>(null) }
    // 批量操作状态
    var selectionMode by remember { mutableStateOf(false) }
    var selectedModpacks by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    // 卡片过滤状态（点击 gameVersion / loader / source chip 切换"仅显示该 X"）
    var filterGameVersion by remember { mutableStateOf<String?>(null) }
    var filterLoader by remember { mutableStateOf<String?>(null) }
    var filterSource by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { vm.refreshModpacks() }

    // 应用过滤
    val filteredModpacks = remember(modpacks, filterGameVersion, filterLoader, filterSource) {
        modpacks.filter { mp ->
            (filterGameVersion == null || mp.gameVersion == filterGameVersion) &&
            (filterLoader == null || mp.loader == filterLoader) &&
            (filterSource == null || mp.source == filterSource)
        }
    }

    Column(Modifier.fillMaxSize().islandPageClearance().padding(16.dp)) {
        // 顶部操作栏
        Row(verticalAlignment = Alignment.CenterVertically) {
            TypewriterTitle(
                I18n.t("modpack.title"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (selectionMode) {
                // 批量模式：显示已选数量 + 批量删除按钮 + 取消
                Text(I18n.t("common.selected_count", selectedModpacks.size),
                     style = MaterialTheme.typography.labelMedium,
                     color = MaterialTheme.colorScheme.primary,
                     fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { showBatchDeleteConfirm = true },
                    enabled = selectedModpacks.isNotEmpty() && !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("common.delete_all"))
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    selectionMode = false
                    selectedModpacks = emptySet()
                }) { Text(I18n.t("common.cancel")) }
            } else {
                // 正常模式：批量操作开关 + 刷新 + 导入 + 导出
                FilterChip(
                    selected = false,
                    onClick = { selectionMode = true },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null,
                                 modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(I18n.t("common.batch_actions"))
                        }
                    }
                )
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { vm.refreshModpacks() }, enabled = !busy) {
                    Icon(Icons.Filled.Refresh, contentDescription = I18n.t("common.refresh"))
                }
                Button(
                    onClick = { showImportDialog = true },
                    enabled = !busy,
                    modifier = Modifier.padding(start = 8.dp)
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("common.import"))
                }
                Button(
                    onClick = { showCatalog = true },
                    enabled = !busy,
                    modifier = Modifier.padding(start = 8.dp)
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("modpack.catalog"))
                }
                Button(
                    onClick = { showExportDialog = true },
                    enabled = !busy && manageVersion != null,
                    modifier = Modifier.padding(start = 8.dp)
                ) {
                    Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("common.export"))
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // 过滤提示条（仅当任一过滤生效时显示）
        if (filterGameVersion != null || filterLoader != null || filterSource != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(I18n.t("search.results_count", filteredModpacks.size),
                     style = MaterialTheme.typography.labelSmall,
                     color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    filterGameVersion = null
                    filterLoader = null
                    filterSource = null
                }) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(I18n.t("common.clear_selection"),
                         style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        // 进度条
        if (progress != null) {
            val p = progress!!
            Card(Modifier.fillMaxWidth().glassCardBorder(12.dp).cardSlot("modpack.progress", "整合包进度"), shape = RoundedCornerShape(12.dp), colors = cardSlotColors("modpack.progress"), elevation = glassCardElevation()) {
                Column(Modifier.padding(12.dp)) {
                    Text(p.getMessage() ?: I18n.t("common.processing"), style = MaterialTheme.typography.bodySmall)
                    if (p.getTotal() > 0) {
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { if (p.getTotal() > 0) p.getCompleted().toFloat() / p.getTotal() else 0f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // 整合包列表
        if (modpacks.isEmpty() && !busy) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Inventory2, contentDescription = null,
                         modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(8.dp))
                    Text(I18n.t("modpack.empty"), color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(4.dp))
                    Text(I18n.t("modpack.empty_hint"),
                         style = MaterialTheme.typography.labelSmall,
                         color = MaterialTheme.colorScheme.outline)
                }
            }
        } else {
            PmclLazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                itemsIndexed(filteredModpacks, key = { _, m -> m.instanceDir.toString() }) { _, mp ->
                    val isSelected = selectionMode && mp.directoryName in selectedModpacks
                    ModpackCard(
                        vm = vm,
                        mp = mp,
                        busy = busy,
                        updateChecking = updateChecking,
                        selectionMode = selectionMode,
                        isSelected = isSelected,
                        onToggleSelect = {
                            selectedModpacks = if (mp.directoryName in selectedModpacks) selectedModpacks - mp.directoryName
                                               else selectedModpacks + mp.directoryName
                        },
                        onShowDetail = { detailModpack = mp },
                        filterGameVersion = filterGameVersion,
                        filterLoader = filterLoader,
                        filterSource = filterSource,
                        onToggleFilterGameVersion = { v ->
                            filterGameVersion = if (filterGameVersion == v) null else v
                        },
                        onToggleFilterLoader = { l ->
                            filterLoader = if (filterLoader == l) null else l
                        },
                        onToggleFilterSource = { s ->
                            filterSource = if (filterSource == s) null else s
                        }
                    )
                }
            }
        }
    }

    // 导入对话框
    if (showCatalog) {
        PackCatalogDialog(vm, onDismiss = { showCatalog = false })
    }
    if (showImportDialog) {
        ImportModpackDialog(
            onDismiss = { showImportDialog = false },
            onConfirm = { path ->
                showImportDialog = false
                vm.importModpack(path)
            }
        )
    }

    // 导出对话框
    if (showExportDialog) {
        ExportModpackDialog(
            versionId = manageVersion ?: "",
            onDismiss = { showExportDialog = false },
            onConfirm = { path, format ->
                showExportDialog = false
                vm.exportModpack(path, format)
            }
        )
    }

    // 详情对话框
    detailModpack?.let { mp ->
        ModpackDetailDialog(mp, onDismiss = { detailModpack = null })
    }

    // 批量删除确认对话框
    if (showBatchDeleteConfirm) {
        DangerConfirmDialog(
            title = I18n.t("common.delete_all"),
            message = I18n.t("modpack.batch_delete_confirm", selectedModpacks.size),
            onDismiss = { showBatchDeleteConfirm = false },
            onConfirm = {
                val toDelete = selectedModpacks.toList()
                selectionMode = false
                selectedModpacks = emptySet()
                showBatchDeleteConfirm = false
                toDelete.forEach { name -> vm.deleteModpack(name) }
            }
        )
    }

    // 更新检查结果对话框
    updateResult?.let { result ->
        ModpackUpdateDialog(
            result = result,
            onDismiss = { vm.clearModpackUpdateResult() }
        )
    }
}

@Composable
private fun ModpackCard(
    vm: LauncherViewModel,
    mp: ModpackManager.InstalledModpack,
    busy: Boolean,
    updateChecking: Boolean,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onShowDetail: () -> Unit = {},
    filterGameVersion: String? = null,
    filterLoader: String? = null,
    filterSource: String? = null,
    onToggleFilterGameVersion: (String) -> Unit = {},
    onToggleFilterLoader: (String) -> Unit = {},
    onToggleFilterSource: (String) -> Unit = {}
) {
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val packSlot = cardSlotId("modpack", mp.name)

    Card(Modifier.fillMaxWidth().glassCardBorder(12.dp).cardSlot(packSlot, mp.name), shape = RoundedCornerShape(12.dp), colors = cardSlotColors(packSlot), elevation = glassCardElevation()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 批量选择框
            if (selectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelect() },
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
            }
            Icon(Icons.Filled.Inventory2, contentDescription = null,
                 tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // 整合包名（点击打开详情）
                Text(mp.name, fontWeight = FontWeight.SemiBold, maxLines = 1,
                     overflow = TextOverflow.Ellipsis,
                     modifier = Modifier.clickable { onShowDetail() })
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // gameVersion：FilterChip 切换"仅显示该 gameVersion"
                    FilterChip(
                        selected = filterGameVersion == mp.gameVersion,
                        onClick = { onToggleFilterGameVersion(mp.gameVersion) },
                        label = { Text(mp.gameVersion, style = MaterialTheme.typography.labelSmall) }
                    )
                    if (mp.loader.isNotEmpty()) {
                        Spacer(Modifier.width(4.dp))
                        // loader：FilterChip 切换"仅显示该 loader"
                        FilterChip(
                            selected = filterLoader == mp.loader,
                            onClick = { onToggleFilterLoader(mp.loader) },
                            label = { Text(mp.loader, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    // modCount：不可点击的普通 Surface 标签（点击无意义）
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            I18n.t("modpack.mod_count", mp.modCount),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    if (mp.source.isNotEmpty()) {
                        Spacer(Modifier.width(4.dp))
                        // source：FilterChip 切换"仅显示该来源"
                        FilterChip(
                            selected = filterSource == mp.source,
                            onClick = { onToggleFilterSource(mp.source) },
                            label = { Text(I18n.t("modpack.source", mp.source),
                                     style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }
            // 检查更新 + 删除按钮（批量模式下隐藏）
            if (!selectionMode) {
                IconButton(
                    onClick = { vm.checkModpackUpdates(mp.directoryName) },
                    enabled = !busy && !updateChecking
                ) {
                    if (updateChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.SystemUpdate, contentDescription = I18n.t("modpack.check_update"),
                             modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = { showDeleteConfirm = true }, enabled = !busy) {
                    Icon(Icons.Filled.Delete, contentDescription = I18n.t("common.delete"),
                         tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showDeleteConfirm) {
        DangerConfirmDialog(
            title = I18n.t("modpack.delete_title"),
            message = I18n.t("modpack.delete_confirm", mp.name),
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                showDeleteConfirm = false
                vm.deleteModpack(mp.directoryName)
            }
        )
    }
}

/**
 * 整合包详情对话框：显示 name / gameVersion / loader / modCount / source / instanceDir。
 */
@Composable
private fun ModpackDetailDialog(
    mp: ModpackManager.InstalledModpack,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("modpack.detail_title"), fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.pmclVerticalScroll(rememberScrollState())) {
                Text(mp.name, style = MaterialTheme.typography.titleSmall,
                     fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(I18n.t("modpack.detail_game_version", mp.gameVersion.ifEmpty { "-" }),
                     style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(I18n.t("modpack.detail_loader", mp.loader.ifEmpty { "-" }),
                     style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(I18n.t("modpack.detail_mod_count", mp.modCount),
                     style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(I18n.t("modpack.detail_source", mp.source.ifEmpty { "-" }),
                     style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(I18n.t("modpack.detail_dir", mp.instanceDir.toString()),
                     style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.outline,
                     overflow = TextOverflow.Ellipsis,
                     maxLines = 3)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.close")) }
        }
    )
}

/**
 * 整合包更新检查结果对话框：显示有更新的 mod 列表。
 */
@Composable
private fun ModpackUpdateDialog(
    result: ModpackManager.ModpackUpdateResult,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("modpack.update_result_title", result.instanceName)) },
        text = {
            Column {
                if (!result.isSuccess()) {
                    Text(
                        result.error ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else if (!result.hasUpdates()) {
                    Text(
                        I18n.t("modpack.update_no_updates", result.totalChecked),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        I18n.t("modpack.update_has_updates", result.updates.size, result.totalChecked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    // 有更新的 mod 列表
                    PmclLazyColumn(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.heightIn(max = 300.dp)
                    ) {
                        items(result.updates.size) { idx ->
                            val u = result.updates[idx]
                            Surface(
                                tonalElevation = 1.dp,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(8.dp)) {
                                    Text(
                                        u.fileName,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            u.currentVersion.ifEmpty { I18n.t("modpack.update_unknown") },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Icon(Icons.Filled.ArrowForward,
                                            contentDescription = null,
                                            modifier = Modifier.size(12.dp).padding(horizontal = 4.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            u.latestVersion,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.confirm")) }
        }
    )
}

@Composable
private fun ImportModpackDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var path by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("modpack.import_title")) },
        text = {
            Column {
                Text(I18n.t("modpack.import_hint"),
                     style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(I18n.t("modpack.file_path")) },
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = {
                            val fd = FileDialog(null as Frame?, I18n.t("modpack.select_file"), FileDialog.LOAD)
                            fd.filenameFilter = FilenameFilter { _, name ->
                                name.endsWith(".mrpack") || name.endsWith(".zip")
                            }
                            fd.isVisible = true
                            if (fd.file != null) {
                                path = java.io.File(fd.directory, fd.file).absolutePath
                            }
                        }) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = I18n.t("common.browse"))
                        }
                    }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (path.isNotEmpty()) onConfirm(path) },
                enabled = path.isNotEmpty()
            ) { Text(I18n.t("common.import")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}

@Composable
private fun ExportModpackDialog(
    versionId: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var path by remember { mutableStateOf("") }
    // 0 = Modrinth (.mrpack)，1 = CurseForge (.zip)
    var format by remember { mutableStateOf(0) }

    LaunchedEffect(versionId, format) {
        val home = System.getProperty("user.home")
        val downloads = java.nio.file.Paths.get(home, "Downloads").toString()
        path = if (format == 0) "$downloads/$versionId.mrpack"
               else "$downloads/$versionId.zip"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("modpack.export_title")) },
        text = {
            Column {
                Text(I18n.t("modpack.export_hint", versionId),
                     style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                // 格式选择
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = format == 0,
                        onClick = { format = 0 },
                        label = { Text("Modrinth (.mrpack)") }
                    )
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        selected = format == 1,
                        onClick = { format = 1 },
                        label = { Text("CurseForge (.zip)") }
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(I18n.t("modpack.save_path")) },
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = {
                            val fd = FileDialog(null as Frame?, I18n.t("modpack.save_file"), FileDialog.SAVE)
                            fd.file = if (format == 0) "$versionId.mrpack" else "$versionId.zip"
                            fd.filenameFilter = FilenameFilter { _, name ->
                                name.endsWith(".mrpack") || name.endsWith(".zip")
                            }
                            fd.isVisible = true
                            if (fd.file != null) {
                                path = java.io.File(fd.directory, fd.file).absolutePath
                            }
                        }) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = I18n.t("common.browse"))
                        }
                    }
                )
                Spacer(Modifier.height(4.dp))
                Text(if (format == 0) I18n.t("modpack.export_content")
                     else I18n.t("modpack.export_content_cf"),
                     style = MaterialTheme.typography.labelSmall,
                     color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (path.isNotEmpty()) {
                        val fmt = if (format == 0) "modrinth" else "curseforge"
                        onConfirm(path, fmt)
                    }
                },
                enabled = path.isNotEmpty()
            ) { Text(I18n.t("common.export")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}

@Composable
private fun PackCatalogDialog(vm: LauncherViewModel, onDismiss: () -> Unit) {
    var source by remember { mutableStateOf("ftb") }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ThirdPartyPackCatalog.Pack?>(null) }
    var chosen by remember { mutableStateOf<ThirdPartyPackCatalog.Release?>(null) }
    val packs by vm.catalogPacks.collectAsState()
    val releases by vm.catalogReleases.collectAsState()
    val busy by vm.catalogBusy.collectAsState()
    LaunchedEffect(source) {
        selected = null
        chosen = null
        vm.searchPackCatalog(source, query)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("modpack.catalog")) },
        text = {
            Column(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(I18n.t("modpack.catalog_hint"), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ftb" to "FTB", "technic" to "Technic", "atlauncher" to "ATLauncher").forEach { (id, label) ->
                        FilterChip(selected = source == id, onClick = { source = id }, label = { Text(label) })
                    }
                }
                OutlinedTextField(
                    query, { query = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = { vm.searchPackCatalog(source, query) }, enabled = !busy) {
                            Icon(Icons.Filled.Search, contentDescription = I18n.t("common.search"))
                        }
                    }
                )
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    packs.forEach { pack ->
                        Text(
                            pack.name + if (pack.gameVersion.isBlank()) "" else " · " + pack.gameVersion,
                            modifier = Modifier.fillMaxWidth().clickable {
                                selected = pack
                                chosen = null
                                vm.loadCatalogReleases(pack)
                            }.padding(vertical = 4.dp),
                            fontWeight = if (selected?.id == pack.id) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (releases.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        releases.forEach { release ->
                            Text(
                                release.name + " · " + release.gameVersion + " " + release.loader,
                                modifier = Modifier.fillMaxWidth().clickable { chosen = release }.padding(vertical = 4.dp),
                                fontWeight = if (chosen?.id == release.id) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected != null && chosen != null && !busy,
                onClick = {
                    val pack = selected ?: return@TextButton
                    val release = chosen ?: return@TextButton
                    vm.installCatalogPack(pack, release)
                    onDismiss()
                }
            ) { Text(I18n.t("modpack.catalog_install")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
        }
    )
}
