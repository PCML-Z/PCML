package com.pmcl.ui.page
import com.pmcl.ui.widget.pmclVerticalScroll

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.ui.navigation.NavDestination
import com.pmcl.ui.navigation.PmclIcons
import com.pmcl.ui.navigation.allDestinations
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.launch
import com.pmcl.ui.viewmodel.refreshInstalledMods

/**
 * 统一搜索项类型。
 *
 * @param title 主标题
 * @param subtitle 副标题/描述
 * @param icon 图标
 * @param group 分组标签（导航/版本/模组/操作）
 * @param matchText 用于匹配的文本（默认=title+subtitle+keywords）
 * @param keywords 额外搜索关键词
 * @param onSelect 选中时的回调
 */
data class SearchItem(
    val title: String,
    val subtitle: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val group: String,
    val keywords: List<String> = emptyList(),
    val onSelect: () -> Unit
)

/** 搜索结果分组 */
data class SearchResultGroup(
    val label: String,
    val items: List<SearchItem>
)

// ===== 分组标签常量（按显示顺序） =====
private const val GROUP_ACTION = "action"
private const val GROUP_NAV = "navigation"
private const val GROUP_VERSION = "version"
private const val GROUP_MOD = "mod"
private const val GROUP_INSTANCE = "instance"

/**
 * 构建全部可搜索项索引（包含导航、版本、模组、快捷操作）。
 *
 * 注意：不能用 `remember { mutableListOf() }` 再反复 add——
 * collectAsState 触发重组时会把旧项叠加上去，结果越搜越重复、越乱。
 *
 * @param vm ViewModel，用于读取版本/模组列表并触发操作
 */
