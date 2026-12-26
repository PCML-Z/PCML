package com.pmcl.ui.animation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import com.pmcl.core.i18n.I18n
import com.pmcl.core.multiplayer.MultiplayerManager
import com.pmcl.music.player.PlaybackState
import com.pmcl.plugin.api.PluginIslandStatusUpdate
import com.pmcl.ui.navigation.NavDestination
import com.pmcl.ui.viewmodel.ContentToggleKind
import com.pmcl.ui.viewmodel.ContentTogglePhase
import com.pmcl.ui.viewmodel.LauncherViewModel

internal val LocalPluginIslandStatuses =
    androidx.compose.runtime.staticCompositionLocalOf<List<PluginIslandStatusUpdate>> { emptyList() }
internal val LocalSettingsToggleFeedback =
    androidx.compose.runtime.staticCompositionLocalOf<((Boolean) -> Unit)?> { null }

/**
 * 页面身份：只在两类状态上用——全局活动（启动/安装/下载队列/扫描/游戏运行），
 * 以及该页面真正「进行中」的工作。不展示版本、账号、在线人数这类常驻摘要。
 */
internal enum class IslandPage {
    Generic, Launch, Download, Servers, Accounts, Settings, Mio,
    Content, Music, Multiplayer, Friends, Nbt, Terminal, News, Instances, Statistics
}

internal val IslandBlue = Color(0xFF8DC9FF)
internal val IslandAmber = Color(0xFFFFCF78)
internal val IslandGreen = Color(0xFF9DE3A6)
internal val IslandRed = Color(0xFFFF9A8B)

/** 一级导航目的地和当前分区 → 灵动岛页面身份。插件页没有专属状态，归入 [IslandPage.Generic]。 */
internal fun islandPageFor(dest: NavDestination?, sectionId: String? = null): IslandPage = when (dest) {
    NavDestination.Launch -> IslandPage.Launch
    NavDestination.Download -> IslandPage.Download
    NavDestination.Accounts -> IslandPage.Accounts
    NavDestination.Settings -> if (sectionId == "mio") IslandPage.Mio else IslandPage.Settings
    NavDestination.Content -> IslandPage.Content
    NavDestination.Music -> IslandPage.Music
    NavDestination.Multiplayer -> IslandPage.Multiplayer
    NavDestination.Friends -> IslandPage.Friends
    NavDestination.Instances -> IslandPage.Instances
    NavDestination.Statistics -> IslandPage.Statistics
    else -> IslandPage.Generic
}

/** 只返回进行中的工作；没有则返回 null。 */
@Composable
internal fun islandPageActivity(vm: LauncherViewModel, page: IslandPage): IslandActivity? = when (page) {
    IslandPage.Download -> downloadIslandActivity(vm)
    IslandPage.Accounts -> accountsIslandActivity(vm)
    IslandPage.Content -> contentIslandActivity(vm)
    IslandPage.Multiplayer -> multiplayerIslandActivity(vm)
    IslandPage.Friends -> friendsIslandActivity(vm)
    IslandPage.Instances -> instancesIslandActivity(vm)
    IslandPage.Statistics -> perfIslandActivity(vm)
    IslandPage.Mio -> mioModeIslandActivity(vm)
    IslandPage.Settings -> settingsIslandActivity(vm)
    else -> null
}

@Composable
private fun mioModeIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val visible by vm.mioModeOpenAnimationVisible.collectAsState()
    return if (visible) IslandActivity("OPEN PMCL", IslandGreen, detail = "MAX 200%")
    else settingsIslandActivity(vm)
}

@Composable
private fun settingsIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val feedback by vm.settingsToggleIslandFeedback.collectAsState()
    return feedback?.let {
        IslandActivity(
            I18n.t(if (it.enabled) "island.setting_enabled" else "island.setting_disabled"),
            if (it.enabled) IslandGreen else IslandAmber,
            detail = it.sectionName
        )
    }
}

