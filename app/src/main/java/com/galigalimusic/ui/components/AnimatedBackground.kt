package com.galigalimusic.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.cos
import kotlin.math.sin

/**
 * namida 风格的「动画背景」。
 *
 * 用 3~4 个缓慢漂移的径向渐变光斑铺底，颜色来自当前主题强调色。
 * 纯 Compose 实现，不需要任何权限（不像 Visualizer 要录音权限），
 * 也不做逐帧重绘整屏 Bitmap，开销很低。
 */
@Composable
fun AnimatedBackground(
    accent: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!enabled) return
    val transition = rememberInfiniteTransition(label = "bg")

    val t1 by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(26000, easing = LinearEasing), RepeatMode.Restart),
        label = "t1",
    )
    val t2 by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(41000, easing = LinearEasing), RepeatMode.Restart),
        label = "t2",
    )
    val t3 by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(33000, easing = LinearEasing), RepeatMode.Restart),
        label = "t3",
    )

    val a1 = accent.copy(alpha = 0.36f)
    val a2 = accent.copy(alpha = 0.24f)
    val a3 = accent.copy(alpha = 0.18f)

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val r = maxOf(w, h) * 0.75f

        // 光斑 1：左上 → 右下
        val p1 = Offset(
            x = w * (0.15f + 0.7f * t1),
            y = h * (0.10f + 0.35f * sin(t1 * 6.283f)),
        )
        // 光斑 2：右侧上下摆动
        val p2 = Offset(
            x = w * (0.85f - 0.25f * cos(t2 * 6.283f)),
            y = h * (0.35f + 0.45f * t2),
        )
        // 光斑 3：底部横向漂移
        val p3 = Offset(
            x = w * (0.5f + 0.4f * sin(t3 * 6.283f)),
            y = h * (0.85f - 0.15f * t3),
        )

        drawRect(
            brush = Brush.radialGradient(colors = listOf(a1, Color.Transparent), center = p1, radius = r),
        )
        drawRect(
            brush = Brush.radialGradient(colors = listOf(a2, Color.Transparent), center = p2, radius = r * 0.85f),
        )
        drawRect(
            brush = Brush.radialGradient(colors = listOf(a3, Color.Transparent), center = p3, radius = r * 0.7f),
        )
    }
}