@Composable
fun buildSearchIndex(vm: LauncherViewModel): List<SearchItem> {
    val localInfos by vm.localVersionInfos.collectAsState()
    val mods by vm.installedMods.collectAsState()
    val instances by vm.instances.collectAsState()
    // 语言切换后重建文案（Settings 改语言会写 Preferences 并触发重组）
    val language = vm.preferences.getLanguage()

    return remember(localInfos, mods, instances, language) {
        buildList {
            // ===== 快捷操作 =====
            add(SearchItem(
                title = I18n.t("search.action.launch"),
                subtitle = I18n.t("search.action.launch.desc"),
                icon = PmclIcons.Launch,
                group = GROUP_ACTION,
                keywords = listOf(I18n.t("cmd.kw.launch"), "launch", "play", I18n.t("cmd.kw.start")),
                onSelect = {
                    vm.requestNavigation("launch")
                    vm.launch()
                }
            ))
            add(SearchItem(
                title = I18n.t("search.action.scan_versions"),
                subtitle = I18n.t("search.action.scan_versions.desc"),
                icon = Icons.Filled.Refresh,
                group = GROUP_ACTION,
                keywords = listOf(I18n.t("cmd.kw.scan"), "scan", I18n.t("cmd.kw.refresh"), "refresh", I18n.t("cmd.kw.version")),
                onSelect = { vm.refreshLocalVersions() }
            ))
            add(SearchItem(
                title = I18n.t("search.action.scan_mods"),
                subtitle = I18n.t("search.action.scan_mods.desc"),
                icon = PmclIcons.Plugins,
                group = GROUP_ACTION,
                keywords = listOf(I18n.t("cmd.kw.mod"), "mod", I18n.t("cmd.kw.scan"), "scan"),
                onSelect = {
                    vm.requestSecondaryNav("content", "mods")
                    vm.refreshInstalledMods()
                }
            ))
            add(SearchItem(
                title = I18n.t("search.action.toggle_theme"),
                subtitle = I18n.t("search.action.toggle_theme.desc"),
                icon = Icons.Filled.DarkMode,
                group = GROUP_ACTION,
                keywords = listOf(I18n.t("cmd.kw.theme"), "theme", I18n.t("cmd.kw.dark"), "dark", I18n.t("cmd.kw.toggle"), "toggle"),
                onSelect = { vm.themeState?.toggle() }
            ))
            add(SearchItem(
                title = I18n.t("search.action.settings"),
                subtitle = I18n.t("search.action.settings.desc"),
                icon = PmclIcons.Settings,
                group = GROUP_ACTION,
                keywords = listOf(I18n.t("cmd.kw.settings"), "settings", I18n.t("cmd.kw.preferences"), I18n.t("cmd.kw.config")),
                onSelect = { vm.requestSecondaryNav("settings", "launcher") }
            ))

            // ===== 顶层页面导航 =====
            for (dest in allDestinations) {
                val label = I18n.t(dest.labelKey)
                add(SearchItem(
                    title = label,
                    subtitle = describeRoute(dest.route),
                    icon = dest.icon,
                    group = GROUP_NAV,
                    keywords = keywordsForRoute(dest.route, label),
                    onSelect = { vm.requestNavigation(dest.route) }
                ))
            }

            add(SearchItem(
                title = I18n.t("friend.section.mail"),
                subtitle = I18n.t("friend.mail.hint"),
                icon = PmclIcons.Mail,
                group = GROUP_NAV,
                keywords = listOf(I18n.t("cmd.kw.mail"), "mail", "email", "inbox"),
                onSelect = { vm.requestSecondaryNav("friends", "mail") }
            ))
            add(SearchItem(
                title = I18n.t("friend.connect_chat"),
                subtitle = I18n.t("friend.connect_chat.page"),
                icon = PmclIcons.Globe,
                group = GROUP_NAV,
                keywords = listOf(I18n.t("cmd.kw.chat_server"), "server", "host", "port"),
                onSelect = { vm.requestSecondaryNav("friends", "server") }
            ))

            // ===== Hub / 二级侧栏子页面 =====
            add(SearchItem(I18n.t("nav.mods"), I18n.t("search.hub.mods"), PmclIcons.Plugins, GROUP_NAV, listOf("mod", "mods", I18n.t("cmd.kw.mod"))) {
                vm.requestSecondaryNav("content", "mods")
            })
            add(SearchItem(I18n.t("nav.modpacks"), I18n.t("search.hub.modpacks"), PmclIcons.Modpack, GROUP_NAV, listOf("modpack", I18n.t("cmd.kw.modpack"))) {
                vm.requestSecondaryNav("content", "modpacks")
            })
            add(SearchItem(I18n.t("nav.shaders"), I18n.t("search.hub.shaders"), PmclIcons.Sun, GROUP_NAV, listOf("shader", I18n.t("cmd.kw.shader"), I18n.t("cmd.kw.shader_alt"))) {
                vm.requestSecondaryNav("content", "shaders")
            })
            add(SearchItem(I18n.t("nav.projections"), I18n.t("search.hub.projections"), PmclIcons.Grid, GROUP_NAV, listOf("schematic", "litematic", I18n.t("cmd.kw.projection"))) {
                vm.requestSecondaryNav("content", "projections")
            })
            add(SearchItem(I18n.t("nav.projection_market"), I18n.t("search.hub.market"), PmclIcons.Content, GROUP_NAV, listOf("schematic", "litematic", "reden", "mcs")) {
                vm.requestProjectionMarket()
            })
            add(SearchItem(I18n.t("nav.resourcepacks"), I18n.t("search.hub.resourcepacks"), PmclIcons.Palette, GROUP_NAV, listOf("resource", I18n.t("cmd.kw.resource_pack"), I18n.t("cmd.kw.texture"))) {
                vm.requestSecondaryNav("content", "resourcepacks")
            })
            add(SearchItem(I18n.t("nav.datapacks"), I18n.t("search.hub.datapacks"), PmclIcons.Dataset, GROUP_NAV, listOf("datapack", I18n.t("cmd.kw.datapack"))) {
                vm.requestSecondaryNav("content", "datapacks")
            })
            add(SearchItem(I18n.t("nav.configs"), I18n.t("search.hub.configs"), PmclIcons.Edit, GROUP_NAV, listOf("config", I18n.t("cmd.kw.config"), I18n.t("cmd.kw.edit"))) {
                vm.requestSecondaryNav("content", "configs")
            })
            add(SearchItem(I18n.t("nav.offline_skins"), I18n.t("search.hub.offline_skins"), PmclIcons.Image, GROUP_NAV, listOf("skin", I18n.t("cmd.kw.offline_skin"))) {
                vm.requestSecondaryNav("content", "skins")
            })
            add(SearchItem(I18n.t("nav.memory"), I18n.t("search.hub.memory"), Icons.Filled.Memory, GROUP_NAV, listOf("memory", "ram", I18n.t("cmd.kw.memory"))) {
                vm.requestSecondaryNav("content", "memory")
            })
            add(SearchItem(I18n.t("download.local_versions"), I18n.t("search.hub.local_versions"), PmclIcons.Wrench, GROUP_NAV, listOf("version", I18n.t("cmd.kw.version"), I18n.t("cmd.kw.install"))) {
                vm.requestSecondaryNav("download", "versions")
            })
            add(SearchItem(I18n.t("nav.market"), I18n.t("search.hub.market"), PmclIcons.Content, GROUP_NAV, listOf("market", I18n.t("cmd.kw.market"), I18n.t("cmd.kw.store"))) {
                vm.requestSecondaryNav("download", "market")
            })
            add(SearchItem(I18n.t("settings.curseforge_guide"), I18n.t("search.nav.settings"), PmclIcons.Key, GROUP_NAV, listOf("curseforge", "api", "key", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "network")
            })
            add(SearchItem(I18n.t("nav.queue"), I18n.t("search.hub.queue"), PmclIcons.Download, GROUP_NAV, listOf("queue", I18n.t("cmd.kw.queue"), I18n.t("cmd.kw.download"))) {
                vm.requestSecondaryNav("download", "queue")
            })
            add(SearchItem(I18n.t("nav.wiki"), I18n.t("search.hub.wiki"), PmclIcons.Article, GROUP_NAV, listOf("wiki", I18n.t("cmd.kw.wiki"))) {
                vm.requestSecondaryNav("download", "wiki")
            })
            add(SearchItem(I18n.t("settings.section.java"), I18n.t("search.nav.settings"), PmclIcons.Terminal, GROUP_NAV, listOf("java", "jvm", "agent", "ime", "输入法", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "java")
            })
            add(SearchItem(I18n.t("settings.section.kernels"), I18n.t("search.nav.settings"), PmclIcons.Kernel, GROUP_NAV, listOf("kernel", "csharp", "rust", I18n.t("cmd.kw.kernel"), I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "kernels")
            })
            add(SearchItem(I18n.t("settings.section.automation"), I18n.t("search.nav.settings"), PmclIcons.Bolt, GROUP_NAV, listOf("automation", "kotlin", "java", "cpp", "go", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "automation")
            })
            add(SearchItem(I18n.t("settings.section.theme"), I18n.t("search.nav.settings"), PmclIcons.Palette, GROUP_NAV, listOf("theme", I18n.t("cmd.kw.theme"))) {
                vm.requestSecondaryNav("settings", "theme")
            })
            add(SearchItem(I18n.t("settings.section.cards"), I18n.t("search.nav.settings"), PmclIcons.Image, GROUP_NAV, listOf("card", "background", I18n.t("settings.card_bg"))) {
                vm.requestSecondaryNav("settings", "cards")
            })
            add(SearchItem(I18n.t("settings.section.game"), I18n.t("search.nav.settings"), PmclIcons.Launch, GROUP_NAV, listOf("game", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "game")
            })
            add(SearchItem(I18n.t("settings.section.compile"), I18n.t("search.nav.settings"), PmclIcons.Wrench, GROUP_NAV, listOf("cargo", "cmake", "compile", "toolchain", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "compile")
            })
            add(SearchItem(I18n.t("settings.section.cursor"), I18n.t("search.nav.settings"), PmclIcons.Key, GROUP_NAV, listOf("cursor", "mcp", "agent", "智能体", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "cursor")
            })
            if (System.getProperty("os.name", "").lowercase().contains("mac")) {
                add(SearchItem(I18n.t("settings.mac_game_mode"), I18n.t("search.nav.settings"), PmclIcons.Launch, GROUP_NAV, listOf("game mode", "gamemode", "macos", I18n.t("cmd.kw.settings"))) {
                    vm.requestSecondaryNav("settings", "game")
                })
            }
            add(SearchItem(I18n.t("settings.section.mio"), I18n.t("search.nav.settings"), PmclIcons.Speed, GROUP_NAV, listOf("mio", I18n.t("cmd.kw.settings"))) {
                vm.requestSecondaryNav("settings", "mio")
            })
            add(SearchItem(I18n.t("settings.section.feedback"), I18n.t("search.nav.settings"), PmclIcons.Qr, GROUP_NAV, listOf("feedback", "issue", "qr", I18n.t("cmd.kw.feedback"))) {
                vm.requestSecondaryNav("settings", "feedback")
            })
            add(SearchItem(I18n.t("stats.section.performance"), I18n.t("search.nav.statistics"), PmclIcons.Speed, GROUP_NAV, listOf("cpu", "perf", I18n.t("cmd.kw.stats"))) {
                vm.requestSecondaryNav("statistics", "performance")
            })
            add(SearchItem(I18n.t("mp.section.room"), I18n.t("search.nav.multiplayer"), PmclIcons.Multiplayer, GROUP_NAV, listOf("mp", I18n.t("cmd.kw.multiplayer"), "room")) {
                vm.requestSecondaryNav("multiplayer", "room")
            })
            add(SearchItem(I18n.t("mp.section.settings"), I18n.t("search.nav.multiplayer"), PmclIcons.Settings, GROUP_NAV, listOf("mp", I18n.t("cmd.kw.multiplayer"), "connectx", "easytier")) {
                vm.requestSecondaryNav("multiplayer", "settings")
            })
            add(SearchItem(I18n.t("mp.section.help"), I18n.t("search.nav.multiplayer"), PmclIcons.News, GROUP_NAV, listOf("mp", I18n.t("cmd.kw.multiplayer"), "help")) {
                vm.requestSecondaryNav("multiplayer", "help")
            })
            add(SearchItem(I18n.t("accounts.section.list"), I18n.t("search.nav.accounts"), PmclIcons.Accounts, GROUP_NAV, listOf("account", I18n.t("cmd.kw.account"))) {
                vm.requestSecondaryNav("accounts", "list")
            })
            add(SearchItem(I18n.t("accounts.section.skin"), I18n.t("search.nav.accounts"), PmclIcons.Palette, GROUP_NAV, listOf("skin", I18n.t("cmd.kw.account"))) {
                vm.requestSecondaryNav("accounts", "skin")
            })
            add(SearchItem(I18n.t("accounts.section.microsoft"), I18n.t("search.nav.accounts"), PmclIcons.Browser, GROUP_NAV, listOf("microsoft", I18n.t("cmd.kw.microsoft"), I18n.t("cmd.kw.login"))) {
                vm.requestSecondaryNav("accounts", "microsoft")
            })
            add(SearchItem(I18n.t("accounts.section.offline"), I18n.t("search.nav.accounts"), PmclIcons.Friends, GROUP_NAV, listOf("offline", I18n.t("cmd.kw.login"))) {
                vm.requestSecondaryNav("accounts", "offline")
            })
            add(SearchItem(I18n.t("accounts.section.github"), I18n.t("search.nav.accounts"), PmclIcons.Key, GROUP_NAV, listOf("github", I18n.t("cmd.kw.login"))) {
                vm.requestSecondaryNav("accounts", "github")
            })
            add(SearchItem(I18n.t("accounts.section.yggdrasil"), I18n.t("search.nav.accounts"), PmclIcons.Shield, GROUP_NAV, listOf("yggdrasil", "littleskin", I18n.t("cmd.kw.login"))) {
                vm.requestSecondaryNav("accounts", "yggdrasil")
            })
            add(SearchItem(I18n.t("nav.worlds"), I18n.t("search.hub.worlds"), PmclIcons.Globe, GROUP_NAV, listOf("world", I18n.t("cmd.kw.world"), I18n.t("cmd.kw.save"))) {
                vm.requestSecondaryNav("saves", "worlds")
            })
            add(SearchItem(I18n.t("nav.screenshots"), I18n.t("search.hub.screenshots"), PmclIcons.Image, GROUP_NAV, listOf("screenshot", I18n.t("cmd.kw.screenshot"))) {
                vm.requestSecondaryNav("saves", "screenshots")
            })
            add(SearchItem(I18n.t("plugins.section.installed"), I18n.t("search.nav.plugins"), PmclIcons.Plugins, GROUP_NAV, listOf("plugin", I18n.t("cmd.kw.plugin"))) {
                vm.requestSecondaryNav("plugins", "installed")
            })
            add(SearchItem(I18n.t("plugins.section.actions"), I18n.t("search.nav.plugins"), PmclIcons.Launch, GROUP_NAV, listOf("plugin", I18n.t("cmd.kw.plugin"), "action")) {
                vm.requestSecondaryNav("plugins", "actions")
            })
            add(SearchItem(I18n.t("plugins.section.install"), I18n.t("search.nav.plugins"), PmclIcons.Plus, GROUP_NAV, listOf("plugin", I18n.t("cmd.kw.plugin"), I18n.t("cmd.kw.install"))) {
                vm.requestSecondaryNav("plugins", "install")
            })
            add(SearchItem(I18n.t("music.section.player"), I18n.t("search.nav.music"), PmclIcons.Music, GROUP_NAV, listOf("music", "audio", "player")) {
                vm.requestSecondaryNav("music", "player")
            })
            add(SearchItem(I18n.t("music.playlist"), I18n.t("search.nav.music"), PmclIcons.Playlist, GROUP_NAV, listOf("music", "audio", "playlist")) {
                vm.requestSecondaryNav("music", "playlist")
            })
            add(SearchItem(I18n.t("music.favorites"), I18n.t("search.nav.music"), PmclIcons.Star, GROUP_NAV, listOf("music", "audio", "favorite", "star")) {
                vm.requestSecondaryNav("music", "favorites")
            })
            add(SearchItem(I18n.t("music.history"), I18n.t("search.nav.music"), PmclIcons.History, GROUP_NAV, listOf("music", "audio", "history")) {
                vm.requestSecondaryNav("music", "history")
            })
            // ===== 本地已安装版本（可启动） =====
            localInfos.forEach { info ->
                val vid = info.getId()
                add(SearchItem(
                    title = vid,
                    subtitle = if (info.isLaunchable()) I18n.t("search.version.installed")
                    else I18n.t("search.version.not_installed"),
                    icon = PmclIcons.Wrench,
                    group = GROUP_VERSION,
                    keywords = listOf("version", I18n.t("cmd.kw.version"), I18n.t("cmd.kw.launch"), "launch"),
                    onSelect = {
                        vm.selectVersion(vid)
                        vm.requestNavigation("launch")
                    }
                ))
            }

            // ===== 已安装模组 =====
            mods.forEach { mod ->
                val name = mod.getName() ?: mod.getModId() ?: mod.getJarFile() ?: ""
                if (name.isEmpty()) return@forEach
                add(SearchItem(
                    title = name,
                    subtitle = buildString {
                        mod.getLoader()?.let { append(it).append(" ") }
                        mod.getVersion()?.let { append("v").append(it) }
                        if (mod.isDisabled()) append(" · " + I18n.t("search.mod.disabled"))
                    },
                    icon = PmclIcons.Plugins,
                    group = GROUP_MOD,
                    keywords = listOf("mod", I18n.t("cmd.kw.mod"), mod.getModId() ?: "", name),
                    onSelect = {
                        vm.requestSecondaryNav("content", "mods")
                    }
                ))
            }

            // ===== 独立实例（可直接启动） =====
            instances.forEach { inst ->
                val instName = inst.getName() ?: ""
                if (instName.isEmpty()) return@forEach
                add(SearchItem(
                    title = instName,
                    subtitle = buildString {
                        append(inst.getBaseVersionId() ?: "")
                        inst.getLoader()?.let { if (it.isNotEmpty()) append(" · $it") }
                    },
                    icon = PmclIcons.Instances,
                    group = GROUP_INSTANCE,
                    keywords = listOf("instance", I18n.t("cmd.kw.instance"), instName, inst.getBaseVersionId() ?: ""),
                    onSelect = {
                        vm.requestNavigation("instances")
                        if (inst.isLaunchable()) vm.launchInstance(inst.getInstanceId())
                    }
                ))
            }
        }
    }
}

