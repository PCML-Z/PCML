package com.pmcl.ui.animation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Material3 NavigationRail 默认宽度 */
val PrimaryNavRailWidth = 80.dp

/**
 * 一级 / 二级侧栏宿主：宽度弹性展开 + 内容水平钻入过渡。
 *
 * 性能要点（保留视觉效果）：
 * - 外层 [animateDpAsState] 驱动宽度，动画内容和快照均受当前视口约束，避免展开宽度泄漏到一级状态
 * - 侧栏背景和内容共用浮层尺寸与圆角裁切
 * - 滑入 / 淡入淡出过渡保持不变
 *
 * @param inSecondary true 时展开为二级宽栏
 * @param secondaryWidth 二级栏目标宽度
 * @param backdropAlpha 侧栏半透明衬底的不透明度；null 时不绘制
 * @param primary 一级 NavigationRail 内容
 * @param secondary 二级侧栏内容
 */
@Composable
fun AnimatedNavSidebar(
    inSecondary: Boolean,
    secondaryWidth: Dp,
    modifier: Modifier = Modifier,
    primaryWidth: Dp = PrimaryNavRailWidth,
    backdropAlpha: Float? = null,
    primary: @Composable () -> Unit,
    secondary: @Composable () -> Unit,
) {
    val targetWidth = if (inSecondary) secondaryWidth else primaryWidth
    val animatedWidth by animateDpAsState(
        targetValue = targetWidth,
        animationSpec = tween(
            durationMillis = MotionTokens.DURATION_LONG,
            easing = MotionTokens.EasingEmphasized
        ),
        label = "sidebarWidth"
    )
    val floatingShape = RoundedCornerShape(24.dp)

    Box(
        modifier
            .width(animatedWidth)
            .fillMaxHeight()
            .then(
                if (backdropAlpha != null) {
                    // 不要用 Modifier.shadow：它会为半透明衬底建一层离屏图层，
                    // 阴影在图层边界（距边约 3σ）被硬裁掉，透过半透明衬底就露出一圈
                    // 边界为直角的暗环 —— 表现为面板中间“浮”着一块更亮的矩形。
                    Modifier
                        .padding(8.dp)
                        .clip(floatingShape)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = backdropAlpha))
                } else {
                    Modifier
                }
            )
            .clipToBounds()
    ) {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = inSecondary,
                // 内容始终受侧栏当前宽度约束，避免一级状态仍绘制二级宽度的透明画布。
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = if (backdropAlpha != null) 4.dp else 0.dp)
                    .clipToBounds(),
                transitionSpec = {
                    val duration = MotionTokens.DURATION_LONG
                    val enterEase = MotionTokens.EasingEmphasizedDecelerate
                    val exitEase = MotionTokens.EasingEmphasizedAccelerate
                    val transition = if (targetState) {
                        // 钻入二级：新内容从右滑入，旧一级向左淡出
                        (slideInHorizontally(
                            animationSpec = tween(duration, easing = enterEase),
                            initialOffsetX = { full -> full / 3 }
                        ) + fadeIn(tween(duration, easing = enterEase))) togetherWith
                            (slideOutHorizontally(
                                animationSpec = tween(duration * 2 / 3, easing = exitEase),
                                targetOffsetX = { full -> -full / 4 }
                            ) + fadeOut(tween(duration / 2, easing = exitEase)))
                    } else {
                        // 返回一级：新一级从左滑入，旧二级向右淡出
                        (slideInHorizontally(
                            animationSpec = tween(duration, easing = enterEase),
                            initialOffsetX = { full -> -full / 3 }
                        ) + fadeIn(tween(duration, easing = enterEase))) togetherWith
                            (slideOutHorizontally(
                                animationSpec = tween(duration * 2 / 3, easing = exitEase),
                                targetOffsetX = { full -> full / 4 }
                            ) + fadeOut(tween(duration / 2, easing = exitEase)))
                    }
                    // 尺寸已由外层宽度动画负责，这里禁止再插值 size
                    transition.using(SizeTransform(clip = false) { _, _ -> snap() })
                },
                label = "sidebarMode"
            ) { secondaryMode ->
                // 为一级/二级内容各保留最后一帧 GPU 快照。退场后不再重绘完整侧栏树，
                // 仅由 AnimatedContent 对快照执行原有滑动与淡出，外层宽度动画保持实时。
                val exiting = secondaryMode != inSecondary
                val snapshotLayer = rememberGraphicsLayer()
                snapshotLayer.clip = true
                Box(
                    Modifier
                        .fillMaxSize()
                        .clip(floatingShape)
                        .drawWithContent {
                            if (!exiting) {
                                snapshotLayer.record {
                                    this@drawWithContent.drawContent()
                                }
                            }
                            drawLayer(snapshotLayer)
                        }
                ) {
                    if (secondaryMode) secondary() else primary()
                }
            }
        }
    }
}

/**
 * 二级分区内容切换：按索引方向轻微水平滑动 + 交叉淡入淡出。
 * @param direction 1=向下一项，-1=向上一项，0=交叉淡入
 */
@Composable
fun <T> AnimatedSecondarySection(
    targetState: T,
    direction: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            val duration = MotionTokens.DURATION_MEDIUM
            val transition = when {
                direction > 0 -> {
                    (slideInHorizontally(
                        animationSpec = tween(duration, easing = MotionTokens.EasingEmphasizedDecelerate),
                        initialOffsetX = { it / 5 }
                    ) + fadeIn(tween(duration))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(duration * 2 / 3, easing = MotionTokens.EasingEmphasizedAccelerate),
                            targetOffsetX = { -it / 6 }
                        ) + fadeOut(tween(duration / 2)))
                }
                direction < 0 -> {
                    (slideInHorizontally(
                        animationSpec = tween(duration, easing = MotionTokens.EasingEmphasizedDecelerate),
                        initialOffsetX = { -it / 5 }
                    ) + fadeIn(tween(duration))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(duration * 2 / 3, easing = MotionTokens.EasingEmphasizedAccelerate),
                            targetOffsetX = { it / 6 }
                        ) + fadeOut(tween(duration / 2)))
                }
                else -> {
                    fadeIn(tween(duration, easing = MotionTokens.EasingEmphasized)) togetherWith
                        fadeOut(tween(duration / 2, easing = MotionTokens.EasingEmphasizedAccelerate))
                }
            }
            transition.using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        label = "secondarySection"
    ) { state ->
        content(state)
    }
}
