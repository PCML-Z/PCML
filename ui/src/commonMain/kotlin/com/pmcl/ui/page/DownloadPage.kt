@file:OptIn(ExperimentalFoundationApi::class)
package com.pmcl.ui.page
import com.pmcl.ui.widget.islandPageClearance
import com.pmcl.ui.widget.PmclLazyColumn

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.compliance.DownloadCompliance
import com.pmcl.ui.animation.LocalPortrait
import com.pmcl.ui.animation.TypewriterTitle
import com.pmcl.core.modloader.ModLoader
import com.pmcl.core.version.MinecraftVersionIds
import com.pmcl.ui.modloader.LoaderTargetGameDialog
import com.pmcl.ui.animation.StaggeredAppear
import com.pmcl.ui.theme.LocalThemeState
import com.pmcl.ui.theme.glassCardBorder
import com.pmcl.ui.theme.glassCardColors
import com.pmcl.ui.theme.glassCardElevation
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.markMicrosoftConsentAccepted
import com.pmcl.ui.widget.VersionTypeIcon

private const val TAB_FORBRIC = 5
private const val TAB_ECXP = 6
private const val TAB_NATIVE = 7

private data class PendingLoaderInstall(
    val loader: ModLoader,
    val loaderVersion: String,
    val gameVersion: String
)

private fun downloadTabLoader(tab: Int): ModLoader = when (tab) {
    1 -> ModLoader.FABRIC
    2 -> ModLoader.QUILT
    3 -> ModLoader.FORGE
    4 -> ModLoader.NEOFORGE
    TAB_ECXP -> ModLoader.ECXP_FORBRIC
    else -> ModLoader.FORBRIC
}