private fun describeRoute(route: String): String = when (route) {
    "launch" -> I18n.t("search.nav.launch")
    "news" -> I18n.t("search.nav.news")
    "tips" -> I18n.t("nav.tips")
    "multiplayer" -> I18n.t("search.nav.multiplayer")
    "servers" -> I18n.t("search.hub.servers")
    "friends" -> I18n.t("search.nav.friends")
    "download" -> I18n.t("search.nav.download")
    "content" -> I18n.t("search.nav.content")
    "saves" -> I18n.t("search.nav.saves")
    "statistics" -> I18n.t("search.nav.statistics")
    "accounts" -> I18n.t("search.nav.accounts")
    "settings" -> I18n.t("search.nav.settings")
    "terminal" -> I18n.t("search.nav.terminal")
    "plugins" -> I18n.t("search.nav.plugins")
    "instances" -> I18n.t("search.nav.instances")
    "music" -> I18n.t("search.nav.music")
    else -> ""
}

private fun keywordsForRoute(route: String, label: String): List<String> = when (route) {
    "launch" -> listOf(I18n.t("cmd.kw.launch"), "launcher", "play", I18n.t("cmd.kw.game"))
    "news" -> listOf(I18n.t("cmd.kw.news"), I18n.t("cmd.kw.info"), "news")
    "tips" -> listOf(I18n.t("nav.tips"), "tips", "help", "manual")
    "multiplayer" -> listOf(I18n.t("cmd.kw.multiplayer"), I18n.t("cmd.kw.server"), "multiplayer", "server")
    "servers" -> listOf(I18n.t("cmd.kw.server"), "server", "servers")
    "friends" -> listOf(I18n.t("cmd.kw.friend"), I18n.t("cmd.kw.chat"), I18n.t("cmd.kw.mail"), "friend", "chat", "mail", "email", I18n.t("cmd.kw.contact"), "contact", "QR", I18n.t("cmd.kw.qrcode"))
    "download" -> listOf(I18n.t("cmd.kw.download"), "download", I18n.t("cmd.kw.install"))
    "content" -> listOf(I18n.t("cmd.kw.content"), "content", I18n.t("cmd.kw.resource"))
    "saves" -> listOf(I18n.t("cmd.kw.save"), "saves", "save")
    "statistics" -> listOf(I18n.t("cmd.kw.statistics"), "statistics", "stats")
    "accounts" -> listOf(I18n.t("cmd.kw.account"), "account", I18n.t("cmd.kw.login"), I18n.t("cmd.kw.microsoft"))
    "settings" -> listOf(I18n.t("cmd.kw.settings"), "settings", I18n.t("cmd.kw.preferences"), I18n.t("cmd.kw.config"))
    "terminal" -> listOf(I18n.t("cmd.kw.terminal"), "terminal", I18n.t("cmd.kw.console"), "console")
    "plugins" -> listOf(I18n.t("cmd.kw.plugin"), "plugin", I18n.t("cmd.kw.extension"))
    "instances" -> listOf(I18n.t("cmd.kw.instance"), "instance", I18n.t("cmd.kw.standalone"), "prism", "multimc")
    "music" -> listOf("music", "audio", "playlist", "bilibili")
    else -> listOf(label)
}

