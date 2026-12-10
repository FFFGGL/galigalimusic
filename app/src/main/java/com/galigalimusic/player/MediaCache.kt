package com.galigalimusic.player

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import java.io.File

/**
 * 流媒体与下载共用的 SimpleCache。
 *
 * 在线播放：AudioCacheDataSourceFactory 把 streamed 数据写入本缓存（边播边存）。
 * 离线下载：DownloadService 以 customCacheKey=bvid|cid 写入同一缓存。
 *
 * F-07：淘汰策略为 2GB 上限的 LRU（替换原 NoOpCacheEvictor 的“只增不减”）。
 * 保留已下载内容策略：已完成下载的缓存键（[protectedKeys]，由 Downloads.refresh 维护）
 * 不参与 LRU 淘汰；仅当可淘汰内容清空后仍超上限时允许超出（即已下载内容永不被动删除）。
 * 主动“删除下载”仍走 [clearNonDownloaded] / Downloads.remove 的显式清理路径。
 */
object MediaCache {

    /** LRU 上限 2GB；受保护的已下载内容不被淘汰，故实际占用可能高于上限 */
    private const val MAX_CACHE_BYTES = 2L * 1024 * 1024 * 1024

    @Volatile
    private var cache: SimpleCache? = null

    @Volatile
    private var databaseProvider: StandaloneDatabaseProvider? = null

    /** 已完成下载的缓存键集合（LRU 保护集），由 Downloads.refresh 在索引变化时更新 */
    @Volatile
    var protectedKeys: Set<String> = emptySet()

    fun get(context: Context): SimpleCache {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val appContext = context.applicationContext
            val dir = File(appContext.filesDir, "media_cache")
            val db = StandaloneDatabaseProvider(appContext)
            databaseProvider = db
            // F-07：有上限的 LRU + 已下载保护，避免缓存无限增长，同时保证离线内容不被淘汰
            val simple = SimpleCache(dir, ProtectedLruEvictor(MAX_CACHE_BYTES), db)
            cache = simple
            return simple
        }
    }

    /** 播放缓存占用（字节）。 */
    fun usageBytes(context: Context): Long {
        val c = get(context)
        var total = 0L
        for (key in c.keys) for (span in c.getCachedSpans(key)) total += span.length
        return total
    }

    /** 从 0 开始首尾相接的连续缓存字节数；遇到空档即停止。 */
    fun contiguousBytesFromZero(c: SimpleCache, key: String): Long {
        var expected = 0L
        for (span in c.getCachedSpans(key).sortedBy { it.position }) {
            if (span.isCached && span.position == expected) expected += span.length else break
        }
        return expected
    }

    /** 把从 0 开始的连续缓存字节导出到文件；返回导出字节数。 */
    fun exportToFile(c: SimpleCache, key: String, dest: java.io.File): Long {
        val spans = c.getCachedSpans(key).sortedBy { it.position }
        if (spans.isEmpty()) return 0L
        var total = 0L
        var expected = 0L
        dest.outputStream().use { out ->
            for (span in spans) {
                if (span.position != expected) break
                val file = span.file ?: break
                file.inputStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    var remaining = span.length
                    while (remaining > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                        remaining -= n
                    }
                }
                expected += span.length
            }
        }
        return total
    }

    /** 已完整下载的缓存键集合（customCacheKey == request.id，见 Downloads.start）。 */
    fun completedKeys(context: Context): Set<String> {
        val keys = mutableSetOf<String>()
        Downloads.get(context).downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) {
                val d = cursor.download
                if (d.state == Download.STATE_COMPLETED) keys.add(d.request.id)
            }
        }
        return keys
    }

    /**
     * 清理“非下载”缓存（试听/在线播放残留），保留已完整下载的内容。
     * 用于“清除试听缓存”：SimpleCache 与下载共库，不能整目录删。
     */
    fun clearNonDownloaded(context: Context): Long {
        val simple = get(context)
        val keep = completedKeys(context)
        var freed = 0L
        // 快照键集合，避免遍历中修改
        val keys = simple.keys.toList()
        for (key in keys) {
            if (key in keep) continue
            val spans = simple.getCachedSpans(key).toList()
            for (span in spans) {
                freed += span.length
                simple.removeSpan(span)
            }
        }
        return freed
    }

    /**
     * 有上限的 LRU 淘汰器，但跳过受保护键（已完成下载）。
     *
     * 以 "key:position" 标识 span，不依赖 CacheSpan 的 equals 语义；
     * 全部回调都在 SimpleCache 锁内执行，这里只读 volatile 的 [protectedKeys]，
     * 不在回调之外触碰 Cache，避免锁顺序死锁。
     */
    private class ProtectedLruEvictor(private val maxBytes: Long) : CacheEvictor {
        /** accessOrder=true：迭代顺序即 LRU（最久未使用在前） */
        private val lru = LinkedHashMap<String, CacheSpan>(16, 0.75f, true)
        private var totalBytes = 0L

        override fun onCacheInitialized() {}

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            val protectedNow = protectedKeys
            // 新完成的下载：把其已缓存 span 移出可淘汰集合
            val sweep = lru.entries.iterator()
            while (sweep.hasNext()) {
                if (sweep.next().value.key in protectedNow) sweep.remove()
            }
            val incoming = if (length > 0) length else 0L
            while (totalBytes + incoming > maxBytes) {
                val iter = lru.entries.iterator()
                if (!iter.hasNext()) break // 只剩受保护的已下载内容：保留，允许超上限
                val oldest = iter.next()
                iter.remove()
                // totalBytes 由 onSpanRemoved 回调扣减；span 被锁定移除失败时也已离开 lru，循环仍推进
                cache.removeSpan(oldest.value)
            }
        }

        override fun requiresCacheSpanTouches(): Boolean = true

        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            totalBytes += span.length
            if (span.key !in protectedKeys) lru[span.key + ":" + span.position] = span
        }

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            totalBytes -= span.length
            lru.remove(span.key + ":" + span.position)
        }

        override fun onSpanTouched(cache: Cache, from: CacheSpan, to: CacheSpan) {
            lru.remove(from.key + ":" + from.position)
            if (to.key !in protectedKeys) lru[to.key + ":" + to.position] = to
        }
    }
}