/**
 * 实时性能界面打开时显示 CPU / 内存 / JVM 堆占用。
 * 数值在详情行（不参与动画 key），1.5s 采样一次只重绘文本。
 */
@Composable
private fun perfIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val active by vm.perfMonitorActive.collectAsState()
    val snapshot by vm.perfSnapshot.collectAsState()
    if (!active) return null
    val s = snapshot ?: return IslandActivity(I18n.t("island.perf_sampling"), IslandAmber)
    val detail = I18n.t(
        "island.perf_detail",
        s.cpuPercent, s.memPercent, s.heapPercent,
        formatIslandNet(s.netDownKbS), formatIslandNet(s.netUpKbS)
    )
    return IslandActivity(
        I18n.t("island.perf_title"),
        IslandGreen,
        (s.cpuPercent / 100f).coerceIn(0f, 1f),
        detail
    )
}

/** KB/s 转 MB/s 或 KB/s，用于灵动岛网络速率。 */
private fun formatIslandNet(kbS: Double): String =
    if (kbS >= 1024) "${"%.1f".format(kbS / 1024)} MB/s" else "${"%.0f".format(kbS)} KB/s"

// ===== 下载 =====

@Composable
private fun downloadIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val javaDownloading by vm.javaDownloading.collectAsState()
    return if (javaDownloading) IslandActivity(I18n.t("island.java_downloading"), IslandBlue) else null
}

// ===== 账号 =====

@Composable
private fun accountsIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val loggingIn by vm.loggingIn.collectAsState()
    val consent by vm.microsoftConsentPending.collectAsState()
    val deviceCode by vm.deviceCode.collectAsState()
    return when {
        loggingIn -> IslandActivity(I18n.t("island.logging_in"), IslandAmber)
        consent -> IslandActivity(I18n.t("island.consent_pending"), IslandAmber)
        deviceCode != null -> IslandActivity(I18n.t("island.device_code", deviceCode?.userCode ?: ""), IslandAmber)
        else -> null
    }
}

// ===== 内容（模组 / 整合包） =====

@Composable
private fun contentIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val modpackBusy by vm.modpackBusy.collectAsState()
    val modpackProgress by vm.modpackProgress.collectAsState()
    val checkingUpdates by vm.checkingUpdates.collectAsState()
    val checkProgress by vm.updateCheckProgress.collectAsState()
    val updatingMod by vm.updatingMod.collectAsState()
    val depFiles by vm.installingDepFiles.collectAsState()
    val contentToggleFeedback by vm.contentToggleIslandFeedback.collectAsState()
    val contentToggleActivity = contentToggleFeedback?.let { feedback ->
        val typeName = when (feedback.kind) {
            ContentToggleKind.MOD -> null
            ContentToggleKind.SHADER -> I18n.t("island.content_shader")
            ContentToggleKind.RESOURCE_PACK -> I18n.t("island.content_resource_pack")
            ContentToggleKind.DATAPACK -> I18n.t("island.content_datapack")
        }
        val label = if (feedback.kind == ContentToggleKind.MOD) {
            val labelKey = when (feedback.phase) {
                ContentTogglePhase.WORKING -> if (feedback.enabled) "island.mod_enabling" else "island.mod_disabling"
                ContentTogglePhase.SUCCEEDED -> if (feedback.enabled) "island.mod_enabled" else "island.mod_disabled"
                ContentTogglePhase.FAILED -> "island.mod_toggle_failed"
            }
            I18n.t(labelKey)
        } else {
            val labelKey = when (feedback.phase) {
                ContentTogglePhase.WORKING -> if (feedback.enabled) "island.content_enabling" else "island.content_disabling"
                ContentTogglePhase.SUCCEEDED -> if (feedback.enabled) "island.content_enabled" else "island.content_disabled"
                ContentTogglePhase.FAILED -> "island.content_toggle_failed"
            }
            I18n.t(labelKey, typeName)
        }
        val tint = when (feedback.phase) {
            ContentTogglePhase.WORKING -> IslandAmber
            ContentTogglePhase.SUCCEEDED -> if (feedback.enabled) IslandGreen else IslandAmber
            ContentTogglePhase.FAILED -> IslandRed
        }
        IslandActivity(label, tint, detail = feedback.itemName)
    }
    return when {
        modpackBusy -> IslandActivity(
            I18n.t("island.modpack_busy"), IslandBlue,
            modpackProgress?.let { it.completed.fractionOf(it.total) }
        )
        contentToggleActivity != null -> contentToggleActivity
        checkingUpdates -> IslandActivity(
            I18n.t("island.mods_checking", checkProgress.first, checkProgress.second),
            IslandAmber,
            checkProgress.second.takeIf { it > 0 }?.let { checkProgress.first.toFloat() / it }
        )
        updatingMod -> IslandActivity(I18n.t("island.mod_updating"), IslandBlue)
        depFiles.isNotEmpty() -> IslandActivity(I18n.t("island.deps_installing", depFiles.size), IslandBlue)
        else -> null
    }
}