/**
 * 模糊匹配评分：返回 0 表示不匹配，分数越高匹配度越好。
 *
 * - 精确匹配得分最高
 * - 前缀匹配次之
 * - 包含匹配再次之
 * - 多关键词命中累加
 */
private fun matchScore(query: String, item: SearchItem): Int {
    if (query.isEmpty()) return 0
    val q = query.lowercase().trim()
    if (q.isEmpty()) return 0

    val title = item.title.lowercase()
    val subtitle = item.subtitle.lowercase()
    val keywords = item.keywords.joinToString(" ").lowercase()

    var score = 0

    // 精确匹配
    if (title == q) score += 100
    if (subtitle == q) score += 50
    if (item.keywords.any { it.lowercase() == q }) score += 60

    // 前缀匹配
    if (title.startsWith(q)) score += 40
    if (subtitle.startsWith(q)) score += 20
    if (item.keywords.any { it.lowercase().startsWith(q) }) score += 25

    // 包含匹配
    if (title.contains(q)) score += 15
    if (subtitle.contains(q)) score += 8
    if (keywords.contains(q)) score += 10

    // 拼音首字母简写匹配（如 "sz" 匹配 "设置"）
    // 简单实现：对中文标题取拼音首字母（如果 query 全是字母且长度<=4）
    if (q.length in 1..4 && q.all { it.isLetter() } && title.any { it.code > 127 }) {
        val pinyinAbbr = title.mapNotNull { c ->
            if (c.code > 127) pinyinFirstLetter(c) else c.lowercaseChar().toString()
        }.joinToString("")
        if (pinyinAbbr.startsWith(q)) score += 35
        else if (pinyinAbbr.contains(q)) score += 12
    }

    return score
}

