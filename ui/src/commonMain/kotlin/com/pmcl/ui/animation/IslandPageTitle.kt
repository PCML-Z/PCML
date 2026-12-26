package com.pmcl.ui.animation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Set by navigation shells that already show a title above the page content. */
internal val LocalPageTitleProvided = staticCompositionLocalOf { false }

/** 灵动岛底边在窗口中的位置。页面滚动内容用它给自己留出顶部空隙，滑动时再从胶囊下面经过。 */
internal data class IslandCover(
    val bottomInWindow: Float = 0f,
    val enabled: Boolean = false,
)

internal val LocalIslandCover = staticCompositionLocalOf { IslandCover() }

@Composable
internal fun InlinePageTitle(
    title: String,
    modifier: Modifier = Modifier,
    page: IslandPage = IslandPage.Generic,
) {
    Box(modifier) {
        if (!LocalPageTitleProvided.current) LauncherIslandTitle(title, page = page)
    }
}

/** Persistent page heading: the capsule resizes independently of the outgoing label. */
@Composable
internal fun IslandPageTitle(
    title: String,
    modifier: Modifier = Modifier,
    activity: IslandActivity? = null,
    extras: List<IslandActivity> = emptyList(),
) {
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    val statusStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
    val detailStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val labelSize = measurer.measure(title, style = style, maxLines = 1, softWrap = false).size
    val density = LocalDensity.current
    val statusSize = activity?.let { measurer.measure(it.label, style = statusStyle, maxLines = 1, softWrap = false).size }
    val detailSize = activity?.detail?.let { measurer.measure(it, style = detailStyle, maxLines = 1, softWrap = false).size }
    // 一排排版：三段文字横向拼接，胶囊高度固定，不再随状态行数变化。
    val rowHeight = with(density) {
        maxOf(labelSize.height, statusSize?.height ?: 0, detailSize?.height ?: 0).toDp()
    }
    val targetWidth = with(density) {
        val textWidth = labelSize.width +
            (statusSize?.width?.plus(12) ?: 0) +
            (detailSize?.width?.plus(12) ?: 0)
        maxOf(if (activity == null) 144.dp else 184.dp, textWidth.toDp() + 96.dp)
    }
    val targetHeight = rowHeight + 22.dp
    val progress = activity?.progress
    BoxWithConstraints(modifier) {
        val available = maxWidth
        Row(verticalAlignment = Alignment.CenterVertically) {
            val restingWidth = minOf(targetWidth, available)
            var expanded by remember { mutableStateOf(false) }
            var showLabel by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                expanded = true
                // Let the capsule start opening before the text rolls in.
                delay(100)
                showLabel = true
            }
            val width by animateDpAsState(
                targetValue = if (expanded) restingWidth else minOf(56.dp, restingWidth),
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 520f),
                label = "islandWidth"
            )
            val height by animateDpAsState(targetHeight, spring(dampingRatio = 0.88f, stiffness = 520f), label = "islandHeight")
            Box(
                Modifier.width(width).height(height)
                    .shadow(10.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color(0xFF151517))
                    .clearAndSetSemantics {
                        heading()
                        text = AnnotatedString(if (activity == null) title else "$title · ${activity.label}")
                        if (progress != null) progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                    },
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    // 动画 key 只含稳定字段；百分比/速度等高频数字不进 key，避免每帧重跑入场动画导致闪烁。
                    targetState = IslandIdentity(title, activity?.label, activity?.tint).takeIf { showLabel },
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        val enter = fadeIn(tween(240, delayMillis = 35)) +
                            scaleIn(tween(310, easing = MotionTokens.EasingEmphasizedDecelerate), initialScale = 0.9f)
                        val exit = fadeOut(tween(135))
                        (enter togetherWith exit).using(null)
                    },
                    label = "islandLabel"
                ) { identity ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (identity != null) {
                            val textWidth = with(density) {
                                (labelSize.width +
                                    (statusSize?.width?.plus(12) ?: 0) +
                                    (detailSize?.width?.plus(12) ?: 0)).toDp() + 36.dp
                            }
                            Row(
                                Modifier.wrapContentWidth(unbounded = true)
                                    .width(minOf(textWidth, available)).padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IslandText(identity.title, style, Color(0xFFFAFAFC))
                                identity.status?.let { status ->
                                    Spacer(Modifier.width(6.dp))
                                    IslandText(status, statusStyle, identity.tint ?: Color.White)
                                }
                                // 详情（进度百分比 / 速度 / 队列统计）独立渲染，不参与 AnimatedContent 的 key。
                                activity?.detail?.let { detail ->
                                    Spacer(Modifier.width(6.dp))
                                    IslandText(detail, detailStyle, identity.tint?.copy(alpha = 0.85f) ?: Color(0xFFB9BCC4))
                                }
                            }
                        }
                    }
                }
                if (showLabel && progress != null) {
                    val animatedProgress = animateFloatAsState(progress, tween(160), label = "islandProgress")
                    LinearProgressIndicator(
                        progress = { animatedProgress.value },
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 4.dp).height(2.dp),
                        color = activity.tint,
                        trackColor = Color.White.copy(alpha = 0.16f)
                    )
                }
            }
            // 额外状态各自一个独立胶囊，与主胶囊并排。
            extras.forEach { extra ->
                Spacer(Modifier.width(8.dp))
                IslandStatusCapsule(extra, statusStyle, detailStyle, rowHeight, available)
            }
        }
    }
}

