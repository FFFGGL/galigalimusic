package com.galigalimusic.whisper

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * whisper 模型下载 + 歌词文件缓存 + 识别编排的纯函数部分。
 */
object WhisperLocal {

    /**
     * 一个可选模型。[urls] 是镜像列表，按顺序尝试（国内优先 hf-mirror，失败回落官方）。
     * [sizeBytes] 用真实字节数，用于「下载进度 / 已下载判断 / 空间统计」。
     */
    data class Model(
        val name: String,
        val file: String,
        val urls: List<String>,
        val sizeBytes: Long,
        /** 展示名（设置页按钮文案） */
        val label: String,
        /** 一句话说明 */
        val note: String,
    ) {
        val url: String get() = urls.first()
        val sizeMb: Int get() = (sizeBytes / (1024 * 1024)).toInt()
    }

    private const val HF_MIRROR = "https://hf-mirror.com/ggerganov/whisper.cpp/resolve/main/"
    private const val HF_OFFICIAL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    private fun model(name: String, file: String, sizeBytes: Long, label: String, note: String) =
        Model(name, file, listOf(HF_MIRROR + file, HF_OFFICIAL + file), sizeBytes, label, note)

    /**
     * whisper.cpp 官方只发布 q5_1 量化（没有 q5_0），
     * 之前写 q5_0 会 404 —— 这是「模型下载失败 HTTP 404」的根因。
     */
    val BASE_Q5 = model(
        "base-q5_1", "ggml-base-q5_1.bin", 59_707_625L,
        "base-q5 · 57MB · 推荐",
        "57MB，比 base 快约 1.3 倍，中文精度几乎无损",
    )
    val BASE = model(
        "base", "ggml-base.bin", 147_951_465L,
        "base · 141MB · 准",
        "原始 fp16，最稳的基准，体积较大",
    )
    val SMALL_Q5 = model(
        "small-q5_1", "ggml-small-q5_1.bin", 190_085_487L,
        "small-q5 · 181MB · 最准",
        "精度最高，长句和人名更准，下载 181MB",
    )
    val TINY_Q5 = model(
        "tiny-q5_1", "ggml-tiny-q5_1.bin", 32_152_673L,
        "tiny-q5 · 31MB · 最省",
        "31MB，速度最快，准确率一般",
    )
    val TINY = model(
        "tiny", "ggml-tiny.bin", 77_691_713L,
        "tiny · 74MB · 快",
        "原始 fp16 tiny，比 tiny-q5 大但略准",
    )

    /** 设置页可选的模型清单（按推荐程度排序） */
    val ALL_MODELS = listOf(BASE_Q5, BASE, SMALL_Q5, TINY_Q5, TINY)

    /**
     * 识别模型选择（持久化到 prefs）。
     *
     * · tiny：78MB，快，但中文人名/术语错得多（实测「瞎子」识别成「虾子」）
     * · base：148MB，约 1.5 倍耗时，中文明显更准
     *
     * 默认 base —— 听书场景对准确率敏感，宁可多等一会儿。
     * 用户可在设置页切回 tiny 省空间。
     */
    private const val PREFS = "whisper_prefs"
    private const val KEY_MODEL = "model"

    /**
     * 中文初始提示词。
     *
     * whisper 的 initial_prompt 会影响解码倾向（不写进结果）：给一段「普通话、带标点」的
     * 样例后，中文有声书/歌词场景的标点恢复和专有名词命中率明显提升，断句也更接近朗读节奏。
     * 英文/其他语言不传提示词，避免把中文样例当成上下文污染。
     */
    const val INITIAL_PROMPT_ZH =
        "以下是一段普通话朗读，请用简体中文输出，保留标点，句末用句号。"

