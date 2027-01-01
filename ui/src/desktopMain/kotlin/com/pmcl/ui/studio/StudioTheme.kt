package com.pmcl.ui.studio

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Cursor
import kotlinx.coroutines.delay

import kotlin.math.roundToInt

internal data class StudioPalette(
    val dark: Boolean,
    val window: Color,
    val activity: Color,
    val panel: Color,
    val panelAlt: Color,
    val strip: Color,
    val field: Color,
    val hover: Color,
    val selected: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val accentDeep: Color,
    val onAccent: Color,
    val editor: Color,
    val gutter: Color,
    val error: Color,
    val warn: Color,
    val ok: Color,
    val synKey: Color,
    val synString: Color,
    val synNumber: Color,
    val synConst: Color,
    val synComment: Color,
    val synSection: Color,
    val outline: Color,
)

internal val StudioControlShape = RoundedCornerShape(8.dp)
internal val StudioCardShape = RoundedCornerShape(12.dp)
internal val StudioWindowShape = RoundedCornerShape(20.dp)

/** Fluent 2 semantic accents used by icons, indicators, and status badges. */
internal object Tiles {
    val Blue = Color(0xFF0F6CBD)
    val Navy = Color(0xFF115EA3)
    val Sky = Color(0xFF4F6BED)
    val Teal = Color(0xFF038387)
    val Plum = Color(0xFF8764B8)
    val Slate = Color(0xFF69797E)
    val Graphite = Color(0xFF5A5A5A)
    val Gold = Color(0xFF8A6A00)
    val Purple = Color(0xFF8764B8)

    val Forest = Color(0xFF107C10)
    val Red = Color(0xFFC42B1C)
    val Orange = Color(0xFFCA5010)
}

internal fun studioPalette(dark: Boolean): StudioPalette = if (dark) {
    StudioPalette(
        dark = true,
        window = Color(0xCC202020),
        activity = Color(0xD7252525),
        panel = Color(0xD6292929),
        panelAlt = Color(0xD72D2D2D),
        strip = Color(0xD0242424),
        field = Color(0xE0333333),
        hover = Color(0xE0383838),
        selected = Color(0xC4203B57),
        text = Color(0xFFF3F3F3),
        muted = Color(0xFFB3B3B3),
        accent = Color(0xFF60CDFF),
        accentDeep = Color(0xFF0F6CBD),
        onAccent = Color.White,
        editor = Color(0xE31F1F1F),
        gutter = Color(0xFF707070),
        error = Color(0xFFFF99A4),
        warn = Color(0xFFFCE100),
        ok = Color(0xFF6CCB5F),
        synKey = Color(0xFF75BEFF),
        synString = Color(0xFF9AD29A),
        synNumber = Color(0xFFF2A672),
        synConst = Color(0xFFD29BF2),
        synComment = Color(0xFF8A8A8A),
        synSection = Color(0xFF4FD1D9),
        outline = Color(0xFF454545),
    )
} else {
    StudioPalette(
        dark = false,
        window = Color(0xCCF3F3F3),
        activity = Color(0xD9F7F7F7),
        panel = Color(0xD9FFFFFF),
        panelAlt = Color(0xD9F8F8F8),
        strip = Color(0xD6F0F0F0),
        field = Color(0xE6FFFFFF),
        hover = Color(0xDDF0F0F0),
        selected = Color(0xB3DCEEFF),
        text = Color(0xFF242424),
        muted = Color(0xFF616161),
        accent = Color(0xFF0F6CBD),
        accentDeep = Color(0xFF115EA3),
        onAccent = Color.White,
        editor = Color(0xE8FFFFFF),
        gutter = Color(0xFF8A8886),
        error = Color(0xFFC42B1C),
        warn = Color(0xFF8A5A00),
        ok = Color(0xFF107C10),
        synKey = Color(0xFF0F6CBD),
        synString = Color(0xFF107C10),
        synNumber = Color(0xFFC43E1C),
        synConst = Color(0xFF7719AA),
        synComment = Color(0xFF8A8A8A),
        synSection = Color(0xFF038387),
        outline = Color(0xFFE1E1E1),
    )
}

internal val LocalStudio = staticCompositionLocalOf { studioPalette(false) }

