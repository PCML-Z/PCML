package com.pmcl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.pmcl.ui.navigation.pmclWindowIcon
import com.pmcl.ui.page.MusicOverlayWindow
import com.pmcl.ui.page.PerfHudWindow
import com.pmcl.ui.page.TopBarSearchField
import com.pmcl.ui.theme.LauncherTheme
import com.pmcl.ui.theme.MaterialField
import com.pmcl.ui.theme.LocalThemeState
import com.pmcl.ui.theme.ThemeState
import com.pmcl.ui.page.CompanionHost
import com.pmcl.ui.page.LocalCompanionHost
import com.pmcl.ui.theme.WindowBackdrop
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.closeAnnouncementWindow
import com.pmcl.ui.viewmodel.playNextMusic
import com.pmcl.ui.viewmodel.playPreviousMusic
import com.pmcl.ui.viewmodel.stopMusic
import com.pmcl.ui.viewmodel.toggleMusicPlayPause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Frame
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.RoundRectangle2D
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.Paths

/**
 * 预加载协程异常处理机制相关类（top-level val 在 main() 前的 MainKt.<clinit> 执行）。
 *
 * 这些类由 kotlinx.coroutines 惰性加载——只有第一次协程异常发生时才会从 classpath 读取。
 * 如果运行期间 fat jar 被 gradle 重新构建覆盖（开着启动器执行 ./gradlew :ui:fatJar），
 * 此时再加载会失败，表现为：
 *   "Could not initialize class kotlinx.coroutines.internal.CoroutineExceptionHandlerImplKt"
 *   "Fatal exception in coroutines machinery ..." 弹窗风暴（Recomposer 崩溃，UI 全挂）。
 * 启动时趁 jar 完好提前加载，可保证协程异常处理路径始终可用。
 */
private val coroutinesErrorMachineryPreloaded: Boolean = run {
    listOf(
        "kotlinx.coroutines.internal.CoroutineExceptionHandlerImplKt",
        "kotlinx.coroutines.CoroutineExceptionHandlerKt",
        "kotlinx.coroutines.internal.StackTraceRecoveryKt",
        "kotlinx.coroutines.CompletionHandlerException",
        // 统计页用到的嵌套类：启动时趁 jar 完好预加载，避免运行中覆盖 fat jar 后进统计页炸 NoClassDefFoundError
        "com.pmcl.core.stats.PlayTimeTracker",
        "com.pmcl.core.stats.PlayTimeTracker\$OverallStat",
        "com.pmcl.core.stats.PlayTimeTracker\$DailyStat",
        "com.pmcl.core.stats.PlayTimeTracker\$HeatmapStat",
        "com.pmcl.core.stats.PlayTimeTracker\$WeekdayStat",
        "com.pmcl.core.stats.PlayTimeTracker\$RecordsStat",
        "com.pmcl.core.stats.PlayTimeTracker\$VersionStat",
        "com.pmcl.core.stats.PlayTimeTracker\$BreakdownStat",
        "com.pmcl.core.stats.PlayTimeTracker\$Session",
        // 系统信息 / 实时性能卡依赖 oshi；嵌套类 OSVersionInfo 最容易在 jar 被覆盖后炸
        "oshi.SystemInfo",
        "oshi.software.os.OperatingSystem",
        "oshi.software.os.OperatingSystem\$OSVersionInfo",
        "oshi.software.os.OperatingSystem\$ProcessFiltering",
        "oshi.software.os.OperatingSystem\$ProcessSorting",
        "oshi.software.common.AbstractOperatingSystem",
        "oshi.hardware.HardwareAbstractionLayer",
        "oshi.hardware.CentralProcessor",
        "oshi.hardware.CentralProcessor\$ProcessorIdentifier",
        "oshi.hardware.GlobalMemory",
        "oshi.hardware.GraphicsCard",
        "oshi.hardware.NetworkIF",
        "oshi.software.os.OSFileStore",
        "com.pmcl.core.runtime.RuntimeManager",
    ).forEach { name ->
        try {
            Class.forName(name)
        } catch (e: Throwable) {
            System.err.println("[Main] 预加载 $name 失败: $e")
        }
    }
    // 平台实现类 + 一次真实初始化，把 Mac/Win/Linux OperatingSystem 与 OSVersionInfo 全部钉进 Metaspace
    try {
        when {
            System.getProperty("os.name", "").lowercase().contains("mac") ->
                Class.forName("oshi.software.os.mac.MacOperatingSystem")
            System.getProperty("os.name", "").lowercase().contains("win") ->
                Class.forName("oshi.software.os.windows.WindowsOperatingSystem")
            else ->
                Class.forName("oshi.software.os.linux.LinuxOperatingSystem")
        }
        com.pmcl.core.runtime.RuntimeManager().getOsName()
    } catch (e: Throwable) {
        System.err.println("[Main] oshi/RuntimeManager 预热失败: $e")
    }
    true
}