    fun currentModel(context: Context): Model {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, BASE_Q5.name)
        return ALL_MODELS.firstOrNull { it.name == name } ?: BASE_Q5
    }

    fun setModel(context: Context, model: Model) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODEL, model.name).apply()
    }

    /**
     * 语言设置。
     *
     * 默认 "zh"（不是 "auto"）：实测 "auto" 会让整段识别返回空
     * —— 每段独立调用 whisper_full 时，检测只看当前 30 秒，
     * 遇到片头音乐就会判成别的语言，中文内容被当外语过滤掉。
     * 用户在设置页可以改，但默认值必须稳。
     */
    fun currentLanguage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("language", "zh") ?: "zh"

    fun setLanguage(context: Context, lang: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("language", lang).apply()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun modelFile(context: Context, model: Model): File {
        val dir = File(context.getExternalFilesDir(null), "whisper")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, model.file)
    }

    /** 模型是否已完整下载（>=90% 真实体积；老版本按估算体积下的也算完整） */
    fun isModelReady(context: Context, model: Model): Boolean {
        val f = modelFile(context, model)
        return f.exists() && f.length() >= model.sizeBytes * 90 / 100
    }

    /** 已下载模型占用的字节数；未下载返回 0 */
    fun downloadedBytes(context: Context, model: Model): Long {
        val f = modelFile(context, model)
        return if (f.exists() && f.length() >= model.sizeBytes * 90 / 100) f.length() else 0L
    }

    /** 是否存在任何残留（含下载一半的 .part），用于「删除」按钮的可用判断 */
    fun hasAnyFile(context: Context, model: Model): Boolean {
        val f = modelFile(context, model)
        val part = File(f.parentFile, f.name + ".part")
        return f.exists() || part.exists()
    }

    /** 删除某个模型的全部文件（模型本体 + 未完成的 .part）。返回释放的字节数。 */
    fun deleteModel(context: Context, model: Model): Long {
        val f = modelFile(context, model)
        val part = File(f.parentFile, f.name + ".part")
        var freed = 0L
        if (part.exists()) { freed += part.length(); part.delete() }
        if (f.exists()) { freed += f.length(); f.delete() }
        return freed
    }

    /** 所有模型占用总字节数（含 .part） */
    fun totalUsedBytes(context: Context): Long {
        var total = 0L
        for (m in ALL_MODELS) {
            val f = modelFile(context, m)
            val part = File(f.parentFile, f.name + ".part")
            if (f.exists()) total += f.length()
            if (part.exists()) total += part.length()
        }
        return total
    }

    /**
     * 下载模型：依次尝试各镜像（hf-mirror → huggingface），任一成功即返回。
     * 流式写 .part，onProgress 0-100；支持 [isCancelled] 中途取消（会保留 .part 供续传语义下次覆盖）。
     */
    fun downloadModel(
        context: Context,
        model: Model,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit,
    ): File {
        val dest = modelFile(context, model)
        val tmp = File(dest.parentFile, dest.name + ".part")
        val errors = mutableListOf<String>()
        var lastError: Throwable? = null
        for ((idx, url) in model.urls.withIndex()) {
            try {
                return downloadFrom(url, tmp, dest, model, isCancelled, onProgress)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                lastError = t
                errors += "镜像${idx + 1}: ${t.message ?: t.javaClass.simpleName}"
                if (isCancelled()) throw kotlinx.coroutines.CancellationException("已取消")
            }
        }
        throw IllegalStateException("模型下载失败（${errors.joinToString("；")}）", lastError)
    }

    private fun downloadFrom(
        url: String,
        tmp: File,
        dest: File,
        model: Model,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit,
    ): File {
        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} @ $url")
            val body = resp.body ?: throw IllegalStateException("模型下载空响应")
            val total = body.contentLength()
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    var read: Int
                    var acc = 0L
                    while (input.read(buf).also { read = it } != -1) {
                        if (isCancelled()) {
                            throw kotlinx.coroutines.CancellationException("已取消下载")
                        }
                        output.write(buf, 0, read)
                        acc += read
                        if (total > 0) onProgress((acc * 100 / total).toInt())
                    }
                }
            }
        }
        // 真实体积的 90% 才算完整；不足则保留 .part 方便排查，但报错让上层提示重试
        if (tmp.length() < model.sizeBytes * 90 / 100) {
            throw IllegalStateException("下载不完整（${tmp.length() / 1024 / 1024}MB / ${model.sizeMb}MB）")
        }
        if (dest.exists()) dest.delete()
        tmp.renameTo(dest)
        return dest
    }

    // ===== 歌词文件缓存（按来源分离，避免互相覆盖） =====

    /** 歌词来源：B 站官方字幕 / 本地 whisper 识别 / 外部匹配（LRCLIB）/ 手工校正 */
    enum class LyricSource(val suffix: String) {
        BILI("bili"),
        WHISPER("whisper"),
        EXT("ext"),
        /** 手工校正后的整份歌词（优先于所有自动来源） */
        EDITED("edited"),
    }

    fun lyricCacheFile(context: Context, bvid: String, cid: Long, source: LyricSource): File {
        val dir = File(context.filesDir, "lyrics")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${bvid}_${cid}.${source.suffix}.lrc")
    }

    fun loadLyricCache(
        context: Context,
        bvid: String,
        cid: Long,
        source: LyricSource,
    ): List<com.galigalimusic.data.remote.BilibiliApi.LrcLine>? {
        val f = lyricCacheFile(context, bvid, cid, source)
        if (!f.exists()) return null
        return runCatching {
            f.readLines().filter { it.isNotBlank() }.mapNotNull { l ->
                val p = l.split("\t")
                val s = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                com.galigalimusic.data.remote.BilibiliApi.LrcLine(
                    startMs = s, endMs = p.getOrElse(1) { "0" }.toLongOrNull() ?: s,
                    text = p.getOrElse(2) { "" },
                )
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun saveLyricCache(
        context: Context,
        bvid: String,
        cid: Long,
        source: LyricSource,
        lines: List<com.galigalimusic.data.remote.BilibiliApi.LrcLine>,
    ) {
        runCatching {
            lyricCacheFile(context, bvid, cid, source).writeText(
                lines.joinToString("\n") { "${it.startMs}\t${it.endMs}\t${it.text}" }
            )
        }
    }

    /**
     * 按优先级取缓存：手工校正 > 官方字幕 > 本地识别 > 外部匹配。
     * 播放起播时用这个；用户手动切源时按 [LyricSource] 精确读取。
     */
    fun loadPreferredLyricCache(
        context: Context,
        bvid: String,
        cid: Long,
    ): Pair<List<com.galigalimusic.data.remote.BilibiliApi.LrcLine>, LyricSource>? {
        loadLyricCache(context, bvid, cid, LyricSource.EDITED)?.let { return it to LyricSource.EDITED }
        loadLyricCache(context, bvid, cid, LyricSource.BILI)?.let { return it to LyricSource.BILI }
        loadLyricCache(context, bvid, cid, LyricSource.WHISPER)?.let { return it to LyricSource.WHISPER }
        loadLyricCache(context, bvid, cid, LyricSource.EXT)?.let { return it to LyricSource.EXT }
        return null
    }

    /** 是否已有手工校正版 */
    fun hasEditedCache(context: Context, bvid: String, cid: Long): Boolean =
        lyricCacheFile(context, bvid, cid, LyricSource.EDITED).exists()

    /** 删掉手工校正版，回退到自动来源 */
    fun clearEditedCache(context: Context, bvid: String, cid: Long) {
        runCatching { lyricCacheFile(context, bvid, cid, LyricSource.EDITED).delete() }
    }

    /** 是否已经识别过（有 whisper 缓存） */
    fun hasWhisperCache(context: Context, bvid: String, cid: Long): Boolean =
        lyricCacheFile(context, bvid, cid, LyricSource.WHISPER).exists()

    /** 清掉 whisper 结果（让下次起播重新走官方字幕） */
    fun clearWhisperCache(context: Context, bvid: String, cid: Long) {
        runCatching { lyricCacheFile(context, bvid, cid, LyricSource.WHISPER).delete() }
    }

    /** 下载音频直链到本地（B 站 CDN 需要 Referer/UA，长直链会 403） */
    fun downloadAudio(url: String, dest: File, onProgress: (Int) -> Unit) {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
            .header("Referer", "https://www.bilibili.com/")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("音频下载失败 HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("音频下载空响应")
            val total = body.contentLength()
            val acc = java.util.concurrent.atomic.AtomicLong(0)
            body.byteStream().use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        acc.addAndGet(read.toLong())
                        if (total > 0) onProgress((acc.get() * 100 / total).toInt())
                    }
                }
            }
            // 关键：断流时 read() 会提前返回 -1，不校验就会把「半截文件」当完整文件用。
            // 而容器头里声明的时长仍是完整的，解码时会在数据末尾挂住（华为 CCodec 不回 EOS）。
            // 这里发现短了就重下一次，仍短则明确报错，别让用户等十来分钟才失败。
            if (total > 0 && acc.get() < total * 99 / 100) {
                dest.delete()
                val got = acc.get()
                val req2 = req.newBuilder().build()
                client.newCall(req2).execute().use { r2 ->
                    if (!r2.isSuccessful) throw IllegalStateException("音频下载失败 HTTP ${r2.code}")
                    val b2 = r2.body ?: throw IllegalStateException("音频下载空响应")
                    val t2 = b2.contentLength()
                    val a2 = java.util.concurrent.atomic.AtomicLong(0)
                    b2.byteStream().use { i2 ->
                        dest.outputStream().use { o2 ->
                            val buf2 = ByteArray(256 * 1024)
                            var rd: Int
                            while (i2.read(buf2).also { rd = it } != -1) {
                                o2.write(buf2, 0, rd)
                                a2.addAndGet(rd.toLong())
                                if (t2 > 0) onProgress((a2.get() * 100 / t2).toInt())
                            }
                        }
                    }
                    if (t2 > 0 && a2.get() < t2 * 99 / 100) {
                        throw IllegalStateException(
                            "音频下载不完整（$got/${total}B，重试后 ${a2.get()}/${t2}B），请检查网络后重试"
                        )
                    }
                }
            }
        }
    }

    /** 旧版单文件缓存（`${bvid}_${cid}.lrc`，不分来源）的清理与迁移 */
    private fun legacyLyricFile(context: Context, bvid: String, cid: Long): File =
        File(File(context.filesDir, "lyrics"), "${bvid}_${cid}.lrc")

    /**
     * 一次性迁移：旧的单一缓存无法区分是官方字幕还是 whisper 结果，
     * 保守起见直接删掉，让它重新按新逻辑拉取（宁可重下一次也不留错源数据）。
     */
    fun dropLegacyLyricCache(context: Context, bvid: String, cid: Long) {
        runCatching {
            val f = legacyLyricFile(context, bvid, cid)
            if (f.exists()) f.delete()
        }
    }

    /** 词级时间戳：一个字/词及其起止毫秒。 */
    data class WordTs(val startMs: Long, val endMs: Long, val text: String)

    /**
     * 解析 native 返回的 JSON → 歌词行（whisper t0/t1 已是 ms）。
     * 段内若带 tokens，会按「标点/停顿/字数」切成更细的子行，逐字歌词才不飘。
     */
    fun parseNativeJson(json: String): List<com.galigalimusic.data.remote.BilibiliApi.LrcLine> {
        val obj = JSONObject(json)
        obj.optString("error").takeIf { it.isNotEmpty() }?.let { throw IllegalStateException(it) }
        val segs = obj.getJSONArray("segments")
        val out = mutableListOf<com.galigalimusic.data.remote.BilibiliApi.LrcLine>()
        for (i in 0 until segs.length()) {
            val s = segs.getJSONObject(i)
            val text = s.optString("text").trim()
            if (text.isEmpty()) continue
            val t0 = s.optLong("t0")
            val t1 = s.optLong("t1")
            val refined = splitByTokens(s, t0, t1)
            if (refined.isEmpty()) {
                out.add(
                    com.galigalimusic.data.remote.BilibiliApi.LrcLine(
                        startMs = t0, endMs = t1, text = text,
                    )
                )
            } else {
                out.addAll(refined)
            }
        }
        return out
    }

    /** 单个 token 的最短可视时长：太短的会挤在一起，给个下限保证能看清 */
    private const val MIN_WORD_MS = 120L

    /** 一行最多多少字：超过就按标点切开，避免整段挤成一行 */
    private const val MAX_LINE_CHARS = 18

    /**
     * 用词级时间戳把一个段切成若干短行。
     *
     * 规则：
     * · 遇到中英文标点结尾 → 断行
     * · 一行超过 [MAX_LINE_CHARS] 字 → 断行
     * · token 时间戳缺失或乱序 → 放弃，回落到整段
     */
    private fun splitByTokens(
        seg: JSONObject,
        segT0: Long,
        segT1: Long,
    ): List<com.galigalimusic.data.remote.BilibiliApi.LrcLine> {
        val tokens = seg.optJSONArray("tokens") ?: return emptyList()
        if (tokens.length() == 0) return emptyList()

        val words = ArrayList<WordTs>(tokens.length())
        for (i in 0 until tokens.length()) {
            val o = tokens.getJSONObject(i)
            val t = o.optString("t")
            if (t.isEmpty()) continue
            val a = o.optLong("t0", -1L)
            val b = o.optLong("t1", -1L)
            if (a < 0L || b < a) continue
            words.add(WordTs(a, b, t))
        }
        if (words.size < 2) return emptyList()

        val out = ArrayList<com.galigalimusic.data.remote.BilibiliApi.LrcLine>()
        val buf = StringBuilder()
        var lineStart = words.first().startMs
        var lineEnd = lineStart

        fun flush() {
            val txt = buf.toString().trim()
            if (txt.isNotEmpty()) {
                out.add(
                    com.galigalimusic.data.remote.BilibiliApi.LrcLine(
                        startMs = lineStart,
                        endMs = lineEnd.coerceAtLeast(lineStart + MIN_WORD_MS),
                        text = txt,
                    )
                )
            }
            buf.setLength(0)
        }

        for (w in words) {
            if (buf.isEmpty()) lineStart = w.startMs
            buf.append(w.text)
            lineEnd = w.endMs
            val ch = w.text.lastOrNull()
            val isBreak = ch != null && ch in "，。！？；：、,.!?;:"
            if (isBreak || buf.length >= MAX_LINE_CHARS) flush()
        }
        flush()

        if (out.isEmpty()) return emptyList()
        val safeEnd = segT1.coerceAtLeast(segT0)
        return out.map {
            com.galigalimusic.data.remote.BilibiliApi.LrcLine(
                startMs = it.startMs.coerceIn(segT0, safeEnd),
                endMs = it.endMs.coerceIn(it.startMs.coerceAtLeast(segT0), safeEnd),
                text = it.text,
            )
        }
    }
}
