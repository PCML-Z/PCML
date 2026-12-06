package com.pmcl.ui.page

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.migration.MigrationManager
import com.pmcl.ui.theme.glassCardBorder
import com.pmcl.ui.theme.glassCardColors
import com.pmcl.ui.theme.glassCardElevation
import com.pmcl.ui.viewmodel.LauncherViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 设置里的数据导入：从其他启动器拷 versions / libraries / assets。
 */
@Composable
fun DataImportSection(vm: LauncherViewModel) {
    val sources by vm.migrationSources.collectAsState()
    val scanning by vm.migrationScanning.collectAsState()
    val migrating by vm.migrating.collectAsState()
    val progress by vm.migrationProgress.collectAsState()
    val outcome by vm.migrationOutcome.collectAsState()
    val activeKey by vm.activeMigrationKey.collectAsState()
    var picking by remember { mutableStateOf<MigrationManager.Source?>(null) }

    LaunchedEffect(Unit) {
        if (sources.isEmpty() && !scanning) vm.detectMigrationSources()
    }

    Card(
        modifier = Modifier.fillMaxWidth().glassCardBorder(),
        shape = RoundedCornerShape(8.dp),
        colors = glassCardColors(),
        elevation = glassCardElevation()
    ) {
        Column(Modifier.padding(16.dp)) {
        Text(
            I18n.t("migration.heading"),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )

        Spacer(Modifier.height(12.dp))

        when {
            scanning && sources.isEmpty() -> {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            sources.isEmpty() -> {
                Text(
                    I18n.t("migration.no_source"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sources.forEach { src ->
                        val key = src.getGameRoot()?.toString() ?: src.getName()
                        MigrationCard(
                            source = src,
                            migrating = migrating,
                            isActive = activeKey == key,
                            progress = progress,
                            imported = outcome[key],
                            onImport = { picking = src }
                        )
                    }
                }
            }
        }

        }
    }
    picking?.let { src ->
        MigrationPickDialog(
            source = src,
            onDismiss = { picking = null },
            onKeep = {
                vm.useMinecraftRootInPlace(src.getGameRoot()?.toString().orEmpty())
                picking = null
            },
            onCopy = { ids, shared ->
                vm.migrateSelected(src, ids, shared)
                picking = null
            }
        )
    }
}

@Composable
private fun MigrationPickDialog(
    source: MigrationManager.Source,
    onDismiss: () -> Unit,
    onKeep: () -> Unit,
    onCopy: (Set<String>, Boolean) -> Unit
) {
    var versions by remember(source) { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember(source) { mutableStateOf<Set<String>>(emptySet()) }
    var copyShared by remember(source) { mutableStateOf(false) }
    var loading by remember(source) { mutableStateOf(true) }
    LaunchedEffect(source) {
        versions = withContext(Dispatchers.IO) {
            MigrationManager.listVersionIds(source.getGameRoot())
        }
        loading = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.t("migration.pick_title")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    I18n.t("migration.pick_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val path = source.getGameRoot()?.toString().orEmpty()
                if (path.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        path,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    versions.isEmpty() -> Text(I18n.t("migration.pick_empty"))
                    else -> versions.forEach { id ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = id in selected,
                                onCheckedChange = { on ->
                                    selected = if (on) selected + id else selected - id
                                }
                            )
                            Text(id, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = copyShared, onCheckedChange = { copyShared = it })
                    Column {
                        Text(I18n.t("migration.pick_shared"))
                        Text(
                            I18n.t("migration.pick_shared_hint"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !loading && selected.isNotEmpty(),
                onClick = { onCopy(selected, copyShared) }
            ) { Text(I18n.t("migration.pick_copy")) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onKeep) { Text(I18n.t("migration.pick_use")) }
                TextButton(onClick = onDismiss) { Text(I18n.t("common.cancel")) }
            }
        }
    )
}

@Composable
private fun MigrationCard(
    source: MigrationManager.Source,
    migrating: Boolean,
    isActive: Boolean,
    progress: String,
    imported: Boolean?,
    onImport: () -> Unit
) {
    val sizeBytes by produceState(source.getEstimatedSize(), source) {
        value = source.getEstimatedSize()
        if (value <= 0L) {
            runCatching {
                value = withContext(Dispatchers.IO) { source.getEstimatedSizeFuture().get() }
            }
        }
    }
    val path = source.getGameRoot()?.toString().orEmpty()

    Card(
        modifier = Modifier.fillMaxWidth().glassCardBorder(),
        shape = RoundedCornerShape(8.dp),
        colors = glassCardColors(),
        elevation = glassCardElevation()
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        source.getName(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (path.isNotEmpty()) {
                        Text(
                            path,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (sizeBytes > 0L) {
                        Text(
                            MigrationManager.formatSize(sizeBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                when {
                    imported == true -> {
                        Text(
                            I18n.t("migration.done"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    imported == false && !isActive -> {
                        TextButton(
                            onClick = onImport,
                            enabled = !migrating,
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text(I18n.t("common.retry"))
                        }
                    }
                    isActive -> {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                    else -> {
                        OutlinedButton(
                            onClick = onImport,
                            enabled = !migrating,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(I18n.t("common.import"))
                        }
                    }
                }
            }
            if (isActive && progress.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    progress,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
