package com.galigalimusic.data.repository

import com.galigalimusic.data.local.AppDatabase
import com.galigalimusic.data.local.HistoryEntity
import com.galigalimusic.data.remote.BilibiliApi
import com.galigalimusic.data.source.ResolvedUrlCache
import com.galigalimusic.data.source.SourceContext
import com.galigalimusic.data.source.SourceRegistry

class MusicRepository(private val db: AppDatabase) {

    /** 解析结果：播放直链 + cid（歌词接口需要） */
    data class ResolvedTrack(val url: String, val cid: Long)

    private val resolvedUrlCache = ResolvedUrlCache(SourceContext.current())
    private val sourceRegistry = SourceRegistry()

    suspend fun search(keyword: String) = BilibiliApi.searchVideos(keyword)

    /**
     * 取指定分P（bvid+cid）的音频直链，并把该分P 写入历史。
     * cid 维度入库 ⇒ 同一 BV 的不同分P 进度互相独立。
     */
    suspend fun resolveAndRecord(
        bvid: String,
        cid: Long,
        title: String,
        author: String,
        coverUrl: String,
        durationSec: Int,
        qn: Int? = null,
    ): ResolvedTrack {
        val url = resolveWithCache(bvid, cid, qn)
        // 保留累计收听时长与续播位置：upsert 是 REPLACE 语义，直接覆盖会把统计清零
        val prev = db.historyDao().getByKey(bvid, cid)
        db.historyDao().upsert(
            HistoryEntity(
                bvid = bvid,
                cid = cid,
                title = title,
                author = author,
                coverUrl = coverUrl,
                durationSec = durationSec,
                listenedSec = prev?.listenedSec ?: 0L,
                resumePositionMs = prev?.resumePositionMs ?: 0L,
            )
        )
        return ResolvedTrack(url, cid)
    }

    private suspend fun resolveWithCache(bvid: String, cid: Long, qn: Int?): String {
        resolvedUrlCache.get(bvid, cid, qn)?.let { return it }

        var url = sourceRegistry.resolveWithFallback(bvid, cid, qn)
        if (url.isBlank()) {
            // 失败先失效旧缓存，再重试整条降级链。
            resolvedUrlCache.invalidate(bvid, cid, qn)
            url = sourceRegistry.resolveWithFallback(bvid, cid, qn)
        }

        if (url.isNotBlank()) {
            resolvedUrlCache.put(bvid, cid, qn, url)
        } else {
            resolvedUrlCache.invalidate(bvid, cid, qn)
        }
        return url
    }

    /** 让某个曲目的解析缓存失效：直链被 CDN 断流或过期时，重新解析才能拿到新地址。 */
    fun invalidateResolved(bvid: String, cid: Long) {
        runCatching {
            resolvedUrlCache.invalidate(bvid, cid, null)
            resolvedUrlCache.invalidate(bvid, cid, 64)
            resolvedUrlCache.invalidate(bvid, cid, 32)
        }
    }

    fun history() = db.historyDao().observeHistory()

    /** 外部音源（本地/AList）直接写历史，不走 B 站解析 */
    suspend fun upsertHistory(entity: HistoryEntity) = db.historyDao().upsert(entity)

    suspend fun clearHistory() = db.historyDao().clear()

    /** 累加收听秒数（播放心跳定期刷入） */
    suspend fun addListenTime(bvid: String, cid: Long, deltaSec: Long) =
        db.historyDao().addListenTime(bvid, cid, deltaSec, System.currentTimeMillis())

    /** 续播位置刷入（播放心跳定期调用） */
    suspend fun saveResumePosition(bvid: String, cid: Long, positionMs: Long) =
        db.historyDao().saveResumePosition(bvid, cid, positionMs)

    /** 续播位置归零（自然播完时） */
    suspend fun clearResumePosition(bvid: String, cid: Long) =
        db.historyDao().clearResumePosition(bvid, cid)

    suspend fun deleteHistoryOne(bvid: String, cid: Long) = db.historyDao().deleteOne(bvid, cid)

    suspend fun getHistoryKey(bvid: String, cid: Long) = db.historyDao().getByKey(bvid, cid)

    /** 该视频最近听过的一集（追更列表续播用） */
    suspend fun getHistoryLatestForBvid(bvid: String) =
        db.historyDao().getByBvid(bvid)
}