@Composable
fun DownloadPage(vm: LauncherViewModel) {
    val versions by vm.versions.collectAsState()
    val installing by vm.installing.collectAsState()
    val progress by vm.installProgress.collectAsState()
    val status by vm.status.collectAsState()
    val modLoaderVersions by vm.modLoaderVersions.collectAsState()

    var tab by remember { mutableStateOf(0) } // 0=Vanilla 1=Fabric 2=Quilt 3=Forge 4=NeoForge 5=Forbric 6=ECXP-Forbric+
    var selectedGameVersion by remember { mutableStateOf("1.20.4") }
    var selectedLoaderVersion by remember { mutableStateOf<String?>(null) }
    var pendingLoader by remember { mutableStateOf<PendingLoaderInstall?>(null) }
    // 版本分类筛选：0=全部 1=正式版 2=快照 3=旧版Beta 4=旧版Alpha
    var versionCategory by remember { mutableStateOf(1) }
    // 版本搜索关键字
    var searchQuery by remember { mutableStateOf("") }
    // 正版验证前的知情同意弹窗（两份协议各自滚到底并勾选）
    var showPremiumConsent by remember { mutableStateOf(false) }

    if (showPremiumConsent) {
        PremiumConsentDialog(
            onAccept = {
                showPremiumConsent = false
                // 三步协议已在下载页走完，账号页的微软登录不再重复弹窗
                vm.markMicrosoftConsentAccepted()
                vm.requestSecondaryNav("accounts", "microsoft")
            },
            onDismiss = { showPremiumConsent = false }
        )
    }

    LaunchedEffect(Unit) { if (versions.isEmpty()) vm.refreshVersions() }

    pendingLoader?.let { pending ->
        LoaderTargetGameDialog(
            suggested = pending.gameVersion.ifBlank {
                MinecraftVersionIds.gameVersion(selectedGameVersion)
            },
            vm = vm,
            confirmLabel = I18n.t("launch.loader_target_confirm"),
            onDismiss = { pendingLoader = null },
            onConfirm = { game ->
                vm.enqueueModLoaderInstall(pending.loader.name, game, pending.loaderVersion)
                pendingLoader = null
            }
        )
    }

    Column(Modifier.fillMaxSize().islandPageClearance().padding(16.dp)) {
        TypewriterTitle(I18n.t("download.page_title"))
        Spacer(Modifier.height(16.dp))

        // 实时检测：进入页面即刷新当前网络归属（VM 后台亦持续刷新），结果经 StateFlow 推送
        val restricted by vm.downloadRestricted.collectAsState()
        val account by vm.account.collectAsState()
        // 正版账户验证后可下载游戏本体；社区客户端不适用该豁免，仍按地区限制
        val genuine = account?.isGenuine == true
        LaunchedEffect(Unit) { vm.refreshCompliance() }

        // Tab 选择。竖屏列窄，标签改成可横滑，避免八个名字挤在一行里。
        val loaderTabs: @Composable () -> Unit = {
            listOf(
                "Vanilla", "Fabric", "Quilt", "Forge", "NeoForge", "Forbric", "ECXP-Forbric+",
                I18n.t("native.tab")
            ).forEachIndexed { i, label ->
                Tab(selected = tab == i, onClick = {
                    tab = i
                    selectedLoaderVersion = null
                    if (i == TAB_FORBRIC || i == TAB_ECXP) selectedGameVersion = "26.2"
                    if (i in 1..TAB_ECXP) {
                        val game = when (i) {
                            TAB_FORBRIC -> "26.2"
                            TAB_ECXP -> selectedGameVersion
                            else -> selectedGameVersion
                        }
                        vm.listModLoaderVersions(downloadTabLoader(i), game)
                    }
                }) { Text(label, Modifier.padding(horizontal = 12.dp, vertical = 10.dp), maxLines = 1) }
            }
        }
        if (LocalPortrait.current) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) { loaderTabs() }
        } else {
            TabRow(selectedTabIndex = tab) { loaderTabs() }
        }

        Spacer(Modifier.height(16.dp))

        // 合规限制：受限地区不提供游戏本体与社区客户端下载，在原列表位置显示政策提示。
        // 例外：已用微软正版账户验证的用户可下载游戏本体（社区客户端不在豁免范围内）。
        // 必须在 TAB_NATIVE 分支之前——社区客户端同样属于受限的下载服务
        if (restricted && (tab == TAB_NATIVE || !genuine)) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Icon(
                        Icons.Filled.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        I18n.t(DownloadCompliance.restrictionNoticeKey()),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                    if (tab != TAB_NATIVE) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            I18n.t("download.premium_unlock_hint"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(12.dp))
                        // 先签免责与授权协议，同意后才跳到账号页的微软登录区
                        Button(onClick = { showPremiumConsent = true }) {
                            Icon(
                                Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(I18n.t("download.premium_verify_account"))
                        }
                    }
                }
            }
            return@Column
        }

        if (restricted && genuine) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    I18n.t("download.premium_unlocked"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (tab == TAB_NATIVE) {
            NativeClientDownloadPage(vm, Modifier.weight(1f))
            return@Column
        }

        // 进度条
        if (installing && progress != null) {
            val p = progress ?: return@Column
            Card(Modifier.fillMaxWidth().glassCardBorder(), colors = glassCardColors(), elevation = glassCardElevation()) {
                Column(Modifier.padding(12.dp)) {
                    Text(p.getMessage() ?: "", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (p.percent() / 100f).toFloat() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // 版本输入
        if (LocalPortrait.current) {
            OutlinedTextField(
                value = selectedGameVersion,
                onValueChange = { selectedGameVersion = it },
                label = { Text(I18n.t("download.mc_version")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (tab > 0) {
                    Button(onClick = {
                        vm.listModLoaderVersions(downloadTabLoader(tab), selectedGameVersion, forceRefresh = true)
                    }) { Text(I18n.t("download.fetch_versions")) }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    I18n.t("download.status", status),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = selectedGameVersion,
                onValueChange = { selectedGameVersion = it },
                label = { Text(I18n.t("download.mc_version")) },
                singleLine = true,
                modifier = Modifier.width(180.dp)
            )
            Spacer(Modifier.width(12.dp))
            if (tab > 0) {
                Button(onClick = {
                    vm.listModLoaderVersions(downloadTabLoader(tab), selectedGameVersion, forceRefresh = true)
                }) { Text(I18n.t("download.fetch_versions")) }
            }
            Spacer(Modifier.weight(1f))
            Text(I18n.t("download.status", status), style = MaterialTheme.typography.labelSmall,
                 color = MaterialTheme.colorScheme.outline)
        }

        if (tab == TAB_FORBRIC || tab == TAB_ECXP) {
            Spacer(Modifier.height(8.dp))
            Text(
                I18n.t(if (tab == TAB_ECXP) "download.ecxp_forbric_hint" else "download.forbric_hint"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(12.dp))

        // 列表
        if (tab == 0) {
            // Vanilla 列表：分类筛选 + 搜索
            // 分类滑动选择器
            val categories = listOf(
                I18n.t("download.category_all"),
                I18n.t("download.release"),
                I18n.t("download.snapshot"),
                I18n.t("download.old_beta"),
                I18n.t("download.old_alpha")
            )
            com.pmcl.ui.animation.AnimatedSegmentedSelector(
                items = categories,
                selectedIndex = versionCategory,
                onSelect = { versionCategory = it },
                fillWidth = true,
                height = 32.dp,
                leading = { index, _ ->
                    val type = when (index) {
                        1 -> "release"
                        2 -> "snapshot"
                        3 -> "old_beta"
                        4 -> "old_alpha"
                        else -> null
                    }
                    if (type != null) {
                        VersionTypeIcon(type, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                }
            )

            Spacer(Modifier.height(8.dp))

            // 搜索框
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(I18n.t("download.search_placeholder")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(12.dp))

            // 过滤后的版本列表
            val filtered = remember(versions, versionCategory, searchQuery) {
                var list = versions
                if (versionCategory != 0) {
                    val typeFilter = when (versionCategory) {
                        1 -> "release"
                        2 -> "snapshot"
                        3 -> "old_beta"
                        else -> "old_alpha"
                    }
                    list = list.filter { it.getType() == typeFilter }
                }
                if (searchQuery.isNotEmpty()) {
                    list = list.filter { (it.getId() ?: "").contains(searchQuery, ignoreCase = true) }
                }
                list
            }

            // 分类计数提示
            Text(
                I18n.t("download.version_count", filtered.size) +
                    if (versionCategory != 0) I18n.t("download.filtered") else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            PmclLazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(filtered, key = { idx, v -> v.getId() ?: "v$idx" }) { index, v ->
                    Box(Modifier.animateItemPlacement()) {
                    StaggeredAppear(index) {
                    DownloadRow(
                        title = v.getId(),
                        subtitle = "${typeLabel(v.getType())} · ${(v.getReleaseTime() ?: "").take(10)}",
                        versionType = v.getType(),
                        buttonText = I18n.t("download.install"),
                        installing = installing,
                        onAction = { vm.installVersion(v.getId()) },
                        vm = vm,
                        flyTitle = v.getId()
                    )
                    }
                    }
                }
            }
        } else {
            // 加载器列表
            PmclLazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(modLoaderVersions, key = { idx, lv -> lv.getLoaderVersion() ?: "lv$idx" }) { index, lv ->
                    Box(Modifier.animateItemPlacement()) {
                    StaggeredAppear(index) {
                    DownloadRow(
                        title = lv.getLoaderVersion(),
                        subtitle = "MC ${lv.getGameVersion()} · ${if (lv.isStable()) I18n.t("download.stable") else I18n.t("download.unstable")}",
                        buttonText = I18n.t("download.install"),
                        installing = installing,
                        selected = lv.getLoaderVersion() == selectedLoaderVersion,
                        onSelect = { selectedLoaderVersion = lv.getLoaderVersion() },
                        onAction = {
                            pendingLoader = PendingLoaderInstall(
                                downloadTabLoader(tab),
                                lv.getLoaderVersion(),
                                lv.getGameVersion() ?: ""
                            )
                        },
                        vm = vm,
                        flyTitle = lv.getLoaderVersion()
                    )
                    }
                    }
                }
            }
        }
    }
}

/** Mojang 版本 type 字段转中文标签 */
private fun typeLabel(type: String): String = when (type) {
    "release" -> I18n.t("download.release")
    "snapshot" -> I18n.t("download.snapshot")
    "old_beta" -> I18n.t("download.old_beta")
    "old_alpha" -> I18n.t("download.old_alpha")
    "experiment" -> I18n.t("download.experimental")
    else -> type
}

@Composable
private fun DownloadRow(
    title: String,
    subtitle: String,
    buttonText: String,
    installing: Boolean,
    selected: Boolean = false,
    onSelect: () -> Unit = {},
    onAction: () -> Unit,
    vm: LauncherViewModel? = null,
    flyTitle: String? = null,
    versionType: String? = null
) {
    val colors = if (selected) MaterialTheme.colorScheme.primaryContainer
                 else MaterialTheme.colorScheme.surfaceVariant
    // 追踪卡片位置（供飞入动画使用）
    var cardRect by remember { mutableStateOf<com.pmcl.ui.animation.Rect?>(null) }
    Surface(onClick = onSelect, color = colors, shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
                .onGloballyPositioned { coords ->
                    if (vm != null && flyTitle != null) {
                        val pos = coords.positionInWindow()
                        cardRect = com.pmcl.ui.animation.Rect(
                            pos.x.toInt(), pos.y.toInt(),
                            coords.size.width, coords.size.height
                        )
                    }
                }) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (versionType == "release" || versionType == "snapshot" || versionType == "old_beta" || versionType == "old_alpha") {
                VersionTypeIcon(versionType, Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.labelSmall,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = {
                val rect = cardRect
                if (vm != null && flyTitle != null && rect != null) {
                    vm.triggerFlyAnimation(rect, flyTitle, onAction)
                } else {
                    onAction()
                }
            }, enabled = !installing) {
                Text(buttonText)
            }
        }
    }
}
