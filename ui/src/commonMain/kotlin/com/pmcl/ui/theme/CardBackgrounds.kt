package com.pmcl.ui.theme

import androidx.compose.material3.CardColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pmcl.core.util.FileUtils
import com.pmcl.ui.util.decodeSampledBitmap
import java.nio.file.Path
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 每张卡片一个槽位。设置页写入 card-blueprint.json，这里热加载。
 */
object CardBackgrounds {
    const val BLUEPRINT_FILE = "card-blueprint.json"
    const val LIVE_FILE = "card-slots.live.json"

    private var generation by mutableStateOf(0)
    private val assignments = LinkedHashMap<String, Assignment>()
    private val images = HashMap<String, ImageBitmap?>()
    private val imageStamp = HashMap<String, Long>()
    private var blueprintStamp = Long.MIN_VALUE

    private var liveRevision by mutableStateOf(0)
    private val live = LinkedHashMap<String, LiveSlot>()
    private var frameW = 0
    private var frameH = 0
    private var liveSignature = ""

    fun resolve(id: String): Assignment? {
        generation
        if (id.isBlank()) return null
        assignments[id]?.let { return it }
        var parent = id
        while (true) {
            val dot = parent.lastIndexOf('.')
            if (dot <= 0) break
            parent = parent.substring(0, dot)
            assignments[parent]?.let { return it }
        }
        return assignments["*"]
    }

    fun report(id: String, label: String, x: Float, y: Float, w: Float, h: Float, visible: Boolean) {
        if (id.isBlank()) return
        val labelText = label.ifBlank { id }
        val xi = x.roundToInt()
        val yi = y.roundToInt()
        val wi = w.roundToInt()
        val hi = h.roundToInt()
        val prev = live[id]
        if (prev != null && prev.label == labelText && prev.x == xi && prev.y == yi && prev.w == wi && prev.h == hi && prev.visible == visible) {
            return
        }
        if (prev == null) liveRevision++
        live[id] = LiveSlot(id, labelText, xi, yi, wi, hi, visible)
    }

    fun listedSlots(): List<CardSlotSpec> {
        generation
        liveRevision
        val out = ArrayList(CATALOG)
        val known = CATALOG.map { it.id }.toSet()
        for (slot in live.values) {
            if (slot.id !in known) out.add(CardSlotSpec(slot.id, slot.label))
        }
        return out
    }

    fun exact(id: String): Assignment? {
        generation
        return assignments[id]
    }

    /** 这张卡片实际用的是哪个槽位的图。自己没设时会回到分类或「全部卡片」。 */
    fun provider(id: String): String? {
        generation
        if (assignments[id]?.image?.isNotBlank() == true) return id
        var parent = id
        while (true) {
            val dot = parent.lastIndexOf('.')
            if (dot <= 0) break
            parent = parent.substring(0, dot)
            if (assignments[parent]?.image?.isNotBlank() == true) return parent
        }
        if (id != "*" && assignments["*"]?.image?.isNotBlank() == true) return "*"
        return null
    }

    fun assign(home: Path, id: String, image: String, opacity: Float, fit: String, scrim: Float, persist: Boolean = true) {
        if (id.isBlank()) return
        val normalizedFit = if (fit == "contain" || fit == "fill") fit else "cover"
        if (image.isBlank()) {
            if (assignments.remove(id) != null) generation++
            if (persist) write(home)
            return
        }
        val prev = assignments[id]
        val next = Assignment(image, opacity.coerceIn(0.05f, 1f), normalizedFit, scrim.coerceIn(0f, 0.85f))
        if (prev != null && prev.image == image) {
            next.bitmap = prev.bitmap
        } else {
            next.bitmap = loadBitmap(image)
            images[image] = next.bitmap
        }
        assignments[id] = next
        generation++
        if (persist) write(home)
    }

    private fun loadBitmap(path: String): ImageBitmap? {
        return try {
            val file = java.nio.file.Path.of(path)
            if (!java.nio.file.Files.isRegularFile(file)) return null
            decodeSampledBitmap(java.nio.file.Files.readAllBytes(file), 1280)
        } catch (_: Throwable) {
            null
        }
    }