/**
 * 桌面端入口。
 *
 * 运行方式：./gradlew :ui:run
 */
fun main() = application {
    // 启动器自身日志收集：tee stdout/stderr 到内存环形缓冲，
    // 供日志页「复制启动器日志」使用（异常堆栈/插件错误/Prism 诊断等）。
    // 越早安装捕获越完整；输出仍原样透传控制台。
    com.pmcl.core.util.LauncherLogCollector.install()

    // JavaFX / HMCL 嵌入（必须在 JavaFX toolkit 初始化前设置）：
    // - javafx.macosx.embed=true：Glass 以嵌入模式运行（JFXPanel 进 Compose SwingPanel）
    // - prism.order=es2：强制 OpenGL ES2 硬件加速管线（默认在 JFXPanel 嵌入场景可能回退到 sw 软件渲染）
    // - prism.native=true：优先使用 native GL 实现
    // - prism.verbose=true：启动时输出实际渲染管线到 stderr，便于诊断
    // - javafx.animation.fullspeed=false：保持 vsync 同步，避免撕裂但保证流畅
    System.setProperty("javafx.macosx.embed", "true")
    System.setProperty("prism.order", "es2")
    System.setProperty("prism.native", "true")
    System.setProperty("prism.verbose", "true")
    System.setProperty("prism.vsync", "true")

    // 注册 Web 页面工厂：外部运行时插件（embed=web）的地址用系统浏览器打开。
    // 必须早于插件系统启用任何 embed 插件。
    remember { com.pmcl.ui.page.registerEmbeddedWebViewFactory(); Unit }

    // 注册 JavaFX 页面工厂：标准 JVM 插件经 PluginContext.registerJavaFxPage
    // 把自己的 JavaFX UI 嵌入主窗口（HmclEmbedder 能力的通用化）。
    // 必须早于插件系统启用任何插件。
    remember { com.pmcl.ui.page.registerJavaFxPageFactory(); Unit }

    // 注册 DockHost 页面工厂：外部运行时插件（embed=window）据此把声明应用的真实窗口
    // 停靠进 PMCL 主窗口成为普通页面（占位区 + 浮动真实窗口）。
    // 必须早于插件系统启用任何 embed=window 插件。
    remember { com.pmcl.ui.page.registerDockHostFactory(); Unit }

    // 启动时仅轻量读取窗口/主题偏好（不构造完整 Preferences，避免与 LauncherCore 重复加载）
    // 支持 -Dpmcl.workdir 覆盖工作目录（绕过 macOS TCC com.apple.provenance 限制）
    val pmclDir = System.getProperty("pmcl.workdir")
        ?.takeIf { it.isNotEmpty() }
        ?.let { Paths.get(it) }
        ?: Paths.get(System.getProperty("user.home"), ".pmcl")
    val prefPath = pmclDir.resolve("preferences.json")
    val hadPreferences = remember { Files.exists(prefPath) }
    val borderless = remember { readBorderlessPref(prefPath.toString()) }
    val vm = remember { LauncherViewModel() }
    LaunchedEffect(vm) {
        if (!hadPreferences
            && vm.launcherBgType.value == "none"
            && vm.launcherBgImagePath.value.isBlank()
            && vm.launcherBgVideoPath.value.isBlank()
        ) {
            val defaultImage = withContext(Dispatchers.IO) { installPackagedDefaultBackground(pmclDir) }
            if (defaultImage != null
                && vm.launcherBgType.value == "none"
                && vm.launcherBgImagePath.value.isBlank()
                && vm.launcherBgVideoPath.value.isBlank()
            ) {
                vm.setLauncherBgImagePath(defaultImage)
                vm.setLauncherBgType("image")
            }
        }
    }
    PmclDockIconEffect()
    val sharedThemeState = remember {
        ThemeState(initialDark = vm.preferences.isUseDarkTheme())
    }
    val searchFocusRequester = remember { FocusRequester() }
    val restartForUpdate by vm.restartForUpdate.collectAsState()

    // 安装辅助进程已启动：先释放游戏/联机/文件句柄，再退出，让辅助进程替换并重启当前构建。
    LaunchedEffect(restartForUpdate) {
        if (restartForUpdate) {
            vm.shutdown()
            exitApplication()
        }
    }

    // 应用退出时优雅关闭（进程/联机/偏好落盘）；onDispose 作兜底
    DisposableEffect(Unit) {
        onDispose { vm.shutdown() }
    }

    // 伴随模式 WebSocket 服务宿主
    val companionDataFile = remember { pmclDir.resolve("companion.json") }
    val pairingManager = remember { com.pmcl.ui.companion.PairingManager(companionDataFile) }
    val hostServer = remember { com.pmcl.ui.companion.PmclHostServer(vm, pairingManager) }
    DisposableEffect(Unit) {
        hostServer.start()
        onDispose { hostServer.stop() }
    }

    val windowTitle = remember { pmclWindowTitle() }
    val initialPortrait = vm.preferences.isPortraitModeEnabled() && vm.preferences.isPortraitLayout()
    val state = rememberWindowState(
        width = if (initialPortrait) 480.dp else 1100.dp,
        height = if (initialPortrait) 820.dp else 700.dp,
        position = WindowPosition.Aligned(Alignment.Center)
    )
    var windowHidden by remember { mutableStateOf(false) }
    val windowAction by vm.windowAction.collectAsState()
    LaunchedEffect(windowAction) {
        when (windowAction) {
            com.pmcl.ui.viewmodel.LauncherWindowAction.MINIMIZE -> {
                state.isMinimized = true
                vm.consumeWindowAction()
            }
            com.pmcl.ui.viewmodel.LauncherWindowAction.HIDE -> {
                windowHidden = true
                vm.consumeWindowAction()
            }
            com.pmcl.ui.viewmodel.LauncherWindowAction.SHOW -> {
                windowHidden = false
                state.isMinimized = false
                vm.consumeWindowAction()
            }
            com.pmcl.ui.viewmodel.LauncherWindowAction.EXIT -> {
                vm.consumeWindowAction()
                vm.shutdownLeavingGame()
                exitApplication()
            }
            com.pmcl.ui.viewmodel.LauncherWindowAction.NONE -> {}
        }
    }

    // 视差背景主题开关（响应式，可在设置中实时切换）
    val parallaxBg by vm.parallaxBackground.collectAsState()
    // 自定义背景（图片/视频，优先级高于视差背景）
    val customBgType by vm.launcherBgType.collectAsState()
    val customBgImage by vm.launcherBgImagePath.collectAsState()
    val customBgVideo by vm.launcherBgVideoPath.collectAsState()
    val customBgOn = (customBgType == "image" && customBgImage.isNotBlank()) ||
            (customBgType == "video" && customBgVideo.isNotBlank())
    // 任一背景层激活时内容 Surface 透明
    val bgLayerOn = parallaxBg || customBgOn
    // 玻璃主题开关（响应式，标题栏/侧边栏分层毛玻璃）
    val glassOn by vm.glassTheme.collectAsState()
    val materialOn by vm.materialTheme.collectAsState()
    val liveGlassOn by vm.liveWallpaperGlass.collectAsState()

    Window(
        visible = !windowHidden,
        onCloseRequest = {
            try {
                vm.shutdown()
            } catch (e: Throwable) {
                System.err.println("[PMCL] shutdown 异常（仍将退出）: ${e.message}")
                e.printStackTrace()
            }
            exitApplication()
        },
        title = windowTitle,
        icon = pmclWindowIcon(),
        state = state,
        undecorated = borderless,
        transparent = borderless
    ) {
        val portrait by vm.portraitLayout.collectAsState()
        val portraitEnabled by vm.portraitModeEnabled.collectAsState()
        val portraitState = rememberUpdatedState(portrait)
        val portraitEnabledState = rememberUpdatedState(portraitEnabled)
        // 开关只决定能不能进竖屏。进不进仍看当前窗口高宽，不在这里改尺寸。
        LaunchedEffect(portraitEnabled) {
            if (!portraitEnabled) {
                if (portraitState.value) vm.setPortraitLayout(false)
                return@LaunchedEffect
            }
            if (window.width < 200 || window.height < 200) return@LaunchedEffect
            val tall = windowIsPortrait(window.width, window.height, portraitState.value)
            if (tall != portraitState.value) vm.setPortraitLayout(tall)
        }
        DisposableEffect(Unit) {
            window.minimumSize = java.awt.Dimension(WINDOW_MIN_W, WINDOW_MIN_H)
            val listener = object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent?) {
                    if ((window.extendedState and Frame.ICONIFIED) != 0) return
                    if (window.width < 200 || window.height < 200) return
                    if (!portraitEnabledState.value) {
                        if (portraitState.value) vm.setPortraitLayout(false)
                        return
                    }
                    val tall = windowIsPortrait(window.width, window.height, portraitState.value)
                    if (tall != portraitState.value) vm.setPortraitLayout(tall)
                }
            }
            window.addComponentListener(listener)
            onDispose { window.removeComponentListener(listener) }
        }
        // 全局拖放：监听 .jar 文件拖入主窗口 → 触发 mod 拖放安装
        DisposableEffect(Unit) {
            val frame = window
            // DropTarget 构造时自动注册到 frame，保存引用以便 onDispose 时解除
            val dt = java.awt.dnd.DropTarget(frame, java.awt.dnd.DnDConstants.ACTION_COPY,
                object : java.awt.dnd.DropTargetAdapter() {
                    override fun drop(dtde: java.awt.dnd.DropTargetDropEvent) {
                        try {
                            dtde.acceptDrop(java.awt.dnd.DnDConstants.ACTION_COPY)
                            val transfer = dtde.transferable
                            if (!transfer.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor)) {
                                dtde.dropComplete(false)
                                return
                            }
                            @Suppress("UNCHECKED_CAST")
                            val files = transfer.getTransferData(java.awt.datatransfer.DataFlavor.javaFileListFlavor)
                                    as List<java.io.File>
                            val jars = files.map { it.toPath() }
                                .filter { p ->
                                    val name = p.fileName.toString().lowercase()
                                    // 接受 .jar 与禁用形态 .jar.disabled
                                    name.endsWith(".jar") || name.endsWith(".jar.disabled")
                                }
                            dtde.dropComplete(true)
                            if (jars.isNotEmpty()) {
                                vm.dropInstallMod(jars)
                            }
                        } catch (e: Throwable) {
                            System.err.println("[Main] 拖放处理失败: ${e.message}")
                            dtde.dropComplete(false)
                        }
                    }
                }, true)
            onDispose {
                dt.setActive(false)
                // 解除 DropTarget 与 frame 的关联，让窗口恢复默认拖放行为
                frame.dropTarget = null
            }
        }
        // Ctrl+K 全局快捷键 + 系统媒体键（窗口焦点内）
        Box(
            Modifier.fillMaxSize().onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.key == Key.K && (event.isCtrlPressed || event.isMetaPressed) -> {
                        searchFocusRequester.requestFocus()
                        true
                    }
                    event.key == Key.MediaPlayPause ||
                    event.key == Key.MediaPlay ||
                    event.key == Key.MediaPause -> {
                        vm.toggleMusicPlayPause(); true
                    }
                    event.key == Key.MediaNext -> {
                        vm.playNextMusic(); true
                    }
                    event.key == Key.MediaPrevious -> {
                        vm.playPreviousMusic(); true
                    }
                    event.key == Key.MediaStop -> {
                        vm.stopMusic(); true
                    }
                    else -> false
                }
            }
        ) {
            // 最大化状态：提前声明，供 parallaxBg / borderless 两个块共享
            // 最大化时移除圆角裁剪，让内容填满屏幕直角
            var isMaximized by remember { mutableStateOf(false) }

            // 背景层：放在最底层，所有内容悬浮其上
            // 无边框模式下 clip 圆角，避免方形边缘盖住窗口 shape
            // 最大化时不裁剪，让背景填满屏幕直角
            // 优先级：自定义背景（图片/视频）> 视差背景
            val corner = windowCornerRadius(portrait)
            val bgModifier = if (borderless && !isMaximized) Modifier.clip(RoundedCornerShape(corner))
                             else Modifier
            // 壁纸毛玻璃 / 材质霜面 / 自定义背景的具体绘制收在 WindowBackdrop 里，
            // 独立窗口（如公告窗口）复用同一套，观感与主窗口一致。
            WindowBackdrop(
                themeState = sharedThemeState,
                parallax = parallaxBg,
                customType = customBgType,
                customImage = customBgImage,
                customVideo = customBgVideo,
                materialOn = materialOn,
                liveGlassOn = liveGlassOn,
                modifier = bgModifier
            )
            val windowDynamicScheme =
                if (sharedThemeState.dynamicColor || sharedThemeState.customAccentColor != -1) {
                    sharedThemeState.dynamicColorScheme
                } else {
                    null
                }
            LauncherTheme(
                useDarkTheme = sharedThemeState.useDark,
                dynamicColorScheme = windowDynamicScheme,
                uiScale = sharedThemeState.uiScale,
                launcherFont = sharedThemeState.launcherFont,
                themePreset = sharedThemeState.themePreset,
                colorMode = sharedThemeState.colorMode,
                customThemePack = sharedThemeState.customThemePack
            ) {
                CompositionLocalProvider(LocalThemeState provides sharedThemeState) {
            if (borderless) {
                // 无边框模式：transparent=true 让边缘像素 alpha 混合（抗锯齿），
                // 圆角 shape 始终保持，AWT 背景始终保持透明让视差/玻璃效果生效
                val isDragging = remember { mutableStateOf(false) }

                DisposableEffect(Unit) {
                    // M49 修复：透明窗口（transparent=true）在 macOS 上会跟随 contentPane
                    // preferredSize 自动缩小。当 AnimatedVisibility(visible=false)（入场动画期间）
                    // 内容不占空间时，preferredSize 仅剩 NavigationRail 宽度，窗口缩到 ~121px。
                    //
                    // 三重兜底：
                    // 1. minimumSize 阻止 AWT pack 主动缩小
                    // 2. componentResized 监听异常缩小并恢复
                    // 3. Timer 周期检查（componentResized 在透明窗口首次 pack 时可能不触发）
                    val box = windowBox(portraitState.value)
                    val targetW = box.width
                    val targetH = box.height
                    window.minimumSize = java.awt.Dimension(WINDOW_MIN_W, WINDOW_MIN_H)
                    // 首次按当前布局落尺寸。竖屏不能被横屏的 1100×700 兜底盖回去。
                    window.setSize(targetW, targetH)
                    val updateShape = {
                        val maximized = window.extendedState == Frame.MAXIMIZED_BOTH
                        isMaximized = maximized
                        // 仅最大化时使用直角
                        val tall = portraitEnabledState.value &&
                            windowIsPortrait(window.width, window.height, portraitState.value)
                        window.shape = if (maximized) null
                        else roundWindow(window.width, window.height, tall)
                        // AWT 背景始终保持透明，让 Compose 内部透明渲染（视差/玻璃）生效
                        window.background = java.awt.Color(0, 0, 0, 0)
                    }
                    updateShape()
                    val restoreIfTooSmall = {
                        // 仅恢复异常缩小的尺寸，不调用 toFront/setVisible
                        // （会强制主窗口置顶，盖住 AI 窗口/对话框等弹窗）
                        val state = window.extendedState
                        if (state and Frame.ICONIFIED != 0) {
                            window.extendedState = state and Frame.ICONIFIED.inv()
                        }
                        window.minimumSize = java.awt.Dimension(WINDOW_MIN_W, WINDOW_MIN_H)
                        if (window.width < WINDOW_MIN_W || window.height < WINDOW_MIN_H) {
                            val box = windowBox(portraitState.value)
                            val collapsed = window.width < 200 || window.height < 200
                            window.setSize(
                                if (collapsed) box.width else window.width.coerceAtLeast(WINDOW_MIN_W),
                                if (collapsed) box.height else window.height.coerceAtLeast(WINDOW_MIN_H)
                            )
                            updateShape()
                        }
                    }
                    val listener = object : ComponentAdapter() {
                        override fun componentResized(e: ComponentEvent?) {
                            restoreIfTooSmall()
                            updateShape()
                        }
                        override fun componentMoved(e: ComponentEvent?) { updateShape() }
                    }
                    window.addComponentListener(listener)
                    // Timer 兜底：前 3 秒每 100ms 检查（覆盖入场动画期），之后每 1s 检查
                    // 解决 componentResized 在透明窗口首次 pack 时可能不触发的问题
                    val timer = java.util.Timer("PmclWindowSizeGuard", true)
                    var slowTimer: java.util.Timer? = null
                    var tick = 0
                    timer.scheduleAtFixedRate(object : java.util.TimerTask() {
                        override fun run() {
                            javax.swing.SwingUtilities.invokeLater {
                                restoreIfTooSmall()
                            }
                            tick++
                            // 30 次后（约 3 秒）切到低频 1s 检查
                            if (tick == 30) {
                                timer.cancel()
                                val st = java.util.Timer("PmclWindowSizeGuardSlow", true)
                                slowTimer = st
                                st.scheduleAtFixedRate(object : java.util.TimerTask() {
                                    override fun run() {
                                        javax.swing.SwingUtilities.invokeLater {
                                            restoreIfTooSmall()
                                        }
                                    }
                                }, 0, 1000)
                            }
                        }
                    }, 0, 100)
                    onDispose {
                        timer.cancel()
                        slowTimer?.cancel()
                        window.removeComponentListener(listener)
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxSize().then(
                        // 仅最大化时不裁剪，其余状态保持窗口圆角
                        if (isMaximized) Modifier
                        else Modifier.clip(RoundedCornerShape(corner))
                    ),
                    color = if (bgLayerOn || materialOn || liveGlassOn) Color.Transparent else MaterialTheme.colorScheme.surface,
                    tonalElevation = if (bgLayerOn || materialOn || liveGlassOn) 0.dp else 1.dp
                ) {
                    Box(Modifier.fillMaxSize()) {
                    if (materialOn) {
                        MaterialField(Modifier.fillMaxSize(), linesOnly = liveGlassOn)
                    }
                    CompositionLocalProvider(
                        LocalCompanionHost provides CompanionHost(pairingManager, hostServer)
                    ) {
                    App(
                        vm,
                        sharedThemeState,
                        searchFocusRequester,
                        header = { framePortrait ->
                            if (framePortrait) {
                                PortraitWindowChrome(isDragging, ::exitApplication)
                            } else {
                                BorderlessTitleBar(
                                    title = windowTitle,
                                    onClose = ::exitApplication,
                                    isDragging = isDragging,
                                    vm = vm,
                                    searchFocusRequester = searchFocusRequester,
                                    glassOn = glassOn && !materialOn && !liveGlassOn,
                                    materialOn = materialOn || liveGlassOn
                                )
                            }
                        }
                    )
                    }
                    }
                }
            } else {
                // 非无边框模式：OS 标题栏 + 应用内搜索条
                Box(Modifier.fillMaxSize()) {
                if (materialOn) {
                    MaterialField(Modifier.fillMaxSize(), linesOnly = liveGlassOn)
                }
                CompositionLocalProvider(
                    LocalCompanionHost provides CompanionHost(pairingManager, hostServer)
                ) {
                App(
                    vm,
                    sharedThemeState,
                    searchFocusRequester,
                    header = { framePortrait ->
                        if (!framePortrait) {
                            SlimSearchBar(
                                vm = vm,
                                searchFocusRequester = searchFocusRequester,
                                glassOn = glassOn && !materialOn && !liveGlassOn,
                                materialOn = materialOn || liveGlassOn
                            )
                        }
                    }
                )
                }
                }
            }
            // Mod 拖放安装对话框：拖入 .jar 文件后展示
            val dropState by vm.dropInstallState.collectAsState()
            if (dropState != null) {
                com.pmcl.ui.page.ModDropDialog(
                    state = dropState!!,
                    vm = vm,
                    useDark = sharedThemeState.useDark
                )
            }
            com.pmcl.ui.studio.StudioAccountRequiredDialog(vm)
                }
            }
        }
    }

    // 性能 HUD 浮窗（由设置中 showPerfHud 开关控制）
    val showPerfHud by vm.perfHudVisible.collectAsState()
    val perfHudMetrics by vm.perfHudMetrics.collectAsState()
    if (showPerfHud) {
        PerfHudWindow(
            metrics = perfHudMetrics,
            onClose = { vm.setPerfHudVisible(false) }
        )
    }

    val showMusicOverlay by vm.musicOverlayVisible.collectAsState()
    if (showMusicOverlay) {
        MusicOverlayWindow(vm, sharedThemeState, onClose = { vm.setMusicOverlayVisible(false) })
    }

    // 政策公告窗口（单实例）
    val showAnnouncementWindow by vm.announcementWindowVisible.collectAsState()
    if (showAnnouncementWindow) {
        com.pmcl.ui.page.AnnouncementWindow(
            vm = vm,
            themeState = sharedThemeState,
            onClose = { vm.closeAnnouncementWindow() }
        )
    }

    val terminalWindows by vm.terminalWindows.collectAsState()
    terminalWindows.forEach { id ->
        key(id) {
            com.pmcl.ui.page.TerminalWindow(
                vm = vm,
                windowId = id,
                themeState = sharedThemeState,
                onClose = { vm.closeTerminalWindow(id) }
            )
        }
    }

    val account by vm.account.collectAsState()
    val launcherLogWindow by vm.launcherLogWindow.collectAsState()
    if (account?.isPmclDeveloper == true && launcherLogWindow) {
        com.pmcl.ui.page.LauncherLogWindow(onClose = { vm.setLauncherLogWindow(false) })
    }

    val kernelLaunchRequest by vm.kernelLaunchRequest.collectAsState()
    kernelLaunchRequest?.let { request ->
        com.pmcl.ui.page.KernelChoiceWindow(vm, request, sharedThemeState)
    }

    val studioWindows by vm.studioWindows.collectAsState()
    LaunchedEffect(vm.isStudioAvailable, account?.isGenuine) {
        if (!vm.isStudioAvailable || account?.isGenuine != true) vm.closeAllStudioWindows()
    }
    if (vm.isStudioAvailable && account?.isGenuine == true) {
        studioWindows.forEach { id ->
            key(id) {
                com.pmcl.ui.studio.StudioWindow(vm, sharedThemeState, windowId = id, onClose = { vm.closeStudio(id) })
            }
        }
    }
}