@Composable
internal fun AcrylicBackdrop(modifier: Modifier = Modifier) {
    val p = LocalStudio.current
    Canvas(modifier.blur(72.dp)) {
        drawCircle(
            color = p.accent.copy(alpha = if (p.dark) 0.16f else 0.12f),
            radius = size.minDimension * 0.42f,
            center = Offset(size.width * 0.16f, size.height * 0.12f)
        )
        drawCircle(
            color = Tiles.Teal.copy(alpha = if (p.dark) 0.10f else 0.07f),
            radius = size.minDimension * 0.34f,
            center = Offset(size.width * 0.88f, size.height * 0.82f)
        )
    }
}

@Composable
internal fun StudioColors(dark: Boolean, content: @Composable () -> Unit) {
    val palette = remember(dark) { studioPalette(dark) }
    CompositionLocalProvider(LocalStudio provides palette, content = content)
}

internal val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)

/** 色块上用白字还是深色字。 */
internal fun inkOn(color: Color): Color = if (color.luminance() > 0.45f) Color(0xFF201F1E) else Color.White

internal fun Color.lift(amount: Float): Color = Color.White.copy(alpha = amount).compositeOver(this)

@Composable
internal fun FlatText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalStudio.current.text,
    size: Int = 12,
    weight: FontWeight = FontWeight.Normal,
    lines: Int = 1,
) {
    Text(
        text,
        modifier = modifier,
        color = color,
        fontSize = size.sp,
        fontWeight = weight,
        // bodySmall 的行高只有十几 sp，大字号换行时两行会叠在一起
        lineHeight = (size * 1.35f).sp,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall
    )
}

/** 卡片入场：按 index 错开，淡入并向上滑。 */
@Composable
internal fun Modifier.entrance(index: Int, enabled: Boolean = true): Modifier {
    // 长列表滚动到后面的行不再做入场，否则一滚动就闪
    if (!enabled || index > 24) return this
    // 播过一次就记下来：列表行滚出再滚回、标签页切走再切回都不重播
    var played by rememberSaveable { mutableStateOf(false) }
    val progress = remember { Animatable(if (played) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (played) return@LaunchedEffect
        delay((index.coerceAtLeast(0) * 28).toLong())
        progress.animateTo(1f, tween(360, easing = FastOutSlowInEasing))
        played = true
    }
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 18.dp.toPx()
    }
}

/** 悬停微微放大、按下回弹，悬停时提到相邻色块上面。 */
@Composable
internal fun Modifier.cardMotion(source: MutableInteractionSource, enabled: Boolean, lift: Float = 1.03f): Modifier {
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        when {
            !enabled -> 1f
            pressed -> 0.96f
            hovered -> lift
            else -> 1f
        },
        spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "cardScale"
    )
    return this.zIndex(if (hovered && enabled) 1f else 0f).graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** 整数就从 0 数上去，其他文字换值时上下滑动切换。 */