/** 简单的中文拼音首字母映射（仅覆盖常用字，无法覆盖的返回原字符） */
private fun pinyinFirstLetter(c: Char): String {
    // 常见启动器相关汉字的拼音首字母映射
    val map = mapOf(
        '启' to "q", '动' to "d", '新' to "x", '闻' to "w", '联' to "l", '机' to "j",
        '服' to "f", '务' to "w", '器' to "q", '下' to "x", '载' to "z", '安' to "a",
        '装' to "z", '内' to "n", '容' to "r", '资' to "z", '源' to "y", '存' to "c",
        '档' to "d", '统' to "t", '计' to "j", '账' to "z", '号' to "h", '登' to "d",
        '录' to "l", '微' to "w", '软' to "r", '设' to "s", '置' to "z", '偏' to "p",
        '好' to "h", '配' to "p", '终' to "z", '端' to "d", '命' to "m", '令' to "l",
        '行' to "h", '插' to "c", '件' to "j", '扩' to "k", '展' to "z", '模' to "m",
        '组' to "z", '整' to "z", '合' to "h", '包' to "b", '光' to "g", '影' to "y",
        '着' to "z", '色' to "s", '材' to "c", '质' to "z", '数' to "s", '据' to "j",
        '编' to "b", '辑' to "j", '世' to "s", '界' to "j", '截' to "j", '图' to "t",
        '扫' to "s", '描' to "m", '刷' to "s", '新' to "x", '主' to "z", '题' to "t",
        '暗' to "a", '黑' to "h", '切' to "q", '换' to "h", '开' to "k", '始' to "s"
    )
    return map[c] ?: c.toString().lowercase()
}

