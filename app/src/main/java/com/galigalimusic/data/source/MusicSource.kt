package com.galigalimusic.data.source

import android.content.Context
import android.net.Uri
import com.galigalimusic.data.remote.BiliSession
import com.galigalimusic.data.remote.BilibiliApi
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * 统一音源接口。
 *
 * bvid 是业务主键：B 站为 BV 号；本地为 local:<path|content-uri|file-uri>。
 */
interface MusicSource {
    val id: String
    val label: String

    /** 返回可直接交给 Media3 的播放地址；无法解析时返回空串。 */
    suspend fun resolve(bvid: String, cid: Long, qn: Int?): String

    /** 当前音源是否声明处理该 bvid。 */
    fun handles(bvid: String): Boolean
}

/** B 站音源：包装 BilibiliApi.getAudioUrl，并按请求 qn -> 64 -> 32 降级。 */
class BiliMusicSource : MusicSource {
    override val id: String = "bili"
    override val label: String = "Bilibili"

    override fun handles(bvid: String): Boolean =
        !LocalMusicSource.matches(bvid)

    override suspend fun resolve(bvid: String, cid: Long, qn: Int?): String {
        if (!handles(bvid)) return ""
        val qualities = listOf(qn, 64, 32).distinct()
        for (quality in qualities) {
            try {
                val url = BilibiliApi.getAudioUrl(bvid, cid, quality)
                if (url.isNotBlank()) return url
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 当前档位失败，继续尝试下一档。
            }
        }
        return ""
    }
}

/** 本地音源：接受 local: 前缀，也兼容直接传入 content:// 或 file://。 */
class LocalMusicSource : MusicSource {
    override val id: String = "local"
    override val label: String = "本地"

    override fun handles(bvid: String): Boolean = matches(bvid)

    override suspend fun resolve(bvid: String, cid: Long, qn: Int?): String {
        val raw = when {
            bvid.startsWith(PREFIX) -> bvid.removePrefix(PREFIX)
            bvid.startsWith("ext:") -> bvid.removePrefix("ext:")
            bvid.startsWith("content://") || bvid.startsWith("file://") -> bvid
            else -> return ""
        }.trim()
        if (raw.isEmpty()) return ""

        val uri = Uri.parse(raw)
        if (uri.scheme == "content" || uri.scheme == "file") return raw

        val file = File(raw)
        return if (file.isFile) Uri.fromFile(file).toString() else ""
    }

    companion object {
        const val PREFIX: String = "local:"

        fun matches(bvid: String): Boolean =
            bvid.startsWith(PREFIX) ||
                bvid.startsWith("ext:content://") ||
                bvid.startsWith("ext:file://") ||
                bvid.startsWith("content://") ||
                bvid.startsWith("file://")
    }
}

/** 直链音源：直接播放 ext:http(s):// 形式的绝对地址（外部歌单导入的直链）。 */
class DirectUrlMusicSource : MusicSource {
    override val id: String = "direct"
    override val label: String = "直链"

    override fun handles(bvid: String): Boolean = matches(bvid)

    override suspend fun resolve(bvid: String, cid: Long, qn: Int?): String {
        if (!handles(bvid)) return ""
        return bvid.removePrefix("ext:").trim()
    }

    companion object {
        fun matches(bvid: String): Boolean =
            bvid.startsWith("ext:http://") || bvid.startsWith("ext:https://")
    }
}

/** 兼容现有 MusicRepository(db) 构造方式的应用 Context 提供器。 */
internal object SourceContext {
    fun current(): Context? {
        // BiliSession 在 MainActivity 构造仓库前已 init，优先从其字段取应用 Context。
        val sessionContext = runCatching {
            BiliSession::class.java.declaredFields
                .firstOrNull { Context::class.java.isAssignableFrom(it.type) }
                ?.apply { isAccessible = true }
                ?.get(BiliSession) as? Context
        }.getOrNull()
        if (sessionContext != null) return sessionContext.applicationContext

        return runCatching {
            Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication")
                .invoke(null) as? Context
        }.getOrNull()?.applicationContext
    }
}