@Composable
internal fun AnimatedValue(
    value: String,
    color: Color,
    size: Int,
    weight: FontWeight = FontWeight.SemiBold,
    lines: Int = 2,
    modifier: Modifier = Modifier,
) {
    val number = value.toIntOrNull()
    if (number != null && number in 0..1_000_000) {
        // 只从上次停下的数继续滚，切回标签页时不再从 0 重数
        var settled by rememberSaveable { mutableStateOf(-1) }
        val shown = remember { Animatable(if (settled >= 0) settled.toFloat() else 0f) }
        LaunchedEffect(number) {
            if (shown.value.roundToInt() != number) {
                shown.animateTo(number.toFloat(), tween(if (number > 0) 720 else 0, easing = FastOutSlowInEasing))
            }
            settled = number
        }
        FlatText(shown.value.roundToInt().toString(), color = color, size = size, weight = weight, lines = lines, modifier = modifier)
    } else {
        AnimatedContent(
            targetState = value,
            modifier = modifier.clipToBounds(),
            transitionSpec = {
                (slideInVertically(tween(260)) { it / 2 } + fadeIn(tween(260))) togetherWith
                    (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(200)))
            },
            label = "tileValue"
        ) { v ->
            FlatText(v, color = color, size = size, weight = weight, lines = lines, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 色块底部的高亮条：悬停或选中时从左向右长出来。 */
@Composable
internal fun GrowBar(visible: Boolean, color: Color, modifier: Modifier = Modifier, height: Dp = 3.dp) {
    val fraction by animateFloatAsState(if (visible) 1f else 0f, tween(260, easing = FastOutSlowInEasing), label = "growBar")
    Box(modifier.fillMaxWidth(fraction).height(height).background(color))
}

/** Compact Fluent button; semantic fills become tinted containers unless emphasized. */
@Composable
internal fun Block(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    fill: Color? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    height: Dp = 28.dp,
    emphasis: Boolean = false,
) {
    val p = LocalStudio.current
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val shape = StudioControlShape
    val fillColor = fill ?: p.accent
    val base = when {
        emphasis && fill != null -> fill
        selected -> p.selected
        fill != null -> fill.copy(alpha = if (p.dark) 0.24f else 0.10f).compositeOver(p.panel)
        else -> Color.Transparent
    }
    val target = when {
        !enabled -> if (emphasis) fillColor.copy(alpha = 0.35f) else base
        pressed && emphasis -> fillColor.lift(0.12f)
        hovered && emphasis -> fillColor.lift(0.08f)
        pressed -> p.selected
        hovered && fill != null -> fill.copy(alpha = if (p.dark) 0.32f else 0.16f).compositeOver(p.panel)
        hovered -> p.hover
        else -> base
    }
    val bg by animateColorAsState(target, tween(140), label = "blockBg")
    val fg = when {
        !enabled -> p.muted.copy(alpha = 0.55f)
        emphasis && fill != null -> inkOn(fill)
        fill != null -> fill
        else -> p.text
    }
    Row(
        modifier
            .height(height)
            .clip(shape)
            .background(bg)
            .hoverable(source)
            .onFocusChanged { focused = it.hasFocus }
            .clickable(enabled = enabled, interactionSource = source, indication = null, onClick = onClick)
            .border(1.dp, when { focused -> p.accent; emphasis -> Color.Transparent; else -> p.outline }, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = label.ifEmpty { null }, tint = fg, modifier = Modifier.size(15.dp))
            if (label.isNotEmpty()) Spacer(Modifier.width(6.dp))
        }
        if (label.isNotEmpty()) FlatText(label, color = fg)
    }
}

/** Fluent ribbon command: neutral surface with semantic icon and selected accent. */
@Composable
internal fun CommandBlock(
    label: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    width: Dp = 84.dp,
    index: Int = 0,
) {
    val p = LocalStudio.current
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val shape = StudioControlShape
    val target = when {
        active -> p.selected
        hovered && enabled -> p.hover
        else -> Color.Transparent
    }
    val bg by animateColorAsState(target, tween(160), label = "commandBg")
    val iconShift by animateDpAsState(if (hovered && enabled) (-3).dp else 0.dp, spring(0.55f, 600f), label = "commandIcon")
    val ink = if (!enabled) p.muted.copy(alpha = 0.55f) else if (active) p.accent else color
    Box(
        Modifier
            .width(width)
            .fillMaxHeight()
            .entrance(index)
            .cardMotion(source, enabled, 1.01f)
            .clip(shape)
            .background(bg)
            .hoverable(source)
            .clickable(enabled = enabled, interactionSource = source, indication = null, onClick = onClick)
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.offset(y = iconShift).size(20.dp))
            FlatText(label, color = if (enabled) p.text else p.muted, size = 11, weight = if (active) FontWeight.SemiBold else FontWeight.Normal)
        }
        GrowBar(active || (hovered && enabled), p.accent.copy(alpha = if (active) 1f else 0.42f), Modifier.align(Alignment.BottomStart))
    }
}