    private fun write(home: Path) {
        try {
            java.nio.file.Files.createDirectories(home)
            val file = home.resolve(BLUEPRINT_FILE)
            val root = try {
                if (java.nio.file.Files.isRegularFile(file)) {
                    JsonParser.parseString(java.nio.file.Files.readString(file)).asJsonObject
                } else {
                    JsonObject()
                }
            } catch (_: Throwable) {
                JsonObject()
            }
            root.addProperty("version", 1)
            val node = JsonObject()
            for ((id, item) in assignments) {
                if (item.image.isBlank()) continue
                val one = JsonObject()
                one.addProperty("image", item.image)
                one.addProperty("opacity", item.opacity)
                one.addProperty("fit", item.fit)
                one.addProperty("scrim", item.scrim)
                node.add(id, one)
            }
            root.add("assignments", node)
            FileUtils.atomicWriteString(file, root.toString())
            blueprintStamp = java.nio.file.Files.getLastModifiedTime(file).toMillis()
        } catch (_: Throwable) {
        }
    }

    fun frame(width: Int, height: Int) {
        if (frameW == width && frameH == height) return
        frameW = width
        frameH = height
    }

    fun poll(home: Path) {
        val file = home.resolve(BLUEPRINT_FILE)
        val stamp = try {
            if (!java.nio.file.Files.isRegularFile(file)) -1L else java.nio.file.Files.getLastModifiedTime(file).toMillis()
        } catch (_: Throwable) {
            -1L
        }
        if (stamp == blueprintStamp && stamp >= 0L) return
        blueprintStamp = stamp
        val parsed = if (stamp < 0L) emptyMap() else readAssignments(file)
        assignments.clear()
        assignments.putAll(parsed)
        for (item in assignments.values) {
            val path = item.image
            if (path.isBlank()) {
                item.bitmap = null
                continue
            }
            val imageFile = java.nio.file.Path.of(path)
            val imageModified = try {
                if (!java.nio.file.Files.isRegularFile(imageFile)) 0L
                else java.nio.file.Files.getLastModifiedTime(imageFile).toMillis()
            } catch (_: Throwable) {
                0L
            }
            val key = path
            if (imageStamp[key] == imageModified && images.containsKey(key)) {
                item.bitmap = images[key]
                continue
            }
            val bitmap = try {
                val bytes = java.nio.file.Files.readAllBytes(imageFile)
                decodeSampledBitmap(bytes, 1280)
            } catch (_: Throwable) {
                null
            }
            images[key] = bitmap
            imageStamp[key] = imageModified
            item.bitmap = bitmap
        }
        generation++
    }

    fun flushLive(home: Path) {
        val slots = ArrayList<LiveSlot>()
        slots.addAll(live.values)
        val known = slots.map { it.id }.toSet()
        for (entry in CATALOG) {
            if (entry.id !in known) {
                slots.add(LiveSlot(entry.id, entry.label, 0, 0, 0, 0, false))
            }
        }
        val body = StringBuilder()
        body.append("{\"contentWidth\":").append(frameW)
        body.append(",\"contentHeight\":").append(frameH)
        body.append(",\"slots\":[")
        slots.forEachIndexed { index, slot ->
            if (index > 0) body.append(',')
            val visible = slot.visible && slot.w > 0 && slot.h > 0
            body.append("{\"id\":").append(jsonString(slot.id))
            body.append(",\"label\":").append(jsonString(slot.label))
            body.append(",\"x\":").append(slot.x)
            body.append(",\"y\":").append(slot.y)
            body.append(",\"w\":").append(slot.w)
            body.append(",\"h\":").append(slot.h)
            body.append(",\"visible\":").append(visible)
            body.append('}')
        }
        body.append("]}")
        val text = body.toString()
        if (text == liveSignature) return
        liveSignature = text
        try {
            java.nio.file.Files.createDirectories(home)
            FileUtils.atomicWriteString(home.resolve(LIVE_FILE), text)
        } catch (_: Throwable) {
        }
    }