/** Copy the bundled release default into the work directory so the normal image path can load it. */
private fun installPackagedDefaultBackground(workDir: Path): String? {
    val target = workDir.resolve("defaults/pmcl-launcher-background.png")
    try {
        Files.createDirectories(target.parent)
        if (!Files.isRegularFile(target)) {
            val source = LauncherViewModel::class.java.getResourceAsStream(
                "/Assets/Default/pmcl-launcher-background.png"
            ) ?: throw IOException("发行默认背景资源不存在")
            source.use { input ->
                val temporary = Files.createTempFile(target.parent, "pmcl-background-", ".tmp")
                try {
                    Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING)
                    try {
                        Files.move(
                            temporary,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                        )
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }
        }
        return target.toAbsolutePath().toString()
    } catch (e: IOException) {
        System.err.println("[PMCL] 发行默认背景初始化失败，继续使用原背景（${e.javaClass.simpleName}）")
    } catch (e: SecurityException) {
        System.err.println("[PMCL] 发行默认背景无权限初始化，继续使用原背景")
    }
    return null
}

/**
 * 轻量读取 borderlessWindow 偏好（M37 修复：改用 Gson 解析 JsonObject，
 * 避免正则在嵌套对象/转义字符串中误匹配）。
 */
private fun readBorderlessPref(path: String): Boolean {
    return try {
        val json = java.nio.file.Files.readString(java.nio.file.Paths.get(path), java.nio.charset.StandardCharsets.UTF_8)
        val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
        if (obj.has("borderlessWindow") && !obj.get("borderlessWindow").isJsonNull) {
            obj.get("borderlessWindow").asBoolean
        } else false
    } catch (_: Throwable) { false }
}

/**
 * 轻量读取 useDarkTheme 偏好。
 */
private fun readDarkThemePref(path: String): Boolean {
    return try {
        val json = java.nio.file.Files.readString(java.nio.file.Paths.get(path), java.nio.charset.StandardCharsets.UTF_8)
        val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
        if (obj.has("useDarkTheme") && !obj.get("useDarkTheme").isJsonNull) {
            obj.get("useDarkTheme").asBoolean
        } else false
    } catch (_: Throwable) { false }
}

internal fun pmclWindowTitle(): String {
    val info = com.pmcl.core.LauncherBuildInfo.load()
    val version = info.binaryVersion()
    val base = if (version.isBlank()) "PMCL" else "PMCL $version"
    return if (info.channel() == "release") base else "$base (非发行版本)"
}

/**
 * 竖屏只留一条可拖拽的窗口按钮。搜索和任务铃在竖屏主界面里。
 */
@Composable
private fun FrameWindowScope.PortraitWindowChrome(
    isDragging: MutableState<Boolean>,
    onClose: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().height(32.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.weight(1f).fillMaxHeight().then(windowDragModifier(isDragging)))
        IconButton(
            onClick = { window.extendedState = Frame.ICONIFIED },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(Icons.Filled.Minimize, contentDescription = "最小化", modifier = Modifier.size(16.dp))
        }
        IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Filled.Close, contentDescription = "关闭", modifier = Modifier.size(16.dp))
        }
    }
}

