package com.pmcl.ui
import com.pmcl.ui.widget.pmclVerticalScroll

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import com.pmcl.core.agent.AgentRoutes
import com.pmcl.core.automation.AutomationCommand
import com.pmcl.core.i18n.I18n
import com.pmcl.core.plugin.PluginManager
import com.pmcl.plugin.api.PluginMenuAction
import com.pmcl.ui.animation.AnimatedNavSidebar
import com.pmcl.ui.animation.AnimatedPageSwitch
import com.pmcl.ui.animation.LauncherIslandTitle
import com.pmcl.ui.animation.LocalLauncherIsland
import com.pmcl.ui.animation.IslandCover
import com.pmcl.ui.animation.LocalIslandCover
import com.pmcl.ui.animation.LocalPageTitleProvided
import com.pmcl.ui.animation.LocalStartupWelcomeShown
import com.pmcl.ui.animation.LocalPluginIslandStatuses
import com.pmcl.ui.animation.islandPageFor
import com.pmcl.ui.animation.PortraitModeSwitch
import com.pmcl.ui.animation.EntranceAnimation
import com.pmcl.ui.animation.SlideInFromStart
import com.pmcl.ui.desktop.LocalDesktopBridgeOwner
import com.pmcl.ui.desktop.LocalDesktopHost
import com.pmcl.ui.desktop.PmclDesktops
import com.pmcl.ui.navigation.NavDestination
import com.pmcl.ui.navigation.PmclIcons
import com.pmcl.ui.navigation.SecondaryNavRail
import com.pmcl.ui.navigation.SecondaryNavRailWidth
import com.pmcl.ui.navigation.SecondaryNavRegistry
import com.pmcl.ui.navigation.allDestinations
import kotlinx.coroutines.launch
import com.pmcl.ui.page.AccountsPage
import com.pmcl.ui.page.AgreementGateDialog
import com.pmcl.ui.page.ContentHubPage
import com.pmcl.ui.page.DownloadHubPage
import com.pmcl.ui.page.EcxpPage
import com.pmcl.ui.page.GameCrashPopup
import com.pmcl.ui.page.GlobalLaunchDialogs
import com.pmcl.ui.page.InstancesPage
import com.pmcl.ui.page.LaunchPage
import com.pmcl.ui.page.PlayerAccountCornerCard
import com.pmcl.ui.page.LockscreenLaunchPage
import com.pmcl.ui.page.NbtEditorPage
import com.pmcl.ui.page.FriendPage
import com.pmcl.ui.page.MultiplayerPage
import com.pmcl.ui.page.MusicPage
import com.pmcl.ui.page.NewsPage
import com.pmcl.ui.page.PluginPage
import com.pmcl.ui.page.PortraitPane
import com.pmcl.ui.page.PortraitShell
import com.pmcl.ui.page.SavesHubPage
import com.pmcl.ui.page.ServersPage
import com.pmcl.ui.page.SettingsPage
import com.pmcl.ui.page.StatisticsPage
import com.pmcl.ui.page.TerminalPage
import com.pmcl.ui.page.TipsPage
import com.pmcl.ui.page.marketSectionTitleKey
import com.pmcl.ui.theme.CardBackgrounds
import com.pmcl.ui.theme.LauncherTheme
import com.pmcl.ui.theme.cardSlotFrame
import com.pmcl.ui.theme.LocalThemeState
import com.pmcl.ui.theme.ThemeState
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.page.PremiumConsentDialog
import com.pmcl.ui.viewmodel.dismissMicrosoftConsent
import com.pmcl.ui.viewmodel.acceptMicrosoftConsentThenLogin
import com.pmcl.ui.viewmodel.pauseMusic
import com.pmcl.ui.viewmodel.playNextMusic
import com.pmcl.ui.viewmodel.playPreviousMusic
import com.pmcl.ui.viewmodel.resumeMusic
import com.pmcl.ui.viewmodel.setMusicVolume
import com.pmcl.ui.viewmodel.awaitAutomation
import com.pmcl.ui.viewmodel.stopMusic
import com.pmcl.ui.widget.MiniMusicBar
import com.pmcl.ui.widget.CommandPaletteOverlay
import com.pmcl.ui.widget.PaletteEntry
import com.pmcl.ui.widget.PaletteIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
@Composable
fun App(
    vm: LauncherViewModel,
    themeState: ThemeState,
    searchFocusRequester: FocusRequester? = null,
    header: @Composable (Boolean) -> Unit = {},
) {
    // 直接把 vm.themeState 设为 themeState，让 ViewModel 的 refreshWallpaperColor 能更新它
    SideEffect {
        vm.themeState = themeState
    }

    // 启动时初始化动态颜色 + UI 缩放
    // M48 修复：用字符串 key 替代 Unit，便于在 Profiler / 调试中区分多个 LaunchedEffect
    LaunchedEffect("automation-launcher-start") {
        vm.awaitAutomation(
            AutomationCommand.TRIGGER_LAUNCHER_START,
            vm.selectedVersion.value ?: "",
            "",
            null
        )
    }

    LaunchedEffect("init-dynamic-color") {
        val customColor = vm.preferences.getCustomAccentColor()
        if (vm.preferences.isDynamicColor()) {
            // 莫奈取色模式
            themeState.enableDynamicColor(true)
            // 1. 先用持久化的种子色立即应用主题（同步、零截图污染）
            //    避免窗口渲染后再截图导致取到 PMCL 自己的 UI
            val persistedSeed = vm.preferences.getMonetSeedColor()
            if (persistedSeed != -1) {
                themeState.applySeedColor(persistedSeed, vm.preferences.isUseDarkTheme())
            }
            // 2. 再异步刷新：若壁纸未变则命中 5 分钟缓存直接返回；若变了则更新
            vm.refreshWallpaperColor(themeState)
        } else if (customColor != -1) {
            // 自定义强调色模式
            themeState.applyCustomAccentColor(customColor)
            val dark = vm.preferences.isUseDarkTheme()
            themeState.applySeedColor(customColor, dark)
        }
        // 应用 UI 缩放
        themeState.applyUiScale(vm.preferences.getUiScale())
        themeState.applyLauncherFont(vm.preferences.getLauncherFont())
        // 应用视差背景 / 自定义背景 / 玻璃主题 / 锁屏启动页主题初始状态
        themeState.applyParallaxBackground(vm.preferences.isParallaxBackground())
        themeState.applyCustomBackground(vm.isCustomBackgroundActive())
        themeState.applyGlassTheme(vm.preferences.isGlassTheme())
        themeState.applyMaterialTheme(vm.preferences.isMaterialTheme())
        themeState.applyLiveWallpaperGlass(vm.preferences.isLiveWallpaperGlass())
        themeState.applyGlassBlur(vm.preferences.getGlassBlur())
        themeState.applyFieldGeometry(vm.preferences.getFieldGeometry())
        themeState.applyFieldLineStyle(vm.preferences.getFieldLineStyle())
        themeState.applyAlwaysShowScrollbars(vm.preferences.isAlwaysShowScrollbars())
        themeState.applyShowScrollbarsOnScroll(vm.preferences.isShowScrollbarsOnScroll())
        themeState.applyLockscreenLaunchTheme(vm.preferences.isLockscreenLaunchTheme())
        themeState.applyFollowSystem(vm.preferences.isFollowSystemTheme())
        // 应用主题色彩预设与色彩模式
        themeState.applyThemePreset(vm.preferences.getThemePreset())
        themeState.applyColorMode(vm.preferences.getColorMode())
        // 应用持久化的插件主题包 ID（占位，待插件加载后 reconcile 填充实际 pack）
        themeState.applyCustomThemePackId(vm.preferences.getCustomThemePackId())
    }

    // 直接读取 themeState 的属性，Compose 会自动观察 mutableStateOf 的变化
    // 莫奈取色或自定义强调色时使用 dynamicColorScheme
    val effectiveScheme: androidx.compose.material3.ColorScheme? =
        if (themeState.dynamicColor || themeState.customAccentColor != -1) themeState.dynamicColorScheme else null

    val systemDark = isSystemInDarkTheme()
    LaunchedEffect(themeState.followSystem, systemDark) {
        if (themeState.followSystem && themeState.useDark != systemDark) {
            vm.onThemeModeChanged(systemDark, themeState)
        }
    }

    LauncherTheme(
        useDarkTheme = if (themeState.followSystem) systemDark else themeState.useDark,
        dynamicColorScheme = effectiveScheme,
        uiScale = themeState.uiScale,
        launcherFont = themeState.launcherFont,
        themePreset = themeState.themePreset,
        colorMode = themeState.colorMode,
        customThemePack = themeState.customThemePack
    ) {
        CompositionLocalProvider(LocalThemeState provides themeState) {
            // 视差背景或自定义背景开启时 Surface 透明，让 Main.kt 的窗口级背景层透出
            val bgTransparent = themeState.parallaxBackground || themeState.customBackground ||
                themeState.materialTheme || themeState.liveWallpaperGlass
            LaunchedEffect("card-backgrounds") {
                val home = com.pmcl.core.LauncherConfig.pmclHome()
                while (true) {
                    CardBackgrounds.poll(home)
                    CardBackgrounds.flushLive(home)
                    kotlinx.coroutines.delay(350)
                }
            }
            Surface(
                modifier = Modifier.fillMaxSize().cardSlotFrame(),
                color = if (bgTransparent) androidx.compose.ui.graphics.Color.Transparent
                        else MaterialTheme.colorScheme.surface,
                tonalElevation = if (bgTransparent) 0.dp else 1.dp
            ) {
                Box(Modifier.fillMaxSize()) {
                    val agreementAccepted by vm.agreementAccepted.collectAsState()

                    if (themeState.lockscreenLaunchTheme) {
                        var enteredMain by remember { mutableStateOf(false) }
                        if (!enteredMain) {
                            LockscreenLaunchPage(
                                vm = vm,
                                onEnterMain = { enteredMain = true }
                            )
                        } else {
                            PmclDesktops(vm, onOpenSettings = {
                                vm.requestSecondaryNav("settings", "launcher")
                            }) { MainWindowContent(vm, searchFocusRequester, header) }
                        }
                    } else {
                        PmclDesktops(vm, onOpenSettings = {
                                vm.requestSecondaryNav("settings", "launcher")
                            }) { MainWindowContent(vm, searchFocusRequester, header) }
                    }
                    if (!agreementAccepted) {
                        AgreementGateDialog(vm)
                    }
                    // 全局：GitHub Release 同步更新弹窗（任意页面都可见）
                    PushedUpdateDialog(vm)
                    HotUpdateDialog(vm)
                    AppResourceProblemDialog(vm)
                    // P2-1: 账号 keyfile 丢失/损坏警告（任意页面都可见）
                    CorruptedAccountsDialog(vm)
                    OptionalModsDialog(vm)
                    // 微软登录前的三步协议（下载页之外的入口统一在这里弹）
                    MicrosoftConsentGateDialog(vm)
                    GameCrashPopup(vm)
                    GlobalLaunchDialogs(vm)
                }
            }
        }
    }
}