/**
 * 对搜索项进行过滤 + 评分排序，并按分组组织。
 */
private fun filterAndGroup(query: String, items: List<SearchItem>): List<SearchResultGroup> {
    if (query.isBlank()) return emptyList()
    val q = query.lowercase().trim()

    val scored = items.mapNotNull { item ->
        val score = matchScore(q, item)
        if (score > 0) item to score else null
    }.sortedByDescending { it.second }

    if (scored.isEmpty()) return emptyList()

    // 按分组聚合，保持分组顺序：操作 > 导航 > 版本 > 模组 > 实例
    val groupOrder = listOf(GROUP_ACTION, GROUP_NAV, GROUP_VERSION, GROUP_MOD, GROUP_INSTANCE)
    val groupLabels = mapOf(
        GROUP_ACTION to I18n.t("search.group.action"),
        GROUP_NAV to I18n.t("search.group.navigation"),
        GROUP_VERSION to I18n.t("search.group.version"),
        GROUP_MOD to I18n.t("search.group.mod"),
        GROUP_INSTANCE to I18n.t("search.group.instance")
    )

    return groupOrder.mapNotNull { groupKey ->
        val groupItems = scored.filter { it.first.group == groupKey }.map { it.first }
        if (groupItems.isEmpty()) null
        else SearchResultGroup(groupLabels[groupKey] ?: groupKey, groupItems)
    }
}

