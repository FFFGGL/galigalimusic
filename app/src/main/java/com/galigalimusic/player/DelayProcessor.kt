package com.galigalimusic.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 简单 delay：delayMs 为延迟时间，mix 为湿声比例（0=干声，1=纯湿声），feedback 为反馈量。
 *
 * 支持 PCM Float 与 PCM 16-bit；最大延迟 3000 ms。处理器始终处于活动状态，
 * 通过 mix=0 或 delayMs=0 实现干声旁路，方便播放中实时调整。
 */
class DelayProcessor : BaseAudioProcessor() {

    companion object {
        const val MAX_DELAY_MS = 3_000
        private const val MAX_FEEDBACK = 0.95f
    }

    private data class Params(
        val delayMs: Int,
        val mix: Float,
        val feedback: Float,
    )

    @Volatile
    private var params = Params(0, 0f, 0f)

    @Volatile
    private var sampleRate = 0

    @Volatile
    private var channelCount = 0

    @Volatile
    private var unsupported = false

    private var maxFrames = 1
    private var writeFrame = 0
    private var ringBuffers: Array<FloatArray> = emptyArray()

    /** 设置 delay / mix / feedback；延迟单位 ms，mix 与 feedback 会裁剪到合法范围。 */
    fun setDelay(ms: Int, mix: Float, feedback: Float) {
        val safeMix = if (mix.isFinite()) mix.coerceIn(0f, 1f) else 0f
        val safeFeedback = if (feedback.isFinite()) feedback.coerceIn(0f, MAX_FEEDBACK) else 0f
        params = Params(ms.coerceIn(0, MAX_DELAY_MS), safeMix, safeFeedback)
    }

    /** 预置混响/回声参数；未知名称按 none 处理。 */
    fun setReverbPreset(preset: String) {
        when (preset.trim().lowercase(Locale.ROOT)) {
            "none", "off", "dry", "关闭", "无" -> setDelay(0, 0f, 0f)
            "small_room", "small", "room", "小房间" -> setDelay(40, 0.22f, 0.28f)
            "medium_room", "medium", "中房间" -> setDelay(80, 0.28f, 0.38f)
            "large_room", "large", "大房间" -> setDelay(130, 0.30f, 0.45f)
            "hall", "concert_hall", "大厅", "音乐厅" -> setDelay(200, 0.32f, 0.52f)
            "plate", "plate_reverb", "板式", "板混响" -> setDelay(90, 0.30f, 0.46f)
            "echo", "delay", "回声", "延迟" -> setDelay(300, 0.35f, 0.35f)
            else -> setDelay(0, 0f, 0f)
        }
    }

    override fun isActive(): Boolean {
        val current = params
        return !unsupported && current.delayMs > 0 && current.mix > 0f
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            unsupported = true
            channelCount = 0
            ringBuffers = emptyArray()
            return inputAudioFormat
        }
        unsupported = false
        channelCount = inputAudioFormat.channelCount
        sampleRate = inputAudioFormat.sampleRate
        maxFrames = ((sampleRate.toLong() * MAX_DELAY_MS) / 1_000L).toInt() + 1
        if (maxFrames < 2) maxFrames = 2
        writeFrame = 0
        ringBuffers = Array(channelCount) { FloatArray(maxFrames) }
        return inputAudioFormat
    }

    override fun onFlush() {
        for (buffer in ringBuffers) {
            buffer.fill(0f)
        }
        writeFrame = 0
    }

    override fun onReset() {
        ringBuffers = emptyArray()
        writeFrame = 0
        channelCount = 0
        sampleRate = 0
        unsupported = false
    }

    override fun queueInput(buffer: ByteBuffer) {
        val out = replaceOutputBuffer(buffer.remaining())
        buffer.order(ByteOrder.nativeOrder())
        out.order(ByteOrder.nativeOrder())
        if (unsupported || channelCount <= 0 || ringBuffers.isEmpty()) {
            out.put(buffer)
            return
        }
        val current = params
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            processFloat(buffer, out, current)
        } else {
            processPcm16(buffer, out, current)
        }
    }

    private fun processFloat(buffer: ByteBuffer, out: ByteBuffer, current: Params) {
        val channels = channelCount
        val frameBytes = channels * 4
        val delayFrames = delayFrames(current.delayMs)
        while (buffer.remaining() >= frameBytes) {
            val readFrame = readFrame(delayFrames)
            for (channel in 0 until channels) {
                val input = buffer.float
                val ring = ringBuffers[channel]
                val delayed = ring[readFrame]
                val output = input + (delayed - input) * current.mix
                ring[writeFrame] = (input + delayed * current.feedback).coerceIn(-1f, 1f)
                out.putFloat(output.coerceIn(-1f, 1f))
            }
            advanceWriteFrame()
        }
        while (buffer.hasRemaining()) {
            out.put(buffer.get())
        }
    }

    private fun processPcm16(buffer: ByteBuffer, out: ByteBuffer, current: Params) {
        val channels = channelCount
        val frameBytes = channels * 2
        val delayFrames = delayFrames(current.delayMs)
        while (buffer.remaining() >= frameBytes) {
            val readFrame = readFrame(delayFrames)
            for (channel in 0 until channels) {
                val input = buffer.short / 32768f
                val ring = ringBuffers[channel]
                val delayed = ring[readFrame]
                val output = input + (delayed - input) * current.mix
                ring[writeFrame] = (input + delayed * current.feedback).coerceIn(-1f, 1f)
                out.putShort((output.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
            }
            advanceWriteFrame()
        }
        while (buffer.hasRemaining()) {
            out.put(buffer.get())
        }
    }

    private fun delayFrames(delayMs: Int): Int {
        if (delayMs <= 0) return 1
        val frames = ((sampleRate.toLong() * delayMs) / 1_000L).toInt()
        return frames.coerceIn(1, maxFrames - 1)
    }

    private fun readFrame(delayFrames: Int): Int =
        if (writeFrame >= delayFrames) writeFrame - delayFrames else writeFrame + maxFrames - delayFrames

    private fun advanceWriteFrame() {
        writeFrame++
        if (writeFrame >= maxFrames) writeFrame = 0
    }
}