// ===== 音乐 =====

/**
 * 音乐是跨页面的后台活动，作为全局状态在任意页面显示。
 * 播放时间放在详情行（不参与动画 key），每秒变化只重绘文本，不会触发闪烁。
 */
@Composable
internal fun musicIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val state by vm.musicPlaybackState.collectAsState()
    val index by vm.musicCurrentIndex.collectAsState()
    val playlist by vm.musicPlaylist.collectAsState()
    val currentMs by vm.musicCurrentMs.collectAsState()
    val durationMs by vm.musicDurationMs.collectAsState()
    val title = playlist.getOrNull(index)?.title?.takeIf { it.isNotBlank() } ?: return null
    val fraction = if (durationMs > 0L) (currentMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f) else null
    val detail = if (durationMs > 0L) "${formatIslandTime(currentMs)} / ${formatIslandTime(durationMs)}" else null
    return when (state) {
        PlaybackState.LOADING -> IslandActivity(I18n.t("island.music_loading", title), IslandAmber)
        PlaybackState.PLAYING -> IslandActivity(I18n.t("island.music_playing", title), IslandGreen, fraction, detail)
        PlaybackState.PAUSED -> IslandActivity(I18n.t("island.music_paused", title), IslandAmber, fraction, detail)
        else -> null
    }
}

@Composable
internal fun friendMessageIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val notification by vm.friendMessageNotification.collectAsState()
    return notification?.let {
        IslandActivity(
            I18n.t("island.friend_message", it.sender),
            IslandGreen,
            detail = it.preview
        )
    }
}

/** 毫秒转 m:ss，用于灵动岛音乐进度时间。 */
private fun formatIslandTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return "${totalSec / 60L}:${(totalSec % 60L).toString().padStart(2, '0')}"
}

// ===== 联机 =====

@Composable
private fun multiplayerIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val state by vm.mpState.collectAsState()
    val progress by vm.mpProgress.collectAsState()
    val detail = progress.takeIf { it.isNotBlank() }
    return when (state) {
        MultiplayerManager.State.DOWNLOADING ->
            IslandActivity(detail ?: I18n.t("island.mp_downloading"), IslandBlue)
        MultiplayerManager.State.CONNECTING ->
            IslandActivity(detail ?: I18n.t("island.mp_connecting"), IslandAmber)
        MultiplayerManager.State.FAILED -> IslandActivity(I18n.t("island.mp_failed"), IslandRed)
        else -> null
    }
}

// ===== 好友 =====

@Composable
private fun friendsIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val plan by vm.neighborPlan.collectAsState()
    return if (plan != null) IslandActivity(I18n.t("island.neighbor_pending"), IslandAmber) else null
}

// ===== 实例 =====

@Composable
private fun instancesIslandActivity(vm: LauncherViewModel): IslandActivity? {
    val launching by vm.instanceLaunching.collectAsState()
    return launching?.let { IslandActivity(I18n.t("island.instance_launching", it), IslandAmber) }
}
