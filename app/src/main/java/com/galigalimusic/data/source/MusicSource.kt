package com.galigalimusic.data.source

import android.content.Context
import android.net.Uri
import com.galigalimusic.data.remote.BiliSession
import com.galigalimusic.data.remote.BilibiliApi
import com.galigalimusic.data.remote.ExternalSources
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * 统一音源接口。
 *
 * bvid 是业务主键：B 站为 BV 号；本地为 local:<path|content-uri|file-uri>；
 * AList 为 alist:<WebDAV 相对路径>。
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
        !LocalMusicSource.matches(bvid) && !AListMusicSource.matches(bvid)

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

/** AList 音源：把 alist:<相对路径> 拼到已配置的 WebDAV 根地址。 */
class AListMusicSource(
    private val contextProvider: () -> Context? = { SourceContext.current() },
) : MusicSource {
    override val id: String = "alist"
    override val label: String = "AList"

    override fun handles(bvid: String): Boolean = matches(bvid)

    override suspend fun resolve(bvid: String, cid: Long, qn: Int?): String {
        if (!handles(bvid)) return ""
        val path = when {
            bvid.startsWith(PREFIX) -> bvid.removePrefix(PREFIX)
            bvid.startsWith("ext:http://") || bvid.startsWith("ext:https://") -> bvid.removePrefix("ext:")
            else -> return ""
        }.trim()
        if (path.isEmpty()) return ""
        if (path.startsWith("http://") || path.startsWith("https://")) return path

        val context = contextProvider() ?: return ""
        if (!ExternalSources.isConfigured(context)) return ""

        val base = ExternalSources.davBase(context).trimEnd('/')
        if (base.isEmpty()) return ""
        val encodedPath = path.split('/').joinToString("/") { segment -> Uri.encode(segment) }
        return base + "/" + encodedPath.trimStart('/')
    }

    companion object {
        const val PREFIX: String = "alist:"

        fun matches(bvid: String): Boolean =
            bvid.startsWith(PREFIX) ||
                bvid.startsWith("ext:http://") ||
                bvid.startsWith("ext:https://")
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