/**
 * 标题栏内嵌搜索框。
 *
 * 使用 BasicTextField 手写，完全控制高度和文字显示。
 * compact 模式：无边框填充样式，与窗口标题栏融合。
 * 聚焦时背景色平滑过渡动画。
 *
 * 支持搜索：快捷操作 / 页面导航 / 已安装版本 / 已安装模组
 *
 * @param modifier 布局修饰符
 * @param vm ViewModel，用于构建搜索索引
 * @param focusRequester 外部传入的 FocusRequester，用于 Ctrl+K 快捷键聚焦
 * @param compact 紧凑模式：与窗口标题栏融合
 */
@Composable
fun TopBarSearchField(
    modifier: Modifier = Modifier,
    vm: LauncherViewModel,
    focusRequester: FocusRequester,
    compact: Boolean = false,
    pill: Boolean = false,
) {
    val allItems = buildSearchIndex(vm)
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var selectedIndex by remember { mutableStateOf(0) }
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()

    // 过滤 + 分组 + 评分排序
    val groups = remember(query, allItems) { filterAndGroup(query, allItems) }
    // 扁平化结果列表，用于键盘导航
    val flatItems = remember(groups) { groups.flatMap { it.items } }

    // 查询变化时重置选中项并更新展开状态
    LaunchedEffect(query) {
        selectedIndex = 0
        expanded = query.isNotBlank() && flatItems.isNotEmpty()
    }

    // 聚焦时背景色动画过渡
    val bgTarget = if (pill) {
        if (isFocused) Color.White else Color(0xFFF3F5F8)
    } else if (compact) {
        if (isFocused) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
    } else {
        if (isFocused) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        else MaterialTheme.colorScheme.surface
    }
    val bgColor by animateColorAsState(
        targetValue = bgTarget,
        animationSpec = tween(200),
        label = "searchBg"
    )

    val iconColor = if (isFocused) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
    val iconColorAnim by animateColorAsState(
        targetValue = iconColor,
        animationSpec = tween(200),
        label = "searchIcon"
    )

    val height = if (pill) 34.dp else if (compact) 30.dp else 44.dp
    val cornerRadius = if (pill) 17.dp else if (compact) 8.dp else 12.dp
    val iconSize = if (pill) 16.dp else if (compact) 14.dp else 18.dp
    val fontSize = if (pill) MaterialTheme.typography.bodySmall else if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium
    val textColor = if (compact) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface

    Box(modifier) {
        // 搜索框容器
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(cornerRadius))
                .background(bgColor),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 搜索图标
            Icon(
                Icons.Filled.Search,
                null,
                tint = iconColorAnim,
                modifier = Modifier.padding(start = 10.dp).size(iconSize)
            )
            // 输入区域
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        I18n.t("search.placeholder"),
                        style = fontSize,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = fontSize.copy(color = textColor),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions.Default,
                    interactionSource = interactionSource,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                            when (event.key) {
                                Key.Enter -> {
                                    if (flatItems.isNotEmpty()) {
                                        val item = flatItems[selectedIndex.coerceIn(0, flatItems.lastIndex)]
                                        item.onSelect()
                                        query = ""
                                        expanded = false
                                    }
                                    true
                                }
                                Key.DirectionDown -> {
                                    if (flatItems.isNotEmpty() && selectedIndex < flatItems.lastIndex) {
                                        selectedIndex++
                                    }
                                    true
                                }
                                Key.DirectionUp -> {
                                    if (selectedIndex > 0) selectedIndex--
                                    true
                                }
                                Key.Escape -> {
                                    if (query.isNotEmpty()) {
                                        query = ""
                                        expanded = false
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                )
            }
            // 清除按钮
            if (query.isNotEmpty()) {
                Icon(
                    Icons.Filled.Clear,
                    I18n.t("common.close"),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(if (compact) 14.dp else 18.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { query = ""; expanded = false }
                        .padding(2.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
        }

        // 下拉搜索结果（分组显示）；宽度与搜索框对齐，避免结果列表过窄
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 280.dp, max = 420.dp)
        ) {
            SearchResultsContent(groups, flatItems, selectedIndex, query) {
                query = ""; expanded = false
            }
        }
    }
}

/**
 * 搜索结果下拉列表内容（分组显示 + 高亮匹配文本）。
 */
@Composable
private fun SearchResultsContent(
    groups: List<SearchResultGroup>,
    flatItems: List<SearchItem>,
    selectedIndex: Int,
    query: String,
    onClear: () -> Unit
) {
    if (flatItems.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(I18n.t("search.no_results"), color = MaterialTheme.colorScheme.outline)
        }
    } else {
        Text(
            I18n.t("search.results_count", flatItems.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )
        HorizontalDivider()
        Column(modifier = Modifier.heightIn(max = 400.dp).pmclVerticalScroll(rememberScrollState())) {
            var globalIndex = 0
            groups.forEach { group ->
                // 分组标题
                Text(
                    group.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
                group.items.forEach { item ->
                    val isCurrentSelected = globalIndex == selectedIndex
                    SearchItemRow(item, isCurrentSelected, query) {
                        item.onSelect()
                        onClear()
                    }
                    globalIndex++
                }
            }
        }
    }
}

/**
 * 单个搜索项行，支持高亮匹配文本。
 */
@Composable
private fun SearchItemRow(
    item: SearchItem,
    isSelected: Boolean,
    query: String,
    onClick: () -> Unit
) {
    Surface(
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                else Color.Transparent,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                item.icon,
                null,
                modifier = Modifier.size(20.dp),
                tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                       else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = highlightMatch(item.title, query, isSelected),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.subtitle.isNotEmpty()) {
                    Text(
                        item.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * 构建带高亮的 AnnotatedString：匹配的子串用 primary 色加粗显示。
 */
@Composable
private fun highlightMatch(text: String, query: String, isSelected: Boolean): androidx.compose.ui.text.AnnotatedString {
    if (query.isBlank()) {
        return buildAnnotatedString { append(text) }
    }
    val q = query.lowercase().trim()
    val textLower = text.lowercase()
    val matchColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                     else MaterialTheme.colorScheme.primary
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val remaining = textLower.substring(i)
            val idx = remaining.indexOf(q)
            if (idx < 0) {
                append(text.substring(i))
                break
            }
            // 普通文本段
            if (idx > 0) append(text.substring(i, i + idx))
            // 高亮匹配段
            withStyle(SpanStyle(color = matchColor, fontWeight = FontWeight.Bold)) {
                append(text.substring(i + idx, i + idx + q.length))
            }
            i += idx + q.length
        }
    }
}
