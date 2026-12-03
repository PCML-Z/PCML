package com.pmcl.ui.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pmcl.plugin.ComposableContent
import com.pmcl.plugin.JavaFxContent
import com.pmcl.plugin.JavaFxPageFactories
import com.pmcl.plugin.JavaFxPageFactory
import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javafx.scene.Parent
import javafx.scene.Scene
import javafx.scene.paint.Color as FxColor
import java.awt.Dimension
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.util.Collections
import java.util.Timer
import java.util.TimerTask
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 通用 JavaFX 嵌入页。
 *
 * 透明窗口里单独放 JFXPanel，NSView 没有不透明的父层可合成，画面是空的。
 * 外层用不透明 JPanel 当锚点，并在 setBounds 里把 JFXPanel 撑满：Compose 不会走 BorderLayout。
 * 不能改写 JFXPanel.paintComponent，像素是它画上去的。
 * 场景必须等面板 displayable 之后再挂。挂早了，嵌入舞台会被标成已显示，之后不再出像素。
 * 不用 javax.swing.Timer：它在 JavaFX 线程上创建时不会触发，场景就一直留在屏幕外。
 */
@Composable
fun JavaFxEmbeddedPage(content: JavaFxContent, modifier: Modifier = Modifier) {
    var error by remember(content) { mutableStateOf<String?>(null) }
    // 页面动画会先组合一次再丢掉。锚点必须跟这次组合走，不能按插件实例拆掉下一次的面板。
    val anchor = remember(content) { SceneAnchor(content) }

    Box(modifier.fillMaxSize()) {
        if (error != null) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    "JavaFX page failed to build",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    error ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            SwingPanel(
                background = Color(0xFFF4EDDD),
                modifier = Modifier.fillMaxSize(),
                factory = {
                    System.setProperty("javafx.macosx.embed", "true")
                    appendEmbedLog("factory anchor")
                    attachScene(content, anchor) { message -> error = message }
                    anchor
                }
            )
        }
    }

    DisposableEffect(anchor) {
        onDispose { releaseAnchor(anchor) }
    }
}

/**
 * 不透明锚点。Compose 只对工厂返回的组件 setBounds，不会给子组件布局。
 */
private class SceneAnchor(val content: JavaFxContent) : javax.swing.JPanel() {
    val jfxPanel: JFXPanel = object : JFXPanel() {
        override fun getPreferredSize(): Dimension = Dimension(1000, 700)
    }

    init {
        layout = null
        isOpaque = true
        isDoubleBuffered = false
        background = java.awt.Color(0xF4, 0xED, 0xDD)
        add(jfxPanel)
        addHierarchyListener { event ->
            if (event.changeFlags and (HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() or HierarchyEvent.SHOWING_CHANGED.toLong()) != 0L) {
                installPending(this)
            }
        }
        addComponentListener(object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent) = installPending(this@SceneAnchor)
            override fun componentResized(e: ComponentEvent) = installPending(this@SceneAnchor)
        })
    }

    override fun getPreferredSize(): Dimension = Dimension(1000, 700)

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        jfxPanel.setBounds(0, 0, width, height)
        installPending(this)
    }

    override fun doLayout() {
        jfxPanel.setBounds(0, 0, width, height)
    }
}

private val sceneCache: MutableMap<JavaFxContent, Scene> =
    Collections.synchronizedMap(WeakHashMap())

private val activeAnchors = ConcurrentHashMap<JavaFxContent, SceneAnchor>()

private val pendingScenes = ConcurrentHashMap<JavaFxContent, Scene>()

private val installed = ConcurrentHashMap.newKeySet<JavaFxContent>()

private val structureLogged = AtomicBoolean(false)

private val attachTimers = ConcurrentHashMap<JavaFxContent, Timer>()

private fun attachScene(content: JavaFxContent, anchor: SceneAnchor, onError: (String) -> Unit) {
    activeAnchors[content] = anchor
    val cached = sceneCache[content]
    if (cached != null) {
        pendingScenes[content] = cached
        installPending(anchor)
        ensureAttachTimer(content)
        return
    }
    Platform.runLater {
        try {
            val root = buildWithPluginClassloader(content)
            val scene = root.scene ?: Scene(root, FxColor.web("#f4eddd"))
            sceneCache[content] = scene
            pendingScenes[content] = scene
            val childCount = (root as? javafx.scene.layout.Pane)?.children?.size ?: -1
            appendEmbedLog(
                "root built scene=${scene.width}x${scene.height} children=$childCount " +
                    "window=${scene.window?.javaClass?.simpleName} showing=${scene.window?.isShowing} " +
                    "anchor=${anchor.width}x${anchor.height} displayable=${anchor.isDisplayable} " +
                    "jfx=${anchor.jfxPanel.isDisplayable}"
            )
            javax.swing.SwingUtilities.invokeLater { installPending(anchor) }
            ensureAttachTimer(content)
        } catch (error: Throwable) {
            error.printStackTrace()
            appendEmbedLog("build failed ${error.javaClass.name}: ${error.message}")
            onError(error.message ?: error.toString())
        }
    }
}

