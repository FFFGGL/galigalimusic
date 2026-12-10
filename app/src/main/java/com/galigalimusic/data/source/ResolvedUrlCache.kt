package com.galigalimusic.data.source

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * 解析地址缓存：内存 + SharedPreferences JSON，默认 30 分钟过期。
 *
 * key 由 bvid、cid、qn 共同构成，避免同一 BV 的不同分 P 或音质串缓存。
 */
class ResolvedUrlCache(
    context: Context?,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(val url: String, val resolvedAt: Long)

    private val lock = Any()
    private val memory = mutableMapOf<String, Entry>()
    private val prefs: SharedPreferences? =
        context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var restored = false

    fun get(bvid: String, cid: Long, qn: Int?): String? = synchronized(lock) {
        restoreIfNeededLocked()
        val key = keyOf(bvid, cid, qn)
        val entry = memory[key] ?: return@synchronized null
        if (isExpired(entry.resolvedAt)) {
            memory.remove(key)
            persistLocked()
            return@synchronized null
        }
        entry.url
    }

    fun put(bvid: String, cid: Long, qn: Int?, url: String) {
        if (url.isBlank()) return
        synchronized(lock) {
            restoreIfNeededLocked()
            val now = clock()
            val iterator = memory.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next().value
                if (isExpired(entry.resolvedAt, now)) iterator.remove()
            }
            memory[keyOf(bvid, cid, qn)] = Entry(url, now)
            persistLocked()
        }
    }

    /** 解析失败或播放地址失效时调用。 */
    fun invalidate(bvid: String, cid: Long, qn: Int?) {
        synchronized(lock) {
            restoreIfNeededLocked()
            if (memory.remove(keyOf(bvid, cid, qn)) != null) persistLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            memory.clear()
            restored = true
            prefs?.edit()?.remove(KEY_ENTRIES)?.apply()
        }
    }

    private fun restoreIfNeededLocked() {
        if (restored) return
        restored = true
        val serialized = prefs?.getString(KEY_ENTRIES, null)
        if (serialized.isNullOrBlank()) return
        try {
            val root = JSONObject(serialized)
            val keys = root.keys()
            val now = clock()
            var changed = false
            while (keys.hasNext()) {
                val key = keys.next()
                val item = root.optJSONObject(key)
                val url = item?.optString("url").orEmpty()
                val resolvedAt = item?.optLong("resolvedAt", 0L) ?: 0L
                if (url.isBlank() || resolvedAt <= 0L || isExpired(resolvedAt, now)) {
                    changed = true
                    continue
                }
                memory[key] = Entry(url, resolvedAt)
            }
            if (changed) persistLocked()
        } catch (_: Exception) {
            memory.clear()
            prefs?.edit()?.remove(KEY_ENTRIES)?.apply()
        }
    }

    private fun persistLocked() {
        val preferences = prefs ?: return
        val root = JSONObject()
        for ((key, entry) in memory) {
            root.put(
                key,
                JSONObject()
                    .put("url", entry.url)
                    .put("resolvedAt", entry.resolvedAt),
            )
        }
        preferences.edit().putString(KEY_ENTRIES, root.toString()).apply()
    }

    private fun isExpired(resolvedAt: Long, now: Long = clock()): Boolean =
        now < resolvedAt || now - resolvedAt >= ttlMillis

    private fun keyOf(bvid: String, cid: Long, qn: Int?): String =
        "${bvid.length}:$bvid|$cid|${qn ?: "auto"}"

    companion object {
        const val DEFAULT_TTL_MILLIS: Long = 30L * 60L * 1000L
        private const val PREFS_NAME = "resolved_url_cache"
        private const val KEY_ENTRIES = "entries"
    }
}
