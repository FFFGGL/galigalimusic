package com.galigalimusic.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private data class Biquad(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float,
)

private val IDENTITY = Biquad(1f, 0f, 0f, 0f, 0f)

/**
 * 10 段 peaking equalizer（RBJ biquad），频段固定为 31/62/125/250/500/1k/2k/4k/8k/16k Hz。
 *
 * [setBands] 接收 dB 增益数组；不足 10 段补 0，超出部分忽略。支持 PCM Float 与 PCM 16-bit。
 * 处理器始终留在 AudioSink 链中，因此 UI 可在播放过程中实时切换 [setEnabled] 与增益。
 */
class EqualizerProcessor : BaseAudioProcessor() {

    companion object {
        const val BAND_COUNT = 10
        val FREQUENCIES_HZ = floatArrayOf(
            31f, 62f, 125f, 250f, 500f,
            1_000f, 2_000f, 4_000f, 8_000f, 16_000f,
        )
        private const val Q = 1.41f
        private const val MIN_GAIN_DB = -12f
        private const val MAX_GAIN_DB = 12f
        private const val GAIN_EPSILON = 0.001f
    }

    @Volatile
    private var enabled = true

    @Volatile
    private var hasGain = false

    @Volatile
    private var bandsDb: FloatArray = FloatArray(BAND_COUNT)

    @Volatile
    private var coefficients: Array<Biquad> = Array(BAND_COUNT) { IDENTITY }

    @Volatile
    private var sampleRate = 0

    @Volatile
    private var channelCount = 0

    /** 输入编码不受支持时置位：直接透传，避免整条音频链路报错。 */
    @Volatile
    private var unsupported = false

    /** 每个声道每个频段保留两个 DF2T 状态。仅在音频线程访问。 */
    private var filterStates: Array<FloatArray> = emptyArray()

    /** 设置 10 段 dB 增益；数组长度可大于或小于 10。 */
    @Synchronized
    fun setBands(gainsDb: FloatArray) {
        val next = FloatArray(BAND_COUNT)
        val count = minOf(BAND_COUNT, gainsDb.size)
        for (i in 0 until count) {
            val gain = gainsDb[i]
            if (gain.isFinite()) {
                next[i] = gain.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            }
        }
        bandsDb = next
        hasGain = next.any { abs(it) >= GAIN_EPSILON }
        rebuildCoefficients(next)
    }

    fun setEnabled(enable: Boolean) {
        enabled = enable
    }

    override fun isActive(): Boolean = enabled && hasGain && !unsupported

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            unsupported = true
            channelCount = 0
            filterStates = emptyArray()
            return inputAudioFormat
        }
        unsupported = false
        channelCount = inputAudioFormat.channelCount
        sampleRate = inputAudioFormat.sampleRate
        filterStates = Array(channelCount) { FloatArray(BAND_COUNT * 2) }
        rebuildCoefficients(bandsDb)
        return inputAudioFormat
    }

    override fun onFlush() {
        for (state in filterStates) {
            state.fill(0f)
        }
    }

    override fun onReset() {
        filterStates = emptyArray()
        channelCount = 0
        sampleRate = 0
        unsupported = false
    }

    override fun queueInput(buffer: ByteBuffer) {
        val out = replaceOutputBuffer(buffer.remaining())
        buffer.order(ByteOrder.nativeOrder())
        out.order(ByteOrder.nativeOrder())
        if (unsupported || !enabled || !hasGain || channelCount <= 0 || filterStates.isEmpty()) {
            if (!enabled || !hasGain) {
                for (state in filterStates) {
                    state.fill(0f)
                }
            }
            out.put(buffer)
            return
        }
        val coeffs = coefficients
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            processFloat(buffer, out, coeffs)
        } else {
            processPcm16(buffer, out, coeffs)
        }
    }

    private fun processFloat(buffer: ByteBuffer, out: ByteBuffer, coeffs: Array<Biquad>) {
        val channels = channelCount
        val frameBytes = channels * 4
        val states = filterStates
        while (buffer.remaining() >= frameBytes) {
            for (channel in 0 until channels) {
                var sample = buffer.float
                val state = states[channel]
                for (band in 0 until BAND_COUNT) {
                    val c = coeffs[band]
                    val z1Index = band * 2
                    val z2Index = z1Index + 1
                    val y = c.b0 * sample + state[z1Index]
                    state[z1Index] = c.b1 * sample - c.a1 * y + state[z2Index]
                    state[z2Index] = c.b2 * sample - c.a2 * y
                    sample = y
                }
                out.putFloat(sample.coerceIn(-1f, 1f))
            }
        }
        while (buffer.hasRemaining()) {
            out.put(buffer.get())
        }
    }

    private fun processPcm16(buffer: ByteBuffer, out: ByteBuffer, coeffs: Array<Biquad>) {
        val channels = channelCount
        val frameBytes = channels * 2
        val states = filterStates
        while (buffer.remaining() >= frameBytes) {
            for (channel in 0 until channels) {
                var sample = buffer.short / 32768f
                val state = states[channel]
                for (band in 0 until BAND_COUNT) {
                    val c = coeffs[band]
                    val z1Index = band * 2
                    val z2Index = z1Index + 1
                    val y = c.b0 * sample + state[z1Index]
                    state[z1Index] = c.b1 * sample - c.a1 * y + state[z2Index]
                    state[z2Index] = c.b2 * sample - c.a2 * y
                    sample = y
                }
                out.putShort((sample.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
            }
        }
        while (buffer.hasRemaining()) {
            out.put(buffer.get())
        }
    }

    @Synchronized
    private fun rebuildCoefficients(gainsDb: FloatArray) {
        val rate = sampleRate
        coefficients = Array(BAND_COUNT) { index ->
            if (rate <= 0) IDENTITY else buildBiquad(FREQUENCIES_HZ[index], gainsDb[index], rate)
        }
    }

    private fun buildBiquad(frequencyHz: Float, gainDb: Float, rate: Int): Biquad {
        if (abs(gainDb) < GAIN_EPSILON || frequencyHz >= rate * 0.49f) {
            return IDENTITY
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * frequencyHz / rate
        val alpha = sin(w0) / (2.0 * Q)
        val cosW0 = cos(w0)
        val a0 = 1.0 + alpha / a
        val b0 = (1.0 + alpha * a) / a0
        val b1 = (-2.0 * cosW0) / a0
        val b2 = (1.0 - alpha * a) / a0
        val a1 = (-2.0 * cosW0) / a0
        val a2 = (1.0 - alpha / a) / a0
        return Biquad(
            b0 = b0.toFloat(),
            b1 = b1.toFloat(),
            b2 = b2.toFloat(),
            a1 = a1.toFloat(),
            a2 = a2.toFloat(),
        )
    }
}