/** java.util.Timer 不依赖 Swing 的事件队列。面板一有尺寸就把场景挂上。 */
private fun ensureAttachTimer(content: JavaFxContent) {
    if (attachTimers.containsKey(content)) return
    val timer = Timer("pmcl-jfx-attach", true)
    timer.scheduleAtFixedRate(object : TimerTask() {
        var ticks = 0
        override fun run() {
            ticks++
            val present = activeAnchors.containsKey(content)
            if (ticks == 1 || !present) {
                appendEmbedLog("timer tick$ticks present=$present installed=${installed.contains(content)}")
            }
            if (!present || installed.contains(content)) {
                cancel()
                return
            }
            val anchor = activeAnchors[content] ?: return
            if (ticks == 1 || ticks % 10 == 0) {
                appendEmbedLog(
                    "tick$ticks displayable=${anchor.isDisplayable} showing=${anchor.isShowing} " +
                        "size=${anchor.width}x${anchor.height} jfx=${anchor.jfxPanel.width}x${anchor.jfxPanel.height}"
                )
            }
            javax.swing.SwingUtilities.invokeLater { installPending(anchor) }
        }
    }, 50L, 200L)
    attachTimers[content] = timer
}

private val skipLogs = java.util.concurrent.atomic.AtomicInteger()

private fun installPending(anchor: SceneAnchor) {
    val content = anchor.content
    val scene = pendingScenes[content] ?: return
    if (installed.contains(content)) return
    if (anchor.isDisplayable && !anchor.jfxPanel.isDisplayable) {
        try {
            anchor.jfxPanel.addNotify()
        } catch (_: Throwable) {
        }
    }
    val ready = anchor.isDisplayable && anchor.width > 1 && anchor.height > 1 && anchor.jfxPanel.isDisplayable
    if (!ready) {
        if (skipLogs.incrementAndGet() <= 8) {
            appendEmbedLog(
                "skip displayable=${anchor.isDisplayable} showing=${anchor.isShowing} " +
                    "size=${anchor.width}x${anchor.height} jfxDisplayable=${anchor.jfxPanel.isDisplayable} " +
                    "jfx=${anchor.jfxPanel.width}x${anchor.jfxPanel.height}"
            )
        }
        return
    }
    if (!installed.add(content)) return
    anchor.jfxPanel.setBounds(0, 0, anchor.width, anchor.height)
    Platform.runLater {
        try {
            val root = scene.root
            root.opacity = 1.0
            root.scaleX = 1.0
            root.scaleY = 1.0
            root.translateX = 0.0
            root.translateY = 0.0
            if (anchor.jfxPanel.scene !== scene) anchor.jfxPanel.scene = scene
            appendEmbedLog(
                "scene set panel=${anchor.jfxPanel.width}x${anchor.jfxPanel.height} " +
                    "scene=${scene.width}x${scene.height} window=${scene.window?.javaClass?.simpleName} " +
                    "showing=${scene.window?.isShowing} fill=${scene.fill}"
            )
            javax.swing.SwingUtilities.invokeLater {
                anchor.jfxPanel.repaint()
                anchor.repaint()
            }
            Platform.runLater { logStructure(scene) }
        } catch (error: Throwable) {
            installed.remove(content)
            appendEmbedLog("scene set failed ${error.javaClass.name}: ${error.message}")
            error.printStackTrace()
        }
    }
}

private fun logStructure(scene: Scene) {
    if (!structureLogged.compareAndSet(false, true)) return
    val root = scene.root ?: return
    try {
        root.applyCss()
        if (root is Parent) root.layout()
    } catch (error: Throwable) {
        appendEmbedLog("layout failed ${error.javaClass.name}: ${error.message}")
    }
    val child = (root as? Parent)?.childrenUnmodifiable?.firstOrNull()
    appendEmbedLog("laid out ${fmt(root)} / ${fmt(child)}")
}

private fun fmt(node: javafx.scene.Node?): String {
    if (node == null) return "none"
    val bounds = node.layoutBounds
    val clip = node.clip?.boundsInParent
    return "${node.javaClass.simpleName} ${bounds.width.toInt()}x${bounds.height.toInt()} " +
        "opacity=${node.opacity} clip=${clip?.width?.toInt()}x${clip?.height?.toInt()}"
}

private fun buildWithPluginClassloader(content: JavaFxContent): Parent {
    Thread.currentThread().contextClassLoader = content.javaClass.classLoader
    return content.createRoot()
}

private fun appendEmbedLog(line: String) {
    try {
        java.nio.file.Files.writeString(
            java.nio.file.Path.of(System.getProperty("user.home"), ".pmcl", "jfx-embed.log"),
            line + "\n",
            java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.APPEND
        )
    } catch (_: Throwable) {
    }
}

/** 只拆这次组合自己的面板。动画里先丢掉的那次不能把正在显示的面板拆掉。 */
private fun releaseAnchor(anchor: SceneAnchor) {
    val content = anchor.content
    if (activeAnchors[content] !== anchor) {
        appendEmbedLog("release ignored stale")
        return
    }
    appendEmbedLog("release live")
    attachTimers.remove(content)?.cancel()
    installed.remove(content)
    pendingScenes.remove(content)
    activeAnchors.remove(content)
    try {
        Platform.runLater {
            try {
                anchor.jfxPanel.scene = null
            } catch (_: Throwable) {
            }
        }
    } catch (_: Throwable) {
        return
    }
    if (javax.swing.SwingUtilities.isEventDispatchThread()) {
        try {
            anchor.jfxPanel.removeNotify()
        } catch (_: Throwable) {
        }
    } else {
        val done = CountDownLatch(1)
        try {
            javax.swing.SwingUtilities.invokeLater {
                try {
                    anchor.jfxPanel.removeNotify()
                } catch (_: Throwable) {
                } finally {
                    done.countDown()
                }
            }
            done.await(3, TimeUnit.SECONDS)
        } catch (_: Throwable) {
        }
    }
}

fun registerJavaFxPageFactory() {
    JavaFxPageFactories.register(
        JavaFxPageFactory { content ->
            ComposableContent { JavaFxEmbeddedPage(content) }
        }
    )
}