/** 竖屏贴近参考图的大圆角。横屏维持原来的 14dp。 */
private fun windowCornerRadius(portrait: Boolean) = if (portrait) 22.dp else 14.dp

/**
 * RoundRectangle2D 的后两个参数是角弧直径。窗口尺寸用的是 dp 数值，
 * 直径要取半径的两倍，否则边框只剩一半圆角，看起来像直角。
 */
private fun roundWindow(width: Int, height: Int, portrait: Boolean): RoundRectangle2D.Double {
    val radius = if (portrait) 22.0 else 14.0
    return RoundRectangle2D.Double(
        0.0, 0.0,
        width.toDouble(), height.toDouble(),
        radius * 2.0, radius * 2.0
    )
}

private const val WINDOW_MIN_W = 420
private const val WINDOW_MIN_H = 600

/** 越过正方形再留一点，避免贴着对角线来回拖时两种布局来回跳。 */
private fun windowIsPortrait(width: Int, height: Int, currentlyPortrait: Boolean): Boolean {
    return if (currentlyPortrait) height + 32 > width else height > width + 32
}

private data class WindowBox(val minW: Int, val minH: Int, val width: Int, val height: Int)

private fun windowBox(portrait: Boolean): WindowBox = if (portrait) {
    WindowBox(WINDOW_MIN_W, WINDOW_MIN_H, 480, 820)
} else {
    WindowBox(WINDOW_MIN_W, WINDOW_MIN_H, 1100, 700)
}