    private fun readAssignments(file: Path): Map<String, Assignment> {
        return try {
            val root = JsonParser.parseString(java.nio.file.Files.readString(file)).asJsonObject
            val node = root.getAsJsonObject("assignments") ?: return emptyMap()
            val out = LinkedHashMap<String, Assignment>()
            for ((key, value) in node.entrySet()) {
                if (!value.isJsonObject) continue
                out[key] = assignmentFrom(value.asJsonObject)
            }
            out
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun assignmentFrom(obj: JsonObject): Assignment {
        val fit = obj.get("fit")?.takeIf { !it.isJsonNull }?.asString ?: "cover"
        return Assignment(
            image = obj.get("image")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
            opacity = obj.get("opacity")?.takeIf { !it.isJsonNull }?.asFloat ?: 1f,
            fit = if (fit == "contain" || fit == "fill") fit else "cover",
            scrim = obj.get("scrim")?.takeIf { !it.isJsonNull }?.asFloat ?: 0.28f
        )
    }
}

data class CardSlotSpec(val id: String, val label: String)

private data class LiveSlot(
    val id: String,
    val label: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val visible: Boolean
)

class Assignment(
    val image: String,
    val opacity: Float,
    val fit: String,
    val scrim: Float,
    var bitmap: ImageBitmap? = null
)

val CATALOG = listOf(
    CardSlotSpec("*", "全部卡片"),
    CardSlotSpec("launch.account", "启动 · 账户"),
    CardSlotSpec("launch.version", "启动 · 版本"),
    CardSlotSpec("launch.instance", "启动 · 实例"),
    CardSlotSpec("launch.empty", "启动 · 空状态"),
    CardSlotSpec("instance", "实例"),
    CardSlotSpec("market.project", "模组市场"),
    CardSlotSpec("market.row", "市场列表"),
    CardSlotSpec("projection.market", "投影市场"),
    CardSlotSpec("projection.local", "本地投影"),
    CardSlotSpec("news.story", "新闻"),
    CardSlotSpec("music.now_playing", "正在播放"),
    CardSlotSpec("server", "服务器"),
    CardSlotSpec("modpack", "整合包"),
    CardSlotSpec("modpack.progress", "整合包进度"),
    CardSlotSpec("multiplayer.room", "联机房间"),
    CardSlotSpec("download.summary", "下载总览"),
    CardSlotSpec("download.task", "下载任务"),
    CardSlotSpec("plugin", "插件"),
    CardSlotSpec("friend.identity", "好友身份"),
    CardSlotSpec("accounts.current", "当前账号"),
    CardSlotSpec("accounts.row", "账号列表"),
    CardSlotSpec("accounts.skin", "自定义皮肤"),
    CardSlotSpec("accounts.offline", "离线登录"),
    CardSlotSpec("accounts.microsoft", "微软登录"),
    CardSlotSpec("accounts.github", "GitHub 登录"),
    CardSlotSpec("accounts.yggdrasil", "皮肤站登录"),
    CardSlotSpec("accounts.cape", "披风"),
    CardSlotSpec("accounts.upload", "皮肤上传"),
    CardSlotSpec("settings.theme.icons", "主题 · 图标"),
    CardSlotSpec("settings.theme.color", "主题 · 颜色"),
    CardSlotSpec("settings.theme.background", "主题 · 背景"),
    CardSlotSpec("settings.theme.effects", "主题 · 效果"),
    CardSlotSpec("settings.theme.scale", "主题 · 缩放"),
    CardSlotSpec("settings.theme.font", "主题 · 字体")
)

fun cardSlotId(prefix: String, raw: String): String {
    val clean = raw.lowercase()
        .replace(Regex("[^a-z0-9._-]+"), "-")
        .trim('-')
        .take(48)
    return if (clean.isEmpty()) prefix else "$prefix.$clean"
}

fun Modifier.cardSlot(id: String, label: String): Modifier {
    if (id.isBlank()) return this
    return this.then(CardSlotElement(id, label.ifBlank { id }))
}

fun Modifier.cardSlotFrame(): Modifier = this.then(CardFrameElement())

@Composable
fun cardSlotColors(slot: String, base: CardColors = glassCardColors()): CardColors {
    val style = CardBackgrounds.resolve(slot) ?: return base
    if (style.bitmap == null && style.image.isBlank()) return base
    return glassCardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.2f))
}

