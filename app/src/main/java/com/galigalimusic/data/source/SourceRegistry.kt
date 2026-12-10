package com.galigalimusic.data.source

import kotlinx.coroutines.CancellationException

/**
 * 音源注册表。命中 handles 的音源优先，其余音源作为降级候选。
 */
class SourceRegistry(
    initialSources: List<MusicSource> = defaultSources(),
) {
    private val lock = Any()
    private val sources = initialSources.toMutableList()

    /** 注册或按 id 替换音源；替换不会改变其他音源的相对顺序。 */
    fun register(source: MusicSource) {
        synchronized(lock) {
            val index = sources.indexOfFirst { it.id == source.id }
            if (index >= 0) {
                sources[index] = source
            } else {
                sources += source
            }
        }
    }

    fun snapshot(): List<MusicSource> = synchronized(lock) { sources.toList() }

    /** 依次尝试首选音源和降级音源；全部失败时返回空串。 */
    suspend fun resolveWithFallback(bvid: String, cid: Long, qn: Int?): String {
        val all = snapshot()
        val (preferred, fallback) = all.partition { it.handles(bvid) }
        for (source in preferred + fallback) {
            try {
                val url = source.resolve(bvid, cid, qn)
                if (url.isNotBlank()) return url
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 当前音源失败，继续降级。
            }
        }
        return ""
    }

    companion object {
        fun defaultSources(): List<MusicSource> = listOf(
            LocalMusicSource(),
            DirectUrlMusicSource(),
            BiliMusicSource(),
        )
    }
}
