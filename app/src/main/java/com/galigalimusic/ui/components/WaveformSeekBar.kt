package com.galigalimusic.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sin

/**
 * namida 风格的「波形进度条」。
 *
 * 我们不预先解码整首歌算真实波形（那样要么耗时几十秒、要么得为每首歌落盘一份峰值表），
 * 改用「按曲目 key 做确定性伪随机」生成一组稳定不抖动的柱高：
 * · 同一首歌每次画出来的波形完全一致（key 相同 → 采样相同），不会跳来跳去；
 * · 已播部分用 primary 实心、未播部分用 primary 低透明度，视觉上就是播放进度；
 * · 拖动/点按都能 seek，行为与 Slider 一致。
 *
 * 想换成真实波形时，只需把 [barHeightFor] 换成读峰值数组即可，接口不用动。
 */
@Composable
fun WaveformSeekBar(
    progress: Float,
    modifier: Modifier = Modifier,
    /** 用于生成稳定波形的种子（一般传 bvid|cid），不同曲目形状不同 */
    seed: String = "",
    /** 真实峰值数组（0..1）。非空时用它渲染，为空回落到按种子生成的伪波形 */
    peaks: FloatArray? = null,
    enabled: Boolean = true,
    barCount: Int = 56,
    onSeekPreview: (Float) -> Unit = {},
    onSeekCommit: (Float) -> Unit = {},
) {
    val played = MaterialTheme.colorScheme.primary
    val unplayed = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)

    // 波形：优先用真实峰值（按 barCount 重采样），否则按种子生成稳定伪波形
    val heights = remember(seed, barCount, peaks) {
        val real = peaks
        if (real != null && real.isNotEmpty()) {
            FloatArray(barCount) { i ->
                val from = (i.toDouble() / barCount * real.size).toInt()
                val to = (((i + 1).toDouble() / barCount * real.size).toInt())
                    .coerceIn(from + 1, real.size)
                var mx = 0f
                for (k in from until to) if (real[k] > mx) mx = real[k]
                mx.coerceIn(0.06f, 1f)
            }
        } else {
            val base = abs(seed.hashCode()).toLong()
            FloatArray(barCount) { i ->
                val n = (base * 31 + i * 2654435761L) and 0x7fffffff
                val r1 = ((n % 1000) / 1000f)
                val wave = 0.5f + 0.5f * sin(i * 0.55f + (base % 17))
                (0.18f + 0.82f * (0.62f * r1 + 0.38f * wave)).coerceIn(0.15f, 1f)
            }
        }
    }

    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging) dragValue else progress.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .then(
                if (!enabled) Modifier else Modifier
                    .pointerInput(seed, enabled) {
                        detectTapGestures { off ->
                            val f = (off.x / size.width.toFloat()).coerceIn(0f, 1f)
                            onSeekPreview(f)
                            onSeekCommit(f)
                        }
                    }
                    .pointerInput(seed, enabled) {
                        detectHorizontalDragGestures(
                            onDragStart = { off ->
                                dragging = true
                                dragValue = (off.x / size.width.toFloat()).coerceIn(0f, 1f)
                                onSeekPreview(dragValue)
                            },
                            onDragEnd = {
                                dragging = false
                                onSeekCommit(dragValue)
                            },
                            onDragCancel = { dragging = false },
                        ) { change, _ ->
                            dragValue = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            onSeekPreview(dragValue)
                        }
                    }
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(44.dp)) {
            val w = size.width
            val h = size.height
            val gap = w / barCount * 0.34f
            val barW = (w / barCount - gap).coerceAtLeast(1.5f)
            val cutX = w * shown
            for (i in 0 until barCount) {
                val x = i * (barW + gap)
                val bh = h * heights[i]
                val top = (h - bh) / 2f
                val color = if (x + barW / 2f <= cutX) played else unplayed
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, top),
                    size = Size(barW, bh),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }
        }
    }
}