/** Fluent dashboard card with a neutral surface and semantic accent. */
@Composable
internal fun ColorTile(
    title: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    valueSize: Int = 20,
    index: Int = 0,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val clickable = onClick != null
    val p = LocalStudio.current
    val shape = StudioCardShape
    val bg by animateColorAsState(if (hovered && clickable) p.panelAlt else p.panel, tween(180), label = "tileBg")
    val iconShift by animateDpAsState(if (hovered && clickable) 4.dp else 0.dp, spring(0.55f, 600f), label = "tileIcon")
    Box(
        modifier
            .entrance(index)
            .cardMotion(source, clickable, 1.01f)
            .clip(shape)
            .background(bg)
            .border(1.dp, p.outline, shape)
            .hoverable(source)
            .then(
                if (onClick != null) Modifier.clickable(interactionSource = source, indication = null, onClick = onClick)
                else Modifier
            )
    ) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Box(
                        Modifier.offset(x = iconShift).size(28.dp).clip(StudioControlShape)
                            .background(color.copy(alpha = if (p.dark) 0.2f else 0.10f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                }
                if (title.isNotEmpty()) FlatText(title, color = p.muted, size = 11)
            }
            if (value.isNotEmpty()) AnimatedValue(value, p.text, valueSize, modifier = Modifier.fillMaxWidth())
        }
        if (clickable) GrowBar(hovered, color, Modifier.align(Alignment.BottomStart))
    }
}

/** Fluent input with a neutral fill and a visible focus outline. */
@Composable
internal fun FlatField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color? = null,
    onKey: ((KeyEvent) -> Boolean)? = null,
    focus: androidx.compose.ui.focus.FocusRequester? = null,
) {
    val p = LocalStudio.current
    var focused by remember { mutableStateOf(false) }
    val shape = StudioControlShape
    val bg = color ?: p.field
    val ink = if (color != null) inkOn(color) else p.text
    Row(
        modifier.height(32.dp).clip(shape).background(bg)
            .border(1.dp, if (focused) p.accent else p.outline, shape)
            .onFocusChanged { focused = it.hasFocus }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = ink.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
        }
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) FlatText(placeholder, color = ink.copy(alpha = 0.55f))
            var fieldModifier = Modifier.fillMaxWidth()
            if (focus != null) fieldModifier = fieldModifier.focusRequester(focus)
            if (onKey != null) fieldModifier = fieldModifier.onPreviewKeyEvent(onKey)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = ink, fontSize = 12.sp),
                cursorBrush = SolidColor(ink),
                modifier = fieldModifier
            )
        }
    }
}

/** Panel header with a restrained semantic marker and neutral surface. */
@Composable
internal fun PanelHeader(title: String, color: Color? = null, actions: @Composable () -> Unit = {}) {
    val p = LocalStudio.current
    Row(
        Modifier.fillMaxWidth().height(32.dp).background(p.panelAlt),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(color ?: p.outline))
        FlatText(
            title,
            color = p.text,
            size = 12,
            weight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).padding(start = 10.dp)
        )
        actions()
    }
}

/** Fluent splitter with a quiet divider and an accent hover state. */
@Composable
internal fun Splitter(horizontal: Boolean, onDrag: (Dp) -> Unit) {
    val p = LocalStudio.current
    val density = LocalDensity.current
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val cursor = PointerIcon(Cursor(if (horizontal) Cursor.E_RESIZE_CURSOR else Cursor.N_RESIZE_CURSOR))
    val base = if (horizontal) Modifier.width(4.dp).fillMaxHeight() else Modifier.height(4.dp).fillMaxWidth()
    Box(
        base
            .background(if (hovered) p.accent.copy(alpha = 0.6f) else p.outline)
            .hoverable(source)
            .pointerHoverIcon(cursor)
            .pointerInput(horizontal) {
                detectDragGestures { change, amount ->
                    change.consume()
                    val px = if (horizontal) amount.x else amount.y
                    onDrag(with(density) { px.toDp() })
                }
            }
    )
}

/** Fluent activity rail item. */
@Composable
internal fun ActivityBlock(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val p = LocalStudio.current
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            active -> p.selected
            hovered -> p.hover
            else -> p.activity
        },
        tween(160),
        label = "activityBg"
    )
    val bar by animateDpAsState(if (active) 3.dp else 0.dp, tween(200), label = "activityBar")
    Box(
        Modifier
            .size(44.dp)
            .clip(StudioControlShape)
            .background(bg)
            .hoverable(source)
            .clickable(interactionSource = source, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.align(Alignment.CenterStart).width(bar).fillMaxHeight().background(p.accent))
        Icon(
            icon,
            contentDescription = label,
            tint = if (active) p.accent else p.muted,
            modifier = Modifier.size(20.dp)
        )
    }
}