/**
 * 无边框窗口自定义标题栏：可拖拽 + 搜索框 + 最小化/最大化/关闭按钮。
 * 玻璃主题开启时分层渲染：底层模糊背景 + 上层透明 Surface 清晰内容。
 */
@Composable
private fun FrameWindowScope.BorderlessTitleBar(
    title: String,
    onClose: () -> Unit,
    isDragging: MutableState<Boolean>,
    vm: LauncherViewModel,
    searchFocusRequester: FocusRequester,
    glassOn: Boolean = false,
    materialOn: Boolean = false
) {
    BorderlessTitleBarContent(
        title = title,
        onMinimize = { window.extendedState = Frame.ICONIFIED },
        onMaximize = {
            window.extendedState =
                if (window.extendedState == Frame.MAXIMIZED_BOTH)
                    Frame.NORMAL
                else
                    Frame.MAXIMIZED_BOTH
        },
        onClose = onClose,
        isDragging = isDragging,
        vm = vm,
        searchFocusRequester = searchFocusRequester,
        glassOn = glassOn,
        materialOn = materialOn,
        dragModifier = windowDragModifier(isDragging)
    )
}

/**
 * 无边框窗口自定义标题栏的内容部分（不依赖窗口作用域）。
 * 主窗口与宣传片离屏采集共用这一份实现，保证宣传片里的标题栏和真实窗口完全一致。
 */