@Composable
fun cardSlotContainer(slot: String, base: Color): Color {
    val style = CardBackgrounds.resolve(slot) ?: return base
    if (style.bitmap == null && style.image.isBlank()) return base
    return base.copy(alpha = min(base.alpha, 0.2f))
}

private data class CardSlotElement(val id: String, val label: String) : ModifierNodeElement<CardSlotNode>() {
    override fun create() = CardSlotNode(id, label)
    override fun update(node: CardSlotNode) {
        if (node.id != id) {
            CardBackgrounds.report(node.id, node.label, 0f, 0f, 0f, 0f, false)
        }
        node.id = id
        node.label = label
    }
    override fun equals(other: Any?) = other is CardSlotElement && other.id == id && other.label == label
    override fun hashCode() = 31 * id.hashCode() + label.hashCode()
}

private class CardSlotNode(var id: String, var label: String) :
    Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val pos = coordinates.positionInWindow()
        CardBackgrounds.report(id, label, pos.x, pos.y, coordinates.size.width.toFloat(), coordinates.size.height.toFloat(), true)
    }

    override fun onDetach() {
        CardBackgrounds.report(id, label, 0f, 0f, 0f, 0f, false)
    }

    override fun ContentDrawScope.draw() {
        val style = CardBackgrounds.resolve(id)
        val image = style?.bitmap
        if (style != null && image != null) {
            // 先把图铺在卡片自己的范围内，再画内容。不能用 DstOver：
            // 没有单独离屏层的卡片会把图垫到已经画好的窗口下面，看起来就像没设置。
            clipRect {
                drawFitted(image, style.fit, style.opacity.coerceIn(0f, 1f))
                val scrim = style.scrim.coerceIn(0f, 0.85f)
                if (scrim > 0f) drawRect(Color.Black.copy(alpha = scrim))
            }
        }
        drawContent()
    }
}

private data class CardFrameElement(val unused: Int = 0) : ModifierNodeElement<CardFrameNode>() {
    override fun create() = CardFrameNode()
    override fun update(node: CardFrameNode) {}
    override fun equals(other: Any?) = other is CardFrameElement
    override fun hashCode() = 1
}

private class CardFrameNode : Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        CardBackgrounds.frame(coordinates.size.width, coordinates.size.height)
    }
}

private fun DrawScope.drawFitted(image: ImageBitmap, fit: String, alpha: Float) {
    val dstW = size.width
    val dstH = size.height
    if (dstW <= 1f || dstH <= 1f) return
    val srcW = image.width.toFloat().coerceAtLeast(1f)
    val srcH = image.height.toFloat().coerceAtLeast(1f)
    val src = when (fit) {
        "contain" -> {
            val scale = min(dstW / srcW, dstH / srcH)
            val w = srcW * scale
            val h = srcH * scale
            drawImage(
                image,
                dstOffset = IntOffset(((dstW - w) / 2f).roundToInt(), ((dstH - h) / 2f).roundToInt()),
                dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                alpha = alpha
            )
            return
        }
        "fill" -> null
        else -> {
            val scale = max(dstW / srcW, dstH / srcH)
            val cropW = (dstW / scale).coerceAtMost(srcW)
            val cropH = (dstH / scale).coerceAtMost(srcH)
            IntOffset(((srcW - cropW) / 2f).roundToInt(), ((srcH - cropH) / 2f).roundToInt()) to
                IntSize(cropW.roundToInt().coerceAtLeast(1), cropH.roundToInt().coerceAtLeast(1))
        }
    }
    if (src == null) {
        drawImage(
            image,
            dstSize = IntSize(dstW.roundToInt().coerceAtLeast(1), dstH.roundToInt().coerceAtLeast(1)),
            alpha = alpha
        )
    } else {
        drawImage(
            image,
            srcOffset = src.first,
            srcSize = src.second,
            dstSize = IntSize(dstW.roundToInt().coerceAtLeast(1), dstH.roundToInt().coerceAtLeast(1)),
            alpha = alpha
        )
    }
}

private fun jsonString(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            else -> out.append(ch)
        }
    }
    out.append('"')
    return out.toString()
}