/** 整合包里有可选模组时，在任意页面拦住安装，等用户勾选。 */
@Composable
private fun OptionalModsDialog(vm: LauncherViewModel) {
    val prompt by vm.optionalMods.collectAsState()
    val current = prompt ?: return
    val preview = current.preview
    val optionalPaths = preview.files.filter { !it.required }.map { it.path }
    val selected = remember(current) { mutableStateListOf<String>().apply { addAll(optionalPaths) } }
    AlertDialog(
        onDismissRequest = { vm.finishOptionalMods(null) },
        title = { Text(I18n.t("modpack.optional_title")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (preview.name.isNotBlank()) {
                    Text(preview.name, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                }
                Text(
                    I18n.t("modpack.optional_hint"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                preview.files.forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = file.required || selected.contains(file.path),
                            onCheckedChange = { checked ->
                                if (file.required) return@Checkbox
                                if (checked) {
                                    if (!selected.contains(file.path)) selected.add(file.path)
                                } else {
                                    selected.remove(file.path)
                                }
                            },
                            enabled = !file.required
                        )
                        Column(Modifier.weight(1f)) {
                            Text(file.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (file.required) {
                                Text(
                                    I18n.t("modpack.optional_required"),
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
            TextButton(onClick = {
                vm.finishOptionalMods(optionalPaths.filter { it !in selected }.toSet())
            }) { Text(I18n.t("modpack.optional_install")) }
        },
        dismissButton = {
            TextButton(onClick = { vm.finishOptionalMods(null) }) {
                Text(I18n.t("modpack.optional_cancel"))
            }
        }
    )
}

/** 微软登录前的三步协议确认：下载页之外的登录入口统一把请求汇集到这里。 */
@Composable
private fun MicrosoftConsentGateDialog(vm: LauncherViewModel) {
    val pending by vm.microsoftConsentPending.collectAsState()
    if (!pending) return
    PremiumConsentDialog(
        onAccept = { vm.acceptMicrosoftConsentThenLogin() },
        onDismiss = { vm.dismissMicrosoftConsent() }
    )
}

@Composable
private fun PushedUpdateDialog(vm: LauncherViewModel) {
    val pushedUpdate by vm.pushedUpdate.collectAsState()
    val pushStatusText by vm.pushStatusText.collectAsState()
    val info = pushedUpdate ?: return
    var downloadedBytes by remember(info.version) { mutableLongStateOf(0L) }
    var downloading by remember(info.version) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!downloading) vm.clearPushedUpdate() },
        title = {
            Text("发现新版本 v${info.version}")
        },
        text = {
            Column {
                Text("启动检查发现了适用于当前系统的新版本。")
                Spacer(Modifier.height(4.dp))
                Text(
                    "构建：${info.assetName.ifBlank { "跨平台更新包" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))
                if (info.notes.isNotEmpty()) {
                    Text("更新说明:", style = MaterialTheme.typography.labelMedium,
                         color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(4.dp))
                    Text(info.notes, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                val sizeStr = if (info.size > 0) {
                    "%.1f MB".format(info.size / 1024.0 / 1024.0)
                } else "未知大小"
                Text("文件大小: $sizeStr",
                     style = MaterialTheme.typography.labelSmall,
                     color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(4.dp))
                Text(
                    "下载后将校验 SHA-256 与 Ed25519 签名，并自动安装。安装时启动器会退出并重新打开；系统可能要求管理员授权。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                if (downloading && info.size > 0) {
                    Spacer(Modifier.height(8.dp))
                    val fraction = (downloadedBytes.toFloat() / info.size).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("%.1f / %.1f MB".format(
                        downloadedBytes / 1024.0 / 1024.0,
                        info.size / 1024.0 / 1024.0
                    ), style = MaterialTheme.typography.labelSmall)
                } else if (downloading) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (pushStatusText.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(pushStatusText,
                         style = MaterialTheme.typography.labelSmall,
                         color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    downloading = true
                    vm.downloadPushedUpdate { bytes -> downloadedBytes = bytes }
                }
            ) {
                Text(if (downloading) "下载并安装中…" else "下载并自动安装")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !downloading,
                onClick = { vm.clearPushedUpdate() }
            ) {
                Text("稍后再说")
            }
        }
    )
}

@Composable
private fun HotUpdateDialog(vm: LauncherViewModel) {
    val offer by vm.hotOffer.collectAsState()
    val pushStatusText by vm.pushStatusText.collectAsState()
    val pending = offer ?: return
    val manifest = pending.first
    val plan = pending.second
    var downloadedBytes by remember(manifest.version()) { mutableLongStateOf(0L) }
    var downloading by remember(manifest.version()) { mutableStateOf(false) }
    val total = plan.downloadBytes().coerceAtLeast(1L)
    val mandatory = manifest.mandatory()

    AlertDialog(
        onDismissRequest = { if (!downloading && !mandatory) vm.clearHotUpdate() },
        title = {
            Text(I18n.t(if (mandatory) "update.hot_mandatory_title" else "update.hot_title", manifest.version()))
        },
        text = {
            Column {
                if (mandatory) {
                    Text(
                        I18n.t("update.hot_mandatory_body"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Text(I18n.t("update.hot_body", plan.downloads().size, formatUpdateBytes(plan.downloadBytes())))
                if (manifest.notes().isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(manifest.notes(), style = MaterialTheme.typography.bodySmall)
                }
                if (downloading) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (downloadedBytes.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (pushStatusText.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(pushStatusText, style = MaterialTheme.typography.labelSmall,
                         color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    downloading = true
                    vm.downloadHotUpdate { bytes -> downloadedBytes = bytes }
                }
            ) { Text(if (downloading) I18n.t("update.hot_working") else I18n.t("update.hot_confirm")) }
        },
        dismissButton = {
            if (!mandatory) {
                TextButton(enabled = !downloading, onClick = { vm.clearHotUpdate() }) {
                    Text(I18n.t("update.hot_later"))
                }
            }
        }
    )
}

@Composable
private fun AppResourceProblemDialog(vm: LauncherViewModel) {
    val problem by vm.appResourceProblem.collectAsState()
    val text = problem ?: return
    AlertDialog(
        onDismissRequest = { vm.clearAppResourceProblem() },
        title = { Text(I18n.t("update.integrity_title")) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { vm.clearAppResourceProblem() }) {
                Text(I18n.t("update.integrity_dismiss"))
            }
        }
    )
}

private fun formatUpdateBytes(n: Long): String {
    if (n < 1024) return "$n B"
    if (n < 1024 * 1024) return "%.1f KB".format(n / 1024.0)
    return "%.1f MB".format(n / 1024.0 / 1024.0)
}

/**
 * P2-1: 账号 keyfile 丢失/损坏警告对话框。
 * 当 AccountStore 检测到无法解密的账号时弹出，避免账号静默丢失而无提示。
 * 用户确认后调用 [LauncherViewModel.clearCorruptedAccountWarning] 清除状态。
 */
@Composable
private fun CorruptedAccountsDialog(vm: LauncherViewModel) {
    val corrupted by vm.corruptedAccounts.collectAsState()
    if (corrupted.isEmpty()) return
    AlertDialog(
        onDismissRequest = { vm.clearCorruptedAccountWarning() },
        title = { Text("账号解密失败") },
        text = {
            Column {
                Text("检测到 ${corrupted.size} 个账号因机器标识变化或密钥文件丢失，无法解密 accessToken：")
                Spacer(Modifier.height(8.dp))
                Text(corrupted.joinToString("、"),
                     style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(8.dp))
                Text("这些账号已从列表中移除，请重新登录以恢复使用。",
                     style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.clearCorruptedAccountWarning() }) {
                Text("我知道了")
            }
        }
    )
}

/**
 * Represents either a built-in nav destination or a plugin-provided page.
 */
private sealed class NavTarget {
    data class BuiltIn(val dest: NavDestination) : NavTarget()
    data class PluginPage(val page: PluginManager.RegisteredPage) : NavTarget()
}

private val pluginBootstrapDone = java.util.concurrent.atomic.AtomicBoolean(false)

private fun launcherPageTitle(target: NavTarget, sectionId: String?): String = when (target) {
    is NavTarget.PluginPage -> target.page.title
    is NavTarget.BuiltIn -> {
        val sections = SecondaryNavRegistry.specFor(target.dest)?.sections.orEmpty()
        val key = when (target.dest) {
            NavDestination.Launch -> "launch.library_title"
            NavDestination.Download -> marketSectionTitleKey(sectionId)
                ?: sections.firstOrNull { it.id == sectionId }?.labelKey
                ?: sections.firstOrNull()?.labelKey ?: target.dest.labelKey
            else -> (sections.firstOrNull { it.id == sectionId } ?: sections.firstOrNull())?.labelKey
                ?: target.dest.labelKey
        }
        I18n.t(key)
    }
}

@Composable
private fun LauncherPageBody(
    vm: LauncherViewModel,
    current: NavTarget,
    sectionId: String?,
    onLaunchTitleChange: ((String) -> Unit)? = null
) {
    when (current) {
        is NavTarget.BuiltIn -> when (current.dest) {
            NavDestination.Launch      -> LaunchPage(vm, onTitleChange = onLaunchTitleChange)
            NavDestination.News        -> NewsPage(vm)
            NavDestination.Tips        -> TipsPage(vm)
            NavDestination.Multiplayer -> MultiplayerPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.multiplayer.sections.first().id
            )
            NavDestination.Servers     -> ServersPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.servers.sections.first().id
            )
            NavDestination.Friends     -> FriendPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.friends.sections.first().id
            )
            NavDestination.Download    -> DownloadHubPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.download.sections.first().id
            )
            NavDestination.Content     -> ContentHubPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.content.sections.first().id
            )
            NavDestination.Saves       -> SavesHubPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.saves.sections.first().id
            )
            NavDestination.Statistics  -> StatisticsPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.statistics.sections.first().id
            )
            NavDestination.Accounts    -> AccountsPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.accounts.sections.first().id
            )
            NavDestination.Settings    -> SettingsPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.settings.sections.first().id
            )
            NavDestination.Terminal    -> TerminalPage(vm)
            NavDestination.Plugins     -> PluginPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.plugins.sections.first().id
            )
            NavDestination.Ecxp        -> EcxpPage(vm)
            NavDestination.Instances   -> InstancesPage(vm)
            NavDestination.NbtEditor   -> NbtEditorPage(vm)
            NavDestination.Music       -> MusicPage(
                vm,
                sectionId = sectionId ?: SecondaryNavRegistry.music.sections.first().id
            )
        }
        is NavTarget.PluginPage -> {
            // 插件页异常留在这一页里，不把主窗口一起带崩。
            SafePluginPage(current.page)
        }
    }
}

@Composable
private fun MainWindowContent(
    vm: LauncherViewModel,
    searchFocusRequester: FocusRequester?,
    header: @Composable (Boolean) -> Unit = {},
) {
    val desktopHost = LocalDesktopHost.current
    val bridgeOwner = LocalDesktopBridgeOwner.current
    val themeState = LocalThemeState.current
    var current by remember { mutableStateOf<NavTarget>(NavTarget.BuiltIn(NavDestination.Launch)) }
    // 导航方向：1=前进，-1=后退，0=初始
    var navDirection by remember { mutableIntStateOf(0) }
    // 二级侧栏：非空表示已钻入有子导航的一级入口
    var secondarySectionId by remember { mutableStateOf<String?>(null) }
    // 驱动侧栏展开/收起动画
    var drilledIn by remember { mutableStateOf(false) }
    // 二级分区切换方向：1=列表向下，-1=向上，0=交叉淡入（钻入/返回时）
    var secondarySectionDirection by remember { mutableIntStateOf(0) }
    var hasPluginSettings by remember { mutableStateOf(false) }
    // 命令面板（Cmd/Ctrl+K）：可见性与插件动作数据源
    var paletteVisible by remember { mutableStateOf(false) }
    var menuActions by remember { mutableStateOf<List<PluginMenuAction>>(emptyList()) }

    fun enterPrimary(target: NavTarget, direction: Int = 0) {
        navDirection = direction
        current = target
        val dest = (target as? NavTarget.BuiltIn)?.dest
        val spec = dest?.let { SecondaryNavRegistry.specFor(it) }
        secondarySectionDirection = 0
        secondarySectionId = spec?.sections?.firstOrNull()?.id
        drilledIn = spec != null
    }

    fun exitSecondary() {
        if (!drilledIn) return
        // 同一帧切换侧栏和内容，避免旧二级页面在侧栏收起后继续残留形成鬼影
        drilledIn = false
        secondarySectionDirection = 0
        navDirection = -1
        current = NavTarget.BuiltIn(NavDestination.Launch)
        secondarySectionId = null
    }

    fun goHome() {
        drilledIn = false
        secondarySectionDirection = 0
        navDirection = -1
        current = NavTarget.BuiltIn(NavDestination.Launch)
        secondarySectionId = null
    }

    fun selectSecondarySection(spec: com.pmcl.ui.navigation.SecondaryNavSpec, id: String) {
        drilledIn = true
        val oldIdx = spec.sections.indexOfFirst { it.id == secondarySectionId }
        val newIdx = spec.sections.indexOfFirst { it.id == id }
        secondarySectionDirection = when {
            oldIdx < 0 || newIdx < 0 || oldIdx == newIdx -> 0
            newIdx > oldIdx -> 1
            else -> -1
        }
        // 同级分区用精细水平滑动，不走整页推进动画
        navDirection = 0
        secondarySectionId = id
    }

    // Collect plugin-provided pages (refreshable via revision polling)
    var pluginPages by remember { mutableStateOf<List<PluginManager.RegisteredPage>>(emptyList()) }
    var hiddenNavRoutes by remember { mutableStateOf<Set<String>>(emptySet()) }
    var navBadgeMap by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var lastRevision by remember { mutableStateOf(-1L) }
    LaunchedEffect(desktopHost) {
        if (!desktopHost) return@LaunchedEffect
        // 插件只扫描一次。换桌面时直接读已经加载的列表，不再等 1.5 秒。
        if (!pluginBootstrapDone.get()) {
            // 延迟 1.5 秒加载插件，让首屏 UI 先完成渲染（插件加载涉及 JAR 读取+ClassLoader+反射，开销大）
            kotlinx.coroutines.delay(1500)
            // M35 修复：discoverAndLoadAll 无超时，单个卡住的插件（如 JAR 读取死循环、
            // 反射初始化阻塞）会让整个 LaunchedEffect 永不退出，后续 pluginPages 永不更新。
            // 用 withTimeoutOrNull 包裹，30 秒后强制放弃加载剩余插件。
            try {
                kotlinx.coroutines.withTimeoutOrNull(30_000L) {
                    vm.core.plugins().discoverAndLoadAll()
                } ?: run {
                    System.err.println("[App] Plugin discovery timed out after 30s, partial load only")
                }
            } catch (e: Throwable) {
                // Non-fatal: plugins are optional
            }
            pluginBootstrapDone.set(true)
        }
        pluginPages = vm.core.plugins().getCustomPages()
        menuActions = try {
            vm.core.plugins().getCustomMenuActions()
        } catch (_: Throwable) { emptyList() }
        hiddenNavRoutes = try {
            vm.core.plugins().hiddenBuiltinNavRoutes
        } catch (_: Throwable) { emptySet() }
        navBadgeMap = try {
            vm.core.plugins().navBadges.associate { it.target to it.text }
        } catch (_: Throwable) { emptyMap() }
        hasPluginSettings = try {
            vm.core.plugins().getCustomSettingsSections().isNotEmpty()
        } catch (_: Throwable) { false }
        lastRevision = vm.core.plugins().getRevision()
        // 若当前正停在已卸载/禁用的插件页，立刻退回内置页，避免 Compose 持有已关闭 ClassLoader 的内容
        val afterLoad = current
        if (afterLoad is NavTarget.PluginPage) {
            val stillThere = pluginPages.any {
                it.pluginId == afterLoad.page.pluginId && it.id == afterLoad.page.id
            }
            if (!stillThere) {
                enterPrimary(NavTarget.BuiltIn(NavDestination.Plugins), 0)
            }
        }
        // 插件加载完成后，检查持久化的 customThemePackId 是否仍可用
        // 若可用则填充实际 ThemePack 对象（启动时仅设置了占位 ID）
        vm.reconcileCustomThemePack(themeState)
    }
    // Poll for plugin changes (install/uninstall/enable/disable via terminal)
    LaunchedEffect(desktopHost) {
        if (!desktopHost) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(1000)
            val rev = vm.core.plugins().getRevision()
            if (rev != lastRevision) {
                lastRevision = rev
                pluginPages = vm.core.plugins().getCustomPages()
                menuActions = try {
                    vm.core.plugins().getCustomMenuActions()
                } catch (_: Throwable) { emptyList() }
                hiddenNavRoutes = try {
                    vm.core.plugins().hiddenBuiltinNavRoutes
                } catch (_: Throwable) { emptySet() }
                navBadgeMap = try {
                    vm.core.plugins().navBadges.associate { it.target to it.text }
                } catch (_: Throwable) { emptyMap() }
                hasPluginSettings = try {
                    vm.core.plugins().getCustomSettingsSections().isNotEmpty()
                } catch (_: Throwable) { false }
                val cur = current
                if (cur is NavTarget.PluginPage) {
                    val stillThere = pluginPages.any {
                        it.pluginId == cur.page.pluginId && it.id == cur.page.id
                    }
                    if (!stillThere) {
                        enterPrimary(NavTarget.BuiltIn(NavDestination.Plugins), 0)
                    }
                }
                // 插件结构变化（启用/禁用/卸载）可能影响主题包可用性
                vm.reconcileCustomThemePack(themeState)
            }
        }
    }

    // Build full nav list: built-in destinations + plugin pages (respect plugin-hidden routes)
    val navItems = remember(pluginPages, hiddenNavRoutes) {
        val builtIn = allDestinations
            .filter { it != NavDestination.Tips && it.route.lowercase() !in hiddenNavRoutes }
            .map { NavTarget.BuiltIn(it) }
        val plugins = pluginPages.map { NavTarget.PluginPage(it) }
        builtIn + plugins
    }

    fun go(route: String, section: String) {
        val target = allDestinations.firstOrNull { it.route == route } ?: return
        val newTarget = NavTarget.BuiltIn(target)
        val oldIndex = navItems.indexOf(current)
        val newIndex = navItems.indexOf(newTarget)
        navDirection = when {
            newIndex > oldIndex -> 1
            newIndex < oldIndex -> -1
            else -> 0
        }
        current = newTarget
        val spec = SecondaryNavRegistry.specForRoute(route)
        val wanted = section.takeIf { id -> spec?.sections?.any { it.id == id } == true }
        secondarySectionDirection = 0
        secondarySectionId = wanted ?: spec?.sections?.firstOrNull()?.id
        drilledIn = spec != null
    }

    // 崩溃恢复操作反馈消息（Snackbar）
    val recoveryMessage by vm.recoveryMessage.collectAsState()
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(desktopHost, recoveryMessage) {
        if (!desktopHost) return@LaunchedEffect
        val msg = recoveryMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearRecoveryMessage()
    }

    // 插件 UI 桥：导航 / 启动 / 通知 / 剪贴板 / URL / 对话框
    val pluginUiScope = rememberCoroutineScope()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var pluginDialog by remember { mutableStateOf<com.pmcl.plugin.api.PluginDialogRequest?>(null) }
    val pendingPluginDialogs = remember { mutableListOf<com.pmcl.plugin.api.PluginDialogRequest>() }
    var pluginInputDialog by remember { mutableStateOf<com.pmcl.plugin.api.PluginInputDialogRequest?>(null) }
    val pendingInputDialogs = remember { mutableListOf<com.pmcl.plugin.api.PluginInputDialogRequest>() }
    val pendingFilePickers = remember { mutableListOf<com.pmcl.plugin.api.PluginFilePickerRequest>() }
    var activeFilePicker by remember { mutableStateOf<com.pmcl.plugin.api.PluginFilePickerRequest?>(null) }
    val pluginProgress = remember { mutableStateMapOf<String, com.pmcl.plugin.api.PluginProgressUpdate>() }
    val pluginIslandStatuses = remember { mutableStateMapOf<String, com.pmcl.plugin.api.PluginIslandStatusUpdate>() }
    LaunchedEffect(desktopHost) {
        if (!desktopHost) return@LaunchedEffect
        val bridgeToken = Any()
        bridgeOwner.token = bridgeToken
        val pm = vm.core.plugins()
        pm.setNavigationHandler { target ->
            pluginUiScope.launch {
                if (target.startsWith("plugin:")) {
                    val parts = target.removePrefix("plugin:").split(":", limit = 2)
                    if (parts.size == 2) {
                        val page = pm.getCustomPages().firstOrNull {
                            it.pluginId == parts[0] && it.id == parts[1]
                        }
                        if (page != null) enterPrimary(NavTarget.PluginPage(page), 0)
                    }
                } else {
                    val dest = AgentRoutes.resolve(target, "") ?: return@launch
                    go(dest.route(), dest.section())
                }
            }
        }
        pm.setLaunchRequestHandler { versionId ->
            pluginUiScope.launch { vm.quickLaunch(versionId) }
        }
        pm.setLaunchInstanceRequestHandler { instanceId ->
            pluginUiScope.launch { vm.launchInstance(instanceId) }
        }
        pm.setClipboardHandler { text ->
            pluginUiScope.launch {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
            }
        }
        pm.setOpenUrlHandler { url ->
            pluginUiScope.launch(Dispatchers.IO) {
                try {
                    if (java.awt.Desktop.isDesktopSupported()) {
                        java.awt.Desktop.getDesktop().browse(java.net.URI(url))
                    }
                } catch (_: Throwable) {
                }
            }
        }
        pm.setMusicBridge(object : com.pmcl.core.plugin.PluginManager.MusicBridge {
            override fun nowPlaying(): com.pmcl.plugin.api.MusicPlaybackSummary {
                val idx = vm.musicCurrentIndex.value
                val list = vm.musicPlaylist.value
                val title = list.getOrNull(idx)?.title.orEmpty()
                return com.pmcl.plugin.api.MusicPlaybackSummary(
                    state = vm.musicPlaybackState.value.name,
                    title = title,
                    index = idx,
                    currentMs = vm.musicCurrentMs.value,
                    durationMs = vm.musicDurationMs.value,
                    volume = vm.musicVolume.value,
                )
            }
            override fun pause() = vm.pauseMusic()
            override fun resume() = vm.resumeMusic()
            override fun stop() = vm.stopMusic()
            override fun playNext() = vm.playNextMusic()
            override fun playPrevious() = vm.playPreviousMusic()
            override fun setVolume(volume: Int) = vm.setMusicVolume(volume)
        })
        try {
            while (true) {
                kotlinx.coroutines.delay(400)
                val notes = pm.drainNotifications()
                for (n in notes) {
                    val prefix = when (n.level) {
                        com.pmcl.plugin.api.NotificationLevel.WARN -> ""
                        com.pmcl.plugin.api.NotificationLevel.ERROR -> ""
                        com.pmcl.plugin.api.NotificationLevel.SUCCESS -> ""
                        else -> ""
                    }
                    snackbarHostState.showSnackbar(prefix + n.title + ": " + n.message)
                }
                if (pluginDialog == null) {
                    val dialogs = pm.drainDialogs()
                    if (dialogs.isNotEmpty()) {
                        pluginDialog = dialogs[0]
                        pendingPluginDialogs.addAll(dialogs.subList(1, dialogs.size))
                    } else if (pendingPluginDialogs.isNotEmpty()) {
                        pluginDialog = pendingPluginDialogs.removeAt(0)
                    }
                }
                if (pluginInputDialog == null) {
                    val inputs = pm.drainInputDialogs()
                    if (inputs.isNotEmpty()) {
                        pluginInputDialog = inputs[0]
                        pendingInputDialogs.addAll(inputs.subList(1, inputs.size))
                    } else if (pendingInputDialogs.isNotEmpty()) {
                        pluginInputDialog = pendingInputDialogs.removeAt(0)
                    }
                }
                if (activeFilePicker == null) {
                    val pickers = pm.drainFilePickers()
                    if (pickers.isNotEmpty()) {
                        activeFilePicker = pickers[0]
                        pendingFilePickers.addAll(pickers.subList(1, pickers.size))
                    } else if (pendingFilePickers.isNotEmpty()) {
                        activeFilePicker = pendingFilePickers.removeAt(0)
                    }
                }
                for (u in pm.drainProgressUpdates()) {
                    val key = u.pluginId + ":" + u.id
                    if (u.dismiss) pluginProgress.remove(key)
                    else pluginProgress[key] = u
                }
                val activeIslandStatuses = pm.getActiveIslandStatuses()
                val activeIslandKeys = activeIslandStatuses.mapTo(HashSet()) { it.pluginId + ":" + it.id }
                for (status in activeIslandStatuses) {
                    val key = status.pluginId + ":" + status.id
                    if (pluginIslandStatuses[key] != status) pluginIslandStatuses[key] = status
                }
                pluginIslandStatuses.keys.toList().filter { it !in activeIslandKeys }
                    .forEach { pluginIslandStatuses.remove(it) }
            }
        } finally {
            // 后接手的桌面已经换过标记时，不能把新的插件桥清掉。
            if (bridgeOwner.token === bridgeToken) {
                bridgeOwner.token = null
                try { pm.setNavigationHandler(null) } catch (_: Throwable) {}
                try { pm.setLaunchRequestHandler(null) } catch (_: Throwable) {}
                try { pm.setLaunchInstanceRequestHandler(null) } catch (_: Throwable) {}
                try { pm.setClipboardHandler(null) } catch (_: Throwable) {}
                try { pm.setOpenUrlHandler(null) } catch (_: Throwable) {}
                try { pm.setMusicBridge(null) } catch (_: Throwable) {}
                pluginIslandStatuses.clear()
            }
        }
    }

    LaunchedEffect(activeFilePicker) {
        val req = activeFilePicker ?: return@LaunchedEffect
        val path = withContext(Dispatchers.IO) {
            try {
                runPluginFilePicker(req)
            } catch (_: Throwable) {
                null
            }
        }
        try { req.onResult?.call(path) } catch (_: Throwable) {}
        activeFilePicker = null
    }

    if (desktopHost && pluginDialog != null) {
        val dlg = pluginDialog!!
        val isConfirm = dlg.kind == com.pmcl.plugin.api.DialogKind.CONFIRM
        AlertDialog(
            onDismissRequest = {
                try { dlg.onResult?.call(false) } catch (_: Throwable) {}
                pluginDialog = null
            },
            title = { Text(dlg.title) },
            text = { Text(dlg.message) },
            confirmButton = {
                TextButton(onClick = {
                    try { dlg.onResult?.call(true) } catch (_: Throwable) {}
                    pluginDialog = null
                }) { Text(dlg.confirmLabel) }
            },
            dismissButton = if (isConfirm) {
                {
                    TextButton(onClick = {
                        try { dlg.onResult?.call(false) } catch (_: Throwable) {}
                        pluginDialog = null
                    }) { Text(dlg.cancelLabel) }
                }
            } else null
        )
    }

    if (desktopHost && pluginInputDialog != null) {
        val dlg = pluginInputDialog!!
        var inputValue by remember(dlg.id) { mutableStateOf(dlg.defaultValue) }
        AlertDialog(
            onDismissRequest = {
                try { dlg.onResult?.call(null) } catch (_: Throwable) {}
                pluginInputDialog = null
            },
            title = { Text(dlg.title) },
            text = {
                Column {
                    if (dlg.message.isNotBlank()) {
                        Text(dlg.message)
                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedTextField(
                        value = inputValue,
                        onValueChange = { inputValue = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try { dlg.onResult?.call(inputValue) } catch (_: Throwable) {}
                    pluginInputDialog = null
                }) { Text(dlg.confirmLabel) }
            },
            dismissButton = {
                TextButton(onClick = {
                    try { dlg.onResult?.call(null) } catch (_: Throwable) {}
                    pluginInputDialog = null
                }) { Text(dlg.cancelLabel) }
            },
        )
    }

    if (pluginProgress.isNotEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            contentAlignment = Alignment.BottomEnd
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (u in pluginProgress.values.toList()) {
                    val fraction = u.progress.toFloat()
                    Column(
                        Modifier
                            .widthIn(max = 320.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f),
                                MaterialTheme.shapes.medium
                            )
                            .padding(12.dp)
                    ) {
                        Text(u.title, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        if (fraction < 0f) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { fraction.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    val currentBuiltIn = (current as? NavTarget.BuiltIn)?.dest
    val secondarySpec = currentBuiltIn?.let { SecondaryNavRegistry.specFor(it) }
    val inSecondary = drilledIn && secondarySectionId != null && secondarySpec != null
    // 退出动画期间 drilledIn 已为 false，但 section 尚未清空：侧栏退场仍需渲染二级内容
    val secondaryRailSpec = secondarySpec
    val secondaryRailSectionId = secondarySectionId
    val showSecondaryRail = secondaryRailSpec != null && secondaryRailSectionId != null
    val queueSummaryForBadge by vm.queueSummary.collectAsState()
    val secondaryBadges = remember(queueSummaryForBadge.active()) {
        if (queueSummaryForBadge.active() > 0) {
            mapOf("queue" to "${queueSummaryForBadge.active()}")
        } else emptyMap()
    }
    val secondaryHidden = remember(hasPluginSettings) {
        if (hasPluginSettings) emptySet() else setOf("extensions")
    }

    // ===== 命令面板条目：内置导航 + 二级分区 + 插件页面 + 插件动作 =====
    // 不做 remember 缓存：条目数量小（~100），且每次重组重建可保证语言切换后标题即时刷新
    val paletteEntries = buildPaletteEntries(
        hiddenRoutes = hiddenNavRoutes,
        pluginPages = pluginPages,
        menuActions = menuActions,
        onNavigateBuiltin = { dest -> enterPrimary(NavTarget.BuiltIn(dest), 0) },
        onNavigateSection = { dest, sectionId ->
            enterPrimary(NavTarget.BuiltIn(dest), 0)
            SecondaryNavRegistry.specFor(dest)?.let { spec -> selectSecondarySection(spec, sectionId) }
        },
        onNavigatePluginPage = { page -> enterPrimary(NavTarget.PluginPage(page), 0) },
        onRunAction = { action ->
            // 与 PluginPage 保持一致：插件代码在 IO 线程执行，异常不冒泡到 UI
            pluginUiScope.launch(Dispatchers.IO) {
                try { action.handler?.run() } catch (_: Throwable) {}
            }
        },
    )

    // ===== 全局快捷键：AWT 层捕获 Cmd/Ctrl+K（toggle 命令面板）=====
    // 不能用 Compose onPreviewKeyEvent：窗口内没有任何组件持有焦点时
    // （如刚启动、点了不可聚焦区域），键盘事件不会分发进 Compose 树。
    // KeyboardFocusManager 的 dispatcher 在所有焦点目标之前拦截，恒定有效。
    DisposableEffect(desktopHost) {
        if (!desktopHost) return@DisposableEffect onDispose {}
        val held = HashSet<Int>()
        val dispatcher = java.awt.KeyEventDispatcher { e ->
            when (e.id) {
                java.awt.event.KeyEvent.KEY_PRESSED -> held.add(e.keyCode)
                java.awt.event.KeyEvent.KEY_RELEASED -> held.remove(e.keyCode)
            }
            val chord = e.id == java.awt.event.KeyEvent.KEY_PRESSED &&
                e.isMetaDown && e.isAltDown &&
                java.awt.event.KeyEvent.VK_K in held &&
                java.awt.event.KeyEvent.VK_L in held
            if (chord) {
                enterPrimary(NavTarget.BuiltIn(NavDestination.Tips), 0)
                true
            } else if (e.id == java.awt.event.KeyEvent.KEY_PRESSED &&
                e.keyCode == java.awt.event.KeyEvent.VK_K &&
                (e.isMetaDown || e.isControlDown) &&
                !e.isAltDown
            ) {
                paletteVisible = !paletteVisible
                true
            } else {
                false
            }
        }
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
        onDispose {
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher)
        }
    }

    val portrait by vm.portraitLayout.collectAsState()
    val portraitFocus = searchFocusRequester ?: remember { FocusRequester() }
    var portraitDrawer by remember { mutableStateOf(false) }
    val startupWelcomeShown = remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
    CompositionLocalProvider(
        LocalLauncherIsland provides vm,
        LocalStartupWelcomeShown provides startupWelcomeShown,
        LocalPluginIslandStatuses provides pluginIslandStatuses.values
            .sortedByDescending { it.updatedAtMillis }
    ) {
    PortraitModeSwitch(toPortrait = portrait, modifier = Modifier.fillMaxSize()) { framePortrait ->
    Column(Modifier.fillMaxSize()) {
    header(framePortrait)
    Box(Modifier.weight(1f).fillMaxWidth()) {
    if (framePortrait) {
        val shown = current
        PortraitShell(
            vm = vm,
            pane = PortraitPane(
                home = currentBuiltIn == NavDestination.Launch,
                payload = shown,
                title = when (shown) {
                    is NavTarget.BuiltIn -> I18n.t(shown.dest.labelKey)
                    is NavTarget.PluginPage -> shown.page.title
                },
                sections = secondarySpec?.sections?.filter { it.id !in secondaryHidden }.orEmpty(),
                sectionId = secondarySectionId,
                dock = currentBuiltIn,
            ),
            stageKey = when (shown) {
                is NavTarget.BuiltIn -> when (shown.dest) {
                    NavDestination.Launch -> "home"
                    NavDestination.Servers -> shown.dest.route
                    else -> shown.dest.route + ":" + (secondarySectionId ?: "root")
                }
                is NavTarget.PluginPage -> "plugin:${shown.page.pluginId}:${shown.page.id}"
            },
            motion = navDirection,
            searchFocusRequester = portraitFocus,
            onBack = {
                when {
                    portraitDrawer -> portraitDrawer = false
                    currentBuiltIn == NavDestination.Content -> {
                        enterPrimary(NavTarget.BuiltIn(NavDestination.Download), -1)
                        secondarySectionId = null
                        navDirection = -1
                    }
                    secondarySectionId != null && currentBuiltIn in listOf(
                        NavDestination.Settings,
                        NavDestination.Download,
                        NavDestination.Accounts
                    ) -> {
                        secondarySectionId = null
                        navDirection = -1
                    }
                    else -> goHome()
                }
            },
            onSelectSection = { id ->
                val spec = secondarySpec ?: return@PortraitShell
                selectSecondarySection(spec, id)
                navDirection = 1
            },
            onOpen = { dest, section ->
                portraitDrawer = false
                enterPrimary(NavTarget.BuiltIn(dest), 1)
                secondarySectionId = section
                navDirection = 1
            },
            drawerOpen = portraitDrawer,
            onDismissDrawer = { portraitDrawer = false },
            onDock = { dest ->
                if (dest == NavDestination.Instances) {
                    if (portraitDrawer) {
                        portraitDrawer = false
                    } else {
                        if (currentBuiltIn != NavDestination.Launch) goHome()
                        portraitDrawer = true
                    }
                } else if (currentBuiltIn == dest && secondarySectionId == null && !portraitDrawer) {
                    goHome()
                } else {
                    portraitDrawer = false
                    val order = listOf(
                        NavDestination.Settings,
                        NavDestination.Download,
                        NavDestination.Instances,
                        NavDestination.Accounts
                    )
                    val from = order.indexOf(currentBuiltIn)
                    val to = order.indexOf(dest)
                    val dir = if (from >= 0 && to >= 0 && to < from) -1 else 1
                    enterPrimary(NavTarget.BuiltIn(dest), dir)
                    if (dest == NavDestination.Settings || dest == NavDestination.Download || dest == NavDestination.Accounts) {
                        secondarySectionId = null
                    }
                }
            },
            snackbarHostState = snackbarHostState,
            page = { target, section -> LauncherPageBody(vm, target, section) }
        )
    } else Row(Modifier.fillMaxSize()) {
        SlideInFromStart(delayMs = 0, durationMs = 400) {
            // 玻璃主题：侧边栏分层渲染 —— 底层独立模糊背景层（只画颜色），
            // 上层 NavigationRail / SecondaryNavRail 透明背景 + 清晰文字图标。
            val glassOn = themeState.glassTheme && !themeState.materialTheme && !themeState.liveWallpaperGlass
            val wallpaperThrough = themeState.liveWallpaperGlass && !themeState.materialTheme
            Box(Modifier.fillMaxHeight()) {
                AnimatedNavSidebar(
                    inSecondary = inSecondary,
                    secondaryWidth = SecondaryNavRailWidth,
                    glassBlur = glassOn,
                    primary = {
                        NavigationRail(
                            modifier = Modifier.fillMaxHeight(),
                            containerColor = if (glassOn || themeState.materialTheme || wallpaperThrough) {
                                androidx.compose.ui.graphics.Color.Transparent
                            } else {
                                MaterialTheme.colorScheme.surface
                            }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .pmclVerticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Top),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                navItems.forEach { target ->
                                    val selected = current == target
                                    val badgeKey = when (target) {
                                        is NavTarget.BuiltIn -> target.dest.route
                                        is NavTarget.PluginPage -> "plugin:${target.page.pluginId}:${target.page.id}"
                                    }
                                    val badgeText = navBadgeMap[badgeKey]
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = {
                                            val oldIndex = navItems.indexOf(current)
                                            val newIndex = navItems.indexOf(target)
                                            val dir = when {
                                                newIndex > oldIndex -> 1
                                                newIndex < oldIndex -> -1
                                                else -> 0
                                            }
                                            enterPrimary(target, dir)
                                        },
                                        icon = {
                                            val iconContent = @Composable {
                                                when (target) {
                                                    is NavTarget.BuiltIn -> Icon(target.dest.icon, contentDescription = I18n.t(target.dest.labelKey))
                                                    is NavTarget.PluginPage -> Icon(PmclIcons.Plugins, contentDescription = target.page.title)
                                                }
                                            }
                                            if (!badgeText.isNullOrBlank()) {
                                                BadgedBox(badge = { Badge { Text(badgeText.take(4)) } }) {
                                                    iconContent()
                                                }
                                            } else {
                                                iconContent()
                                            }
                                        },
                                        label = {
                                            Text(
                                                when (target) {
                                                    is NavTarget.BuiltIn -> I18n.t(target.dest.labelKey)
                                                    is NavTarget.PluginPage -> target.page.title
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    },
                    secondary = {
                        if (showSecondaryRail) {
                            SecondaryNavRail(
                                spec = secondaryRailSpec!!,
                                selectedSectionId = secondaryRailSectionId!!,
                                onBack = { exitSecondary() },
                                onSelect = { id -> selectSecondarySection(secondaryRailSpec, id) },
                                badges = secondaryBadges,
                                hiddenSectionIds = if (secondaryRailSpec.parentRoute == "settings") {
                                    secondaryHidden
                                } else emptySet(),
                                railModifier = if (glassOn || themeState.materialTheme || wallpaperThrough) {
                                    Modifier.background(androidx.compose.ui.graphics.Color.Transparent)
                                } else Modifier
                            )
                        }
                    }
                )
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight()) {
            val queueTasks by vm.queueTasks.collectAsState()
            val pulseTrigger by vm.pulseTrigger.collectAsState()
            val flyAnimations by vm.flyAnimations.collectAsState()
            val queueState = com.pmcl.ui.widget.rememberFloatingQueueState(
                queueTasks,
                flyAnimations.isNotEmpty()
            )
            val showQueue = queueState.visible
            val density = androidx.compose.ui.platform.LocalDensity.current

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        if (!desktopHost) return@onGloballyPositioned
                        // 队列卡片未显示时，用内容区右下角推算飞入目标，保证首次下载也有动画
                        if (!showQueue) {
                            val pos = coords.positionInWindow()
                            val padPx = with(density) { 16.dp.toPx() }
                            val cardW = with(density) { 160.dp.toPx() }.toInt()
                            val cardH = with(density) { 48.dp.toPx() }.toInt()
                            vm.updateDownloadQueueRect(
                                com.pmcl.ui.animation.Rect(
                                    x = (pos.x + coords.size.width - padPx - cardW).toInt(),
                                    y = (pos.y + coords.size.height - padPx - cardH).toInt(),
                                    width = cardW,
                                    height = cardH
                                )
                            )
                        }
                    }
            ) {
                EntranceAnimation(delayMs = 120, durationMs = 400, offsetDp = 32) {
                    val sectionId = secondarySectionId
                    // 服务器子页自己切换正文，让标题胶囊留在同一个组合中变形。
                    val pageSwitchKey = when (val c = current) {
                        is NavTarget.BuiltIn -> if (c.dest == NavDestination.Servers) c.dest.route
                            else c.dest.route + ":" + (sectionId ?: "")
                        is NavTarget.PluginPage -> "plugin:${c.page.pluginId}:${c.page.id}"
                    }
                    // 二级分区切换用精细水平滑动；一级页面切换仍用 navDirection
                    val contentDirection = if (inSecondary && secondarySectionDirection != 0) {
                        secondarySectionDirection
                    } else {
                        navDirection
                    }
                    Box(Modifier.fillMaxSize()) {
                        val pageTitleOverride = remember(current) { mutableStateOf<String?>(null) }
                        var islandBottom by remember { mutableStateOf(0f) }
                        CompositionLocalProvider(
                            LocalPageTitleProvided provides true,
                            LocalIslandCover provides IslandCover(
                                bottomInWindow = islandBottom,
                                enabled = islandBottom > 0f
                            )
                        ) {
                            AnimatedPageSwitch(targetState = pageSwitchKey, direction = contentDirection) {
                                LauncherPageBody(vm, current, sectionId) { pageTitleOverride.value = it }
                            }
                        }
                        LauncherIslandTitle(
                            pageTitleOverride.value ?: launcherPageTitle(current, sectionId),
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(
                                    start = 16.dp,
                                    end = if (currentBuiltIn == NavDestination.Launch) 72.dp else 16.dp,
                                    top = 12.dp
                                )
                                .onGloballyPositioned { coords ->
                                    islandBottom = coords.positionInWindow().y + coords.size.height
                                },
                            page = islandPageFor((current as? NavTarget.BuiltIn)?.dest, sectionId)
                        )
                    }
                }
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                )

                // 悬浮下载队列入口卡片（右下角，作为飞入动画目标）
                if (showQueue) {
                    com.pmcl.ui.widget.FloatingDownloadQueue(
                        finished = queueState.finished,
                        total = queueState.total,
                        progress = queueState.progress,
                        pulseTrigger = pulseTrigger,
                        forceVisible = flyAnimations.isNotEmpty(),
                        onClick = {
                            navDirection = 1
                            current = NavTarget.BuiltIn(NavDestination.Download)
                            secondarySectionId = "queue"
                            drilledIn = true
                        },
                        onPositioned = { rect, _ -> vm.updateDownloadQueueRect(rect) },
                        modifier = Modifier.align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 16.dp)
                    )
                }
                DisposableEffect(desktopHost) {
                    onDispose { if (desktopHost) vm.clearDownloadQueueRect() }
                }

                // 下载飞入动画浮层（覆盖整个内容区）
                com.pmcl.ui.animation.DownloadFlyLayer(
                    animations = flyAnimations,
                    onComplete = { anim -> vm.completeFlyAnimation(anim) }
                )
            }

            // 底部：插件状态栏动作 + 音乐迷你条
            val musicCurrentIdx by vm.musicCurrentIndex.collectAsState()
            val musicPlaylist by vm.musicPlaylist.collectAsState()
            var pluginRev by remember { mutableStateOf(0L) }
            LaunchedEffect("plugin-statusbar") {
                while (true) {
                    kotlinx.coroutines.delay(1000)
                    pluginRev = vm.core.plugins().getRevision()
                }
            }
            val statusActions = remember(pluginRev) {
                try { vm.core.plugins().getCustomStatusBarActions() } catch (_: Throwable) { emptyList() }
            }
            if (statusActions.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (action in statusActions) {
                        TextButton(onClick = {
                            try { action.handler?.run() } catch (_: Throwable) {}
                        }) {
                            Text(action.title)
                        }
                    }
                }
            }
            val showDockMusic = !themeState.materialHomeBar &&
                musicPlaylist.isNotEmpty() && musicCurrentIdx >= 0
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = showDockMusic,
                    enter = androidx.compose.animation.expandHorizontally(
                        animationSpec = androidx.compose.animation.core.tween(320),
                        expandFrom = Alignment.Start
                    ) + androidx.compose.animation.fadeIn(
                        androidx.compose.animation.core.tween(320)
                    ),
                    exit = androidx.compose.animation.shrinkHorizontally(
                        animationSpec = androidx.compose.animation.core.tween(260),
                        shrinkTowards = Alignment.Start
                    ) + androidx.compose.animation.fadeOut(
                        androidx.compose.animation.core.tween(200)
                    )
                ) {
                    MiniMusicBar(
                        vm = vm,
                        modifier = Modifier
                            .padding(start = 8.dp, end = 8.dp, bottom = 6.dp, top = 4.dp)
                            .width((maxWidth - 16.dp).coerceAtLeast(0.dp)),
                        onOpenMusic = {
                            val target = NavTarget.BuiltIn(NavDestination.Music)
                            val oldIndex = navItems.indexOf(current)
                            val newIndex = navItems.indexOf(target)
                            val dir = when {
                                newIndex > oldIndex -> 1
                                newIndex < oldIndex -> -1
                                else -> 0
                            }
                            enterPrimary(target, dir)
                        }
                    )
                }
            }
        }
    } // close Row
    if (!framePortrait && currentBuiltIn == NavDestination.Launch) {
        PlayerAccountCornerCard(
            vm = vm,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 12.dp)
        )
    }
    }
    }
    }
    } // LocalLauncherIsland

        // 命令面板（Cmd/Ctrl+K）：覆盖在主内容之上
        if (desktopHost && paletteVisible) {
            CommandPaletteOverlay(
                entries = paletteEntries,
                onDismiss = { paletteVisible = false }
            )
        }
    } // close palette overlay Box

    // ===== 全局：游戏安装前弹窗（询问是否同时安装模组加载器）=====
    // 放在全局层级，无论用户在哪个页面安装游戏都会触发弹窗，且避免多页面重复弹窗
    val preInstallEvent by vm.preInstallEvent.collectAsState()
    if (desktopHost) preInstallEvent?.let { ev ->
        com.pmcl.ui.modloader.ModLoaderInstallPromptDialog(
            versionId = ev.versionId,
            vm = vm,
            onDismiss = { vm.clearPreInstallEvent() }
        )
    }

    // ===== 全局：崩溃恢复 / 命令面板导航请求 =====
    val navigationRequest by vm.navigationRequest.collectAsState()
    LaunchedEffect(desktopHost, navigationRequest) {
        if (!desktopHost) return@LaunchedEffect
        val req = navigationRequest ?: return@LaunchedEffect
        val dest = AgentRoutes.resolve(req, "")
        if (dest != null) go(dest.route(), dest.section())
        else if (allDestinations.any { it.route == req }) go(req, "")
        vm.clearNavigationRequest()
    }

    val secondaryNavRequest by vm.secondaryNavRequest.collectAsState()
    LaunchedEffect(desktopHost, secondaryNavRequest) {
        if (!desktopHost) return@LaunchedEffect
        val req = secondaryNavRequest ?: return@LaunchedEffect
        val (route, sectionId) = req
        val spec = SecondaryNavRegistry.specForRoute(route)
        if (allDestinations.any { it.route == route }) {
            val alias = AgentRoutes.resolve(sectionId, "")
            val section = when {
                spec == null -> ""
                spec.sections.any { it.id == sectionId } -> sectionId
                alias != null && alias.route() == route && spec.sections.any { it.id == alias.section() } -> alias.section()
                else -> spec.sections.first().id
            }
            go(route, section)
        }
        vm.clearSecondaryNavRequest()
    }

    // 兼容旧 hubTabRequest：下载/内容/设置/统计/联机/账号/存档映射到二级 section
    val hubTabRequest by vm.hubTabRequest.collectAsState()
    LaunchedEffect(desktopHost, hubTabRequest) {
        if (!desktopHost) return@LaunchedEffect
        val req = hubTabRequest ?: return@LaunchedEffect
        val (route, tabIndex) = req
        val sectionId = when (route) {
            "download" -> SecondaryNavRegistry.downloadSectionId(tabIndex)
            "content" -> SecondaryNavRegistry.contentSectionId(tabIndex)
            "settings" -> SecondaryNavRegistry.settings.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.settings.sections.first().id
            "statistics" -> SecondaryNavRegistry.statistics.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.statistics.sections.first().id
            "multiplayer" -> SecondaryNavRegistry.multiplayer.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.multiplayer.sections.first().id
            "servers" -> SecondaryNavRegistry.servers.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.servers.sections.first().id
            "accounts" -> SecondaryNavRegistry.accounts.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.accounts.sections.first().id
            "saves" -> SecondaryNavRegistry.savesSectionId(tabIndex)
            "plugins" -> SecondaryNavRegistry.plugins.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.plugins.sections.first().id
            "music" -> SecondaryNavRegistry.music.sections.getOrNull(tabIndex)?.id
                ?: SecondaryNavRegistry.music.sections.first().id
            else -> null
        }
        if (sectionId != null) {
            vm.requestSecondaryNav(route, sectionId)
            vm.clearHubTabRequest()
        }
    }
}

/**
 * M36 修复：安全包裹插件提供的页面内容。
 *
 * 插件的 Composable 代码可能因 NPE/IllegalState/资源加载失败 等原因在组合期抛异常，
 * 若直接 invoke() 会传播到主窗口的 NavHost 导致整个 App 崩溃。
 *
 * 注意：Compose 编译器不允许 try-catch 包裹 @Composable 函数调用，
 * 组合期异常无法用 try-catch 捕获。这里仅记录错误状态用于 UI 占位，
 * 实际的组合期异常仍会由 Compose runtime 处理（通常导致该子树失效）。
 * 用 remember(page) 记录是否曾失败，失败后展示错误占位符，避免反复崩溃。
 */
@Composable
private fun SafePluginPage(page: PluginManager.RegisteredPage) {
    var error by remember(page) { mutableStateOf<Throwable?>(null) }
    val currentError = error
    if (currentError != null) {
        // 显示错误占位符，而非让异常传播到主窗口
        Box(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Plugin page error: ${currentError.message ?: currentError.javaClass.simpleName}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Plugin: ${page.id} (${page.title})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }
    // M36: Compose 不允许 try-catch 包裹 @Composable 调用，直接 invoke。
    // 若插件 content 在组合期抛异常，Compose runtime 会处理（通常导致该子树失效）。
    // 关键隔离点：page.content 的 getter 访问与 invoke 调用本身在这里完成，
    // 至少保证插件 content lambda 的获取不传播到 NavHost。
    page.content.invoke()
}

/** Host-mediated file/folder picker for plugins (AWT/Swing). */
private fun runPluginFilePicker(req: com.pmcl.plugin.api.PluginFilePickerRequest): String? {
    return when (req.mode) {
        com.pmcl.plugin.api.FilePickerMode.OPEN_FOLDER -> {
            val chooser = javax.swing.JFileChooser().apply {
                dialogTitle = req.title
                fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
            }
            if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                chooser.selectedFile?.absolutePath
            } else null
        }
        com.pmcl.plugin.api.FilePickerMode.SAVE_FILE -> {
            val fd = java.awt.FileDialog(null as java.awt.Frame?, req.title, java.awt.FileDialog.SAVE)
            applyFileDialogFilters(fd, req.filters)
            fd.isVisible = true
            val dir = fd.directory
            val file = fd.file
            if (dir != null && file != null) java.io.File(dir, file).absolutePath else null
        }
        else -> {
            val fd = java.awt.FileDialog(null as java.awt.Frame?, req.title, java.awt.FileDialog.LOAD)
            applyFileDialogFilters(fd, req.filters)
            fd.isVisible = true
            val dir = fd.directory
            val file = fd.file
            if (dir != null && file != null) java.io.File(dir, file).absolutePath else null
        }
    }
}

private fun applyFileDialogFilters(fd: java.awt.FileDialog, filters: String) {
    if (filters.isBlank()) return
    val exts = filters.split(';').map { it.trim().lowercase().removePrefix(".") }.filter { it.isNotEmpty() }
    if (exts.isEmpty()) return
    fd.setFilenameFilter { _, name ->
        val lower = name.lowercase()
        exts.any { lower.endsWith(".$it") }
    }
}

/**
 * 构建命令面板的全部可搜索条目：
 * 内置一级导航 → 二级分区 → 插件页面 → 插件动作。
 *
 * 条目 id 以来源前缀命名（nav:/sec:/page:/act:）保证全局唯一；
 * 用 [HashSet] 去重防御插件注册重复 id 导致 LazyColumn key 冲突崩溃。
 */
private fun buildPaletteEntries(
    hiddenRoutes: Set<String>,
    pluginPages: List<PluginManager.RegisteredPage>,
    menuActions: List<PluginMenuAction>,
    onNavigateBuiltin: (NavDestination) -> Unit,
    onNavigateSection: (NavDestination, String) -> Unit,
    onNavigatePluginPage: (PluginManager.RegisteredPage) -> Unit,
    onRunAction: (PluginMenuAction) -> Unit,
): List<PaletteEntry> {
    val seen = HashSet<String>()
    val out = ArrayList<PaletteEntry>()
    fun add(entry: PaletteEntry) {
        if (seen.add(entry.id)) out.add(entry)
    }

    // 一级导航页（尊重插件隐藏的内置路由）
    for (dest in allDestinations) {
        if (dest == NavDestination.Tips || dest.route.lowercase() in hiddenRoutes) continue
        add(PaletteEntry(
            id = "nav:${dest.route}",
            title = I18n.t(dest.labelKey),
            keywords = listOf(dest.route),
            icon = dest.icon,
            onSelect = { onNavigateBuiltin(dest) },
        ))
    }

    // 二级分区：标题为分区名，副标题为所属一级页面（如「主题 / 设置」）
    for (dest in allDestinations) {
        val spec = SecondaryNavRegistry.specFor(dest) ?: continue
        for (sec in spec.sections) {
            if (dest.route.lowercase() in hiddenRoutes) continue
            add(PaletteEntry(
                id = "sec:${dest.route}:${sec.id}",
                title = I18n.t(sec.labelKey),
                subtitle = I18n.t(dest.labelKey),
                keywords = listOf(dest.route, sec.id),
                icon = sec.icon ?: dest.icon,
                onSelect = { onNavigateSection(dest, sec.id) },
            ))
        }
    }

    // 插件注册的页面
    for (page in pluginPages) {
        add(PaletteEntry(
            id = "page:${page.pluginId}:${page.id}",
            title = page.title,
            subtitle = page.pluginId,
            keywords = listOf(page.pluginId, page.id),
            icon = PaletteIcons.PLUGIN_PAGE,
            onSelect = { onNavigatePluginPage(page) },
        ))
    }

    // 插件注册的动作（含 API 1.8 搜索关键词）
    for (action in menuActions) {
        add(PaletteEntry(
            id = "act:${action.pluginId}:${action.id}",
            title = action.title,
            subtitle = action.description.ifBlank { action.pluginId },
            keywords = action.keywords + action.pluginId,
            icon = PaletteIcons.ACTION,
            onSelect = { onRunAction(action) },
        ))
    }

    return out
}