@Composable
internal fun BorderlessTitleBarContent(
    title: String,
    onMinimize: () -> Unit,
    onMaximize: () -> Unit,
    onClose: () -> Unit,
    isDragging: MutableState<Boolean>,
    vm: LauncherViewModel,
    searchFocusRequester: FocusRequester,
    glassOn: Boolean = false,
    materialOn: Boolean = false,
    dragModifier: Modifier = Modifier
) {
    Box(Modifier.fillMaxWidth().height(38.dp)) {
        if (glassOn) {
            val blurRadius = LocalThemeState.current.glassBlur.coerceIn(0, 48).dp
            Box(
                Modifier
                    .matchParentSize()
                    .then(if (blurRadius > 0.dp) Modifier.blur(blurRadius) else Modifier)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
            )
        }
        Surface(
            color = if (glassOn || materialOn) Color.Transparent else MaterialTheme.colorScheme.surface,
            tonalElevation = if (glassOn || materialOn) 0.dp else 2.dp,
            modifier = Modifier.fillMaxSize()
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
            // 标题（可拖拽区域；fillMaxHeight 扩大命中条带）
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .fillMaxHeight()
                    .wrapContentHeight(Alignment.CenterVertically)
                    .then(dragModifier)
            )
            Spacer(Modifier.width(12.dp).fillMaxHeight().then(dragModifier))
            // 搜索框：独立布局，不挂窗口拖拽，避免抢焦点/无法输入
            TopBarSearchField(
                modifier = Modifier.width(280.dp),
                vm = vm,
                focusRequester = searchFocusRequester,
                compact = true
            )
            Spacer(Modifier.weight(1f).fillMaxHeight().then(dragModifier))
            // 最小化
            IconButton(
                onClick = onMinimize,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(Icons.Filled.Minimize, "最小化", modifier = Modifier.size(16.dp))
            }
            // 最大化/还原
            IconButton(
                onClick = onMaximize,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(Icons.Filled.CropSquare, "最大化/还原", modifier = Modifier.size(14.dp))
            }
            // 关闭
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(Icons.Filled.Close, "关闭", modifier = Modifier.size(16.dp))
            }
        }
        }
    }
}

/**
 * 非无边框模式下的搜索条（OS 标题栏下方）。
 * 玻璃主题开启时分层渲染：底层模糊背景 + 上层透明 Surface 清晰内容。
 */
@Composable
private fun SlimSearchBar(
    vm: LauncherViewModel,
    searchFocusRequester: FocusRequester,
    glassOn: Boolean = false,
    materialOn: Boolean = false
) {
    Box(Modifier.fillMaxWidth().height(38.dp)) {
        if (glassOn) {
            val blurRadius = LocalThemeState.current.glassBlur.coerceIn(0, 48).dp
            Box(
                Modifier
                    .matchParentSize()
                    .then(if (blurRadius > 0.dp) Modifier.blur(blurRadius) else Modifier)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
            )
        }
        Surface(
            color = if (glassOn || materialOn) Color.Transparent else MaterialTheme.colorScheme.surface,
            tonalElevation = if (glassOn || materialOn) 0.dp else 2.dp,
            modifier = Modifier.fillMaxSize()
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TopBarSearchField(
                    modifier = Modifier.width(320.dp),
                    vm = vm,
                    focusRequester = searchFocusRequester,
                    compact = true
                )
                Spacer(Modifier.weight(1f))
            }
        }
    }
}
