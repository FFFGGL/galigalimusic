package com.galigalimusic.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer

/**
 * 简单音量增益处理器：按 gain 缩放 PCM 采样（音效增强阶段 6 的基础实现）。
 * 支持 16-bit 与 Float PCM；其它编码抛 UnhandledAudioFormatException。
 * 基于 BaseAudioProcessor，编解码缓冲与格式簿记由基类托管。
 */
class VolumeBoostProcessor(private var gain: Float = 1.0f) : BaseAudioProcessor() {

    @Volatile
    private var normalize = false
    private var peak = 0f

    fun setGain(g: Float) {
        gain = g.coerceAtLeast(0f)
    }

    /** 峰值归一化：按滑动峰值把整体电平压向 -1dBFS，避免不同 UP 主音量差异过大。 */
    fun setNormalize(on: Boolean) {
        normalize = on
        peak = 0f
    }

    private fun normGain(): Float {
        if (!normalize) return 1f
        val target = 0.89f
        return if (peak > target) target / peak else 1f
    }

    override fun isActive(): Boolean = gain != 1.0f || normalize

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(buffer: ByteBuffer) {
        val out = replaceOutputBuffer(buffer.remaining())
        val ng = normGain()
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            while (buffer.hasRemaining()) {
                val v = buffer.float
                if (normalize) peak = maxOf(peak, kotlin.math.abs(v))
                out.putFloat((v * gain * ng).coerceIn(-1f, 1f))
            }
        } else {
            while (buffer.hasRemaining()) {
                val v = buffer.short / 32768f
                if (normalize) peak = maxOf(peak, kotlin.math.abs(v))
                val boosted = (v * gain * ng * 32768f).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.putShort(boosted.toShort())
            }
        }
    }
}