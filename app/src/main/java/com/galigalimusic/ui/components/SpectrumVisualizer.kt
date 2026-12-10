package com.galigalimusic.ui.components

import android.media.audiofx.Visualizer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * 真实频谱可视化器（namida 的 visualizer 同款原理）。
 *
 * 用 [Visualizer] 挂在播放器的 audio session 上取 FFT 波形，逐帧画柱状频谱。
 *
 * 注意：Android 的 Visualizer 需要 RECORD_AUDIO 权限（系统限制，无法绕过）；
 * 没有权限时 [enabled] 传 false，组件渲染静态占位，不报错。
 */
@Composable
fun SpectrumVisualizer(
    audioSessionId: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 36,
) {
    var magnitudes by remember { mutableStateOf(FloatArray(barCount)) }
    var failed by remember { mutableStateOf(false) }

    DisposableEffect(audioSessionId, enabled) {
        if (!enabled || audioSessionId == 0 || failed) {
            onDispose { }
        } else {
            var visualizer: Visualizer? = null
            var listener: Visualizer.OnDataCaptureListener? = null
            try {
                visualizer = Visualizer(audioSessionId)
                val range = Visualizer.getCaptureSizeRange()
                val size = range[1].coerceAtMost(1024)
                visualizer.captureSize = size
                listener = object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        v: Visualizer?, waveform: ByteArray?, samplingRate: Int,
                    ) {
                        if (waveform == null) return
                        val n = magnitudes.size
                        val step = max(1, waveform.size / n)
                        val out = FloatArray(n)
                        for (i in 0 until n) {
                            var sum = 0f
                            var c = 0
                            var k = i * step
                            while (k < (i + 1) * step && k < waveform.size) {
                                sum += kotlin.math.abs(waveform[k].toInt()) / 128f
                                c++; k++
                            }
                            out[i] = if (c > 0) (sum / c).coerceIn(0f, 1f) else 0f
                        }
                        magnitudes = out
                    }

                    override fun onFftDataCapture(
                        v: Visualizer?, fft: ByteArray?, samplingRate: Int,
                    ) = Unit
                }
                visualizer.setDataCaptureListener(listener, Visualizer.getMaxCaptureRate() / 2, true, false)
                visualizer.enabled = true
            } catch (t: Throwable) {
                failed = true
                runCatching { visualizer?.release() }
            }
            onDispose {
                runCatching { visualizer?.enabled = false }
                runCatching { visualizer?.release() }
            }
        }
    }

    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier.fillMaxWidth().height(72.dp)) {
        val w = size.width
        val h = size.height
        val gap = w / barCount * 0.32f
        val barW = (w / barCount - gap).coerceAtLeast(2f)
        for (i in 0 until barCount) {
            val v = magnitudes.getOrElse(i) { 0f }
            val bh = (h * 0.06f + h * 0.94f * v).coerceAtMost(h)
            val x = i * (barW + gap)
            drawRoundRect(
                color = color.copy(alpha = 0.25f + 0.75f * v),
                topLeft = Offset(x, h - bh),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}