/** 主胶囊右侧的独立状态胶囊：只显示状态文字、详情和进度条。 */
@Composable
private fun IslandStatusCapsule(
    activity: IslandActivity,
    statusStyle: androidx.compose.ui.text.TextStyle,
    detailStyle: androidx.compose.ui.text.TextStyle,
    rowHeight: androidx.compose.ui.unit.Dp,
    maxWidth: androidx.compose.ui.unit.Dp,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val statusSize = measurer.measure(activity.label, style = statusStyle, maxLines = 1, softWrap = false).size
    val detailSize = activity.detail?.let { measurer.measure(it, style = detailStyle, maxLines = 1, softWrap = false).size }
    val contentWidth = with(density) {
        (statusSize.width + (detailSize?.width?.plus(12) ?: 0)).toDp() + 36.dp
    }
    val targetWidth = minOf(maxOf(96.dp, contentWidth + 60.dp), maxWidth)
    val targetHeight = rowHeight + 22.dp
    var expanded by remember { mutableStateOf(false) }
    var showLabel by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        expanded = true
        delay(100)
        showLabel = true
    }
    val width by animateDpAsState(
        targetValue = if (expanded) targetWidth else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 520f),
        label = "islandExtraWidth"
    )
    val height by animateDpAsState(targetHeight, spring(dampingRatio = 0.88f, stiffness = 520f), label = "islandExtraHeight")
    Box(
        Modifier.width(width).height(height)
            .shadow(10.dp, CircleShape)
            .clip(CircleShape)
            .background(Color(0xFF151517))
            .clearAndSetSemantics {
                text = AnnotatedString(listOfNotNull(activity.label, activity.detail).joinToString(" · "))
                activity.progress?.let { progressBarRangeInfo = ProgressBarRangeInfo(it, 0f..1f) }
            },
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = IslandIdentity(activity.label, activity.label, activity.tint).takeIf { showLabel },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val enter = fadeIn(tween(240, delayMillis = 35)) +
                    scaleIn(tween(310, easing = MotionTokens.EasingEmphasizedDecelerate), initialScale = 0.9f)
                val exit = fadeOut(tween(135))
                (enter togetherWith exit).using(null)
            },
            label = "islandExtraLabel"
        ) { identity ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (identity != null) {
                    Row(
                        Modifier.width(minOf(contentWidth, maxWidth)).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IslandText(identity.status ?: "", statusStyle, identity.tint ?: Color.White)
                        activity.detail?.let { detail ->
                            Spacer(Modifier.width(6.dp))
                            IslandText(detail, detailStyle, identity.tint?.copy(alpha = 0.85f) ?: Color(0xFFB9BCC4))
                        }
                    }
                }
            }
        }
        if (showLabel && activity.progress != null) {
            val animatedProgress = animateFloatAsState(activity.progress, tween(160), label = "islandExtraProgress")
            LinearProgressIndicator(
                progress = { animatedProgress.value },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp).height(2.dp),
                color = activity.tint,
                trackColor = Color.White.copy(alpha = 0.16f)
            )
        }
    }
}

/** 动画只依赖稳定字段；高频变化的详情文本不参与比较。 */
private data class IslandIdentity(val title: String, val status: String?, val tint: Color?)

@Composable
private fun IslandText(label: String, style: androidx.compose.ui.text.TextStyle, color: Color) {
    Text(label, style = style, color = color, textAlign = TextAlign.Center,
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}
