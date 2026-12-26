package com.pmcl.ui.animation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.pmcl.core.download.DownloadQueueManager.TaskStatus
import com.pmcl.core.i18n.I18n
import com.pmcl.ui.viewmodel.LauncherViewModel
import kotlinx.coroutines.delay

internal val LocalLauncherIsland = staticCompositionLocalOf<LauncherViewModel?> { null }
internal val LocalStartupWelcomeShown = staticCompositionLocalOf<MutableState<Boolean>?> { null }

internal data class IslandActivity(
    val label: String,
    val tint: Color,
    val progress: Float? = null,
    val detail: String? = null,
)

/**
 * Watches structured launcher states rather than the last log/status message.
 *
 * 优先级：全局活动（启动 / 安装 / 下载队列 / 扫描 / 运行中）→ 当前页面自己的进行中工作
 * → 后台音乐播放。没有活动就只显示页面名，不展示常驻摘要。
 */
@Composable
internal fun LauncherIslandTitle(
    title: String,
    modifier: Modifier = Modifier,
    page: IslandPage = IslandPage.Generic,
) {
    val sharedWelcomeShown = LocalStartupWelcomeShown.current
    val welcomeShown = sharedWelcomeShown ?: remember { mutableStateOf(false) }
    var idleMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(page, title) {
        idleMessage = null
        if (page == IslandPage.Launch) {
            if (!welcomeShown.value) {
                welcomeShown.value = true
                idleMessage = I18n.t("launch.welcome")
                delay(3_200)
                idleMessage = null
                delay(56_800)
            } else {
                delay(60_000)
            }
            idleMessage = I18n.t(LAUNCH_IDLE_MESSAGE_KEYS.random())
            delay(15_000)
            idleMessage = null
        }
    }
    val displayTitle = idleMessage ?: title
    val vm = LocalLauncherIsland.current
    if (vm == null) {
        IslandPageTitle(displayTitle, modifier)
        return
    }

    val preparing by vm.isLaunchPreparing.collectAsState()
    val installing by vm.installing.collectAsState()
    val queue by vm.queueSummary.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val javaScanning by vm.javaScanning.collectAsState()
    val instances by vm.runningInstances.collectAsState()
    val speedBps by vm.downloadSpeedBps.collectAsState()
    val pageActivity = islandPageActivity(vm, page)
    val musicActivity = musicIslandActivity(vm)
    val pluginStatuses = LocalPluginIslandStatuses.current
    val installProgress by vm.installProgress.collectAsState()
    val queueTasks by vm.queueTasks.collectAsState()

    // 收集所有活动，按优先级排序；首个进主胶囊，其余进右侧并排胶囊。
    val activities = buildList {
        if (preparing) add(IslandActivity(I18n.t("launch.starting"), IslandAmber))
        if (installing) {
            val fraction = installProgress?.let { it.completed.fractionOf(it.total) }
            add(IslandActivity(I18n.t("launch.downloading"), IslandBlue, fraction))
        }
        if (queue.active() > 0) {
            val active = queueTasks.filter { it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING }
            // The aggregate summary also contains old completed/failed jobs.
            val progress = if (active.isNotEmpty() && active.all { it.totalBytes > 0L }) {
                active.sumOf { it.completedBytes.coerceIn(0L, it.totalBytes).toDouble() }
                    .div(active.sumOf { it.totalBytes.toDouble() }).toFloat().coerceIn(0f, 1f)
            } else null
            val percent = progress?.let { "${(it * 100).toInt()}%" } ?: ""
            val speed = if (speedBps > 0L) formatIslandSpeed(speedBps) else ""
            val detail = listOfNotNull(
                percent.takeIf { it.isNotBlank() },
                speed.takeIf { it.isNotBlank() },
                I18n.t("island.queue_detail", queue.running, queue.queued, queue.done)
            ).joinToString(" · ")
            add(IslandActivity(I18n.t("island.download_tasks", queue.active()), IslandBlue, progress, detail))
        }
        friendMessageIslandActivity(vm)?.let { add(it) }
        pageActivity?.let { add(it) }
        if (scanning || javaScanning) add(IslandActivity(I18n.t("launch.scanning"), IslandAmber))
        if (instances.isNotEmpty()) {
            add(IslandActivity(I18n.t("island.running_games", instances.size), IslandGreen))
        }
        musicActivity?.let { add(it) }
    }
    val pluginActivities = pluginStatuses.take(MAX_ISLAND_CAPSULES).map { status ->
        IslandActivity(status.title, IslandBlue, status.progress?.toFloat(), status.detail.takeIf { it.isNotBlank() })
    }
    val extras = if (pluginActivities.isEmpty()) {
        activities.drop(1).take(MAX_ISLAND_CAPSULES)
    } else {
        (activities.drop(1).take(MAX_ISLAND_CAPSULES - 1) + pluginActivities).take(MAX_ISLAND_CAPSULES)
    }
    IslandPageTitle(displayTitle, modifier, activities.firstOrNull(), extras)
}

private const val MAX_ISLAND_CAPSULES = 3
private val LAUNCH_IDLE_MESSAGE_KEYS = listOf(
    "launch.idle_message.1",
    "launch.idle_message.2",
    "launch.idle_message.3",
    "launch.idle_message.4",
    "launch.idle_message.5",
)

internal fun Long.fractionOf(total: Long): Float? =
    if (total > 0L) (toDouble() / total).toFloat().coerceIn(0f, 1f) else null

/** 灵动岛用的简短速率文本：KB/s 或 MB/s。 */
private fun formatIslandSpeed(bps: Long): String {
    val kb = bps / 1024.0
    return if (kb >= 1024) "${"%.1f".format(kb / 1024)} MB/s" else "${"%.0f".format(kb)} KB/s"
}
