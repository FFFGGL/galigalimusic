package com.galigalimusic.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 真实波形峰值缓存。
 *
 * 从音频文件解码 PCM，按时间等分成 [BUCKETS] 个桶，每桶取峰值（归一化到 0..1），
 * 存成 JSON 落盘；同一曲目第二次打开直接读缓存，不再重复解码。
 *
 * 数据来源优先级：
 * 1) 已下载/已缓存的连续音频段（MediaCache.exportToFile 导出成临时文件）
 * 2) 本地/网盘文件（ext: 直连 uri 对应的实际文件路径）
 *
 * 只有缓存覆盖了「足够长」的部分才计算，避免算出一段残缺波形。
 */
object WaveformStore {

    private const val TAG = "WaveformStore"

    /** 波形桶数：和 UI 的柱子数量对齐，多了没必要，少了不够细 */
    const val BUCKETS = 140

    private val mem = ConcurrentHashMap<String, FloatArray>()

    private fun cacheFile(context: Context, key: String): File {
        val dir = File(context.filesDir, "waveforms")
        if (!dir.exists()) dir.mkdirs()
        // key 里可能有 | / : 等字符，做一个安全文件名
        val safe = key.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }
            .joinToString("").take(120)
        return File(dir, safe + ".json")
    }

    /** 读缓存（内存 → 磁盘）；没有则 null */
    fun cached(context: Context, key: String): FloatArray? {
        mem[key]?.let { return it }
        val f = cacheFile(context, key)
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText())
            val out = FloatArray(arr.length()) { arr.getDouble(it).toFloat() }
            if (out.size == BUCKETS) {
                mem[key] = out
                out
            } else null
        }.getOrNull()
    }

    private fun save(context: Context, key: String, peaks: FloatArray) {
        mem[key] = peaks
        runCatching {
            val arr = JSONArray()
            for (p in peaks) arr.put(p.toDouble())
            cacheFile(context, key).writeText(arr.toString())
        }
    }

    /**
     * 从本地音频文件解码并计算峰值。耗时操作，必须在 IO 线程调用。
     * 返回 null 表示解码失败（格式不支持 / 文件损坏 / 无音频轨）。
     */
    fun computeFromFile(context: Context, key: String, file: File): FloatArray? {
        cached(context, key)?.let { return it }
        if (!file.exists() || file.length() < 4096) return null
        val peaks = runCatching { decodePeaks(file) }.getOrElse {
            Log.w(TAG, "decode failed for $key: ${it.message}")
            null
        } ?: return null
        save(context, key, peaks)
        return peaks
    }

    /** 从缓存连续段导出后计算；[minBytes] 用于判断缓存是否够长 */
    fun computeFromCache(
        context: Context,
        key: String,
        minBytes: Long,
    ): FloatArray? {
        cached(context, key)?.let { return it }
        val cache = MediaCache.get(context)
        val contiguous = MediaCache.contiguousBytesFromZero(cache, key)
        Log.i(TAG, "computeFromCache key=$key contiguous=$contiguous minBytes=$minBytes")
        if (contiguous < minBytes.coerceAtLeast(64 * 1024)) return null
        val tmp = File(context.cacheDir, "wf_" + key.hashCode() + ".bin")
        return try {
            val exported = MediaCache.exportToFile(cache, key, tmp)
            if (exported < 64 * 1024) return null
            val peaks = runCatching { decodePeaks(tmp) }.getOrNull() ?: return null
            save(context, key, peaks)
            peaks
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 解码整段音频 → 等分桶峰值（单声道混音，归一化） */
    private fun decodePeaks(file: File): FloatArray? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIdx = i; format = f; break
                }
            }
            if (trackIdx < 0 || format == null) return null
            extractor.selectTrack(trackIdx)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION))
                format.getLong(MediaFormat.KEY_DURATION) else 0L

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // 流式分桶：按「已解出的样本序号 / 预计总样本数」直接落到对应桶，
            // 不保存整段 PCM（长音频动辄几百 MB float，必然 OOM）。
            val buckets = FloatArray(BUCKETS)
            val estTotalSamples = if (durationUs > 0)
                (durationUs.toDouble() / 1_000_000.0 * sampleRate).toLong().coerceAtLeast(1L)
            else 0L
            var writtenSamples = 0L

            fun feedSample(v: Float, idx: Long) {
                val b = if (estTotalSamples > 0) {
                    (idx.toDouble() / estTotalSamples * BUCKETS).toInt().coerceIn(0, BUCKETS - 1)
                } else 0
                if (b in buckets.indices && v > buckets[b]) buckets[b] = v
            }

            // 超长音频（3 小时以上）截断，避免个别用户导入的长录音把后台解码拖太久
            val maxSamples = 3L * 3600L * sampleRate

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idle = 0

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx >= 0 -> {
                        idle = 0
                        if (info.size > 0) {
                            val buf = codec.getOutputBuffer(outIdx)!!
                            buf.order(ByteOrder.LITTLE_ENDIAN)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            // 16bit PCM：每 2 字节一个样本
                            val shorts = info.size / 2
                            val shortBuf = buf.asShortBuffer()
                            var i = 0
                            while (i < shorts) {
                                var sum = 0f
                                var c = 0
                                while (c < channels && i + c < shorts) {
                                    sum += shortBuf.get(i + c) / 32768f
                                    c++
                                }
                                feedSample(abs(sum / channels), writtenSamples)
                                writtenSamples++
                                i += channels
                            }
                            if (writtenSamples >= maxSamples) outputDone = true
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    else -> {
                        idle++
                        if (idle > 200) break
                    }
                }
            }
            codec.stop(); codec.release()
            extractor.release()

            if (writtenSamples < BUCKETS.toLong()) return null

            val out = buckets
            // 归一化：以 95 分位为基准，避免个别爆音把整体压扁
            val sorted = out.sortedArray()
            val ref = sorted[(sorted.size * 0.95f).toInt().coerceIn(0, sorted.size - 1)]
                .coerceAtLeast(0.02f)
            for (b in out.indices) out[b] = (out[b] / ref).coerceIn(0.06f, 1f)
            Log.i(TAG, "peaks computed: file=${file.name} frames=$writtenSamples sr=$sampleRate dur=$durationUs")
            return out
        } catch (t: Throwable) {
            runCatching { extractor.release() }
            Log.w(TAG, "decodePeaks error: ${t.message}")
            return null
        }
    }
}
