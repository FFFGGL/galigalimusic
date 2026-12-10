package com.galigalimusic.data.remote

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * B 站播放页轻互动：评论、弹幕与点赞/收藏/投币。
 *
 * 读接口可匿名访问；三连写接口复用 [BiliSession] 的 Cookie，并强制携带 bili_jct。
 * 失败统一抛 [IllegalStateException]，由调用方把 message 展示给用户。
 */
object BilibiliSocial {

    private const val PAGE_SIZE = 20
    private const val MAX_DANMAKU = 4000
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    private const val REFERER = "https://www.bilibili.com"

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .cookieJar(BiliSession.jar)
        .build()

    data class Comment(
        val id: Long,
        val user: String,
        val avatar: String,
        val message: String,
        val like: Int,
        val timeSec: Long,
        val replyCount: Int,
    )

    data class CommentPage(
        val page: Int,
        val total: Int,
        val items: List<Comment>,
        val hasMore: Boolean,
    )

    data class DanmakuItem(
        val timeMs: Long,
        val text: String,
        val mode: Int,
        val color: Int,
    )

    /** 通过 BV 号解析评论区/三连所需的 aid。 */
    suspend fun resolveAid(bvid: String): Long = withContext(Dispatchers.IO) {
        val clean = bvid.trim()
        require(clean.isNotEmpty() && !clean.startsWith("ext:")) { "不是有效的 B 站视频" }
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val json = executeJson(
            getRequest("https://api.bilibili.com/x/web-interface/view?bvid=$encoded")
        )
        val aid = json.optJSONObject("data")?.optLong("aid", 0L) ?: 0L
        if (aid <= 0L) throw IllegalStateException("无法解析该视频的 aid")
        aid
    }

    /**
     * 评论列表。使用兼容接口 /x/v2/reply（type=1，pn 从 1 开始），
     * 返回评论正文、用户、头像、点赞数与回复数。
     */
    suspend fun comments(aid: Long, page: Int = 1): CommentPage = withContext(Dispatchers.IO) {
        require(aid > 0L) { "aid 无效" }
        val safePage = page.coerceAtLeast(1)
        val json = executeJson(
            getRequest(
                "https://api.bilibili.com/x/v2/reply?type=1&oid=$aid&pn=$safePage" +
                    "&ps=$PAGE_SIZE&sort=2&nohot=0"
            )
        )
        val data = json.optJSONObject("data")
        val items = parseReplies(data?.optJSONArray("replies"))
        val pageObj = data?.optJSONObject("page")
        val total = pageObj?.optInt("count", 0) ?: items.size
        val hasMore = pageObj?.let { safePage * PAGE_SIZE < total } ?: (items.size >= PAGE_SIZE)
        CommentPage(page = safePage, total = total, items = items, hasMore = hasMore)
    }

    /**
     * 评论子回复（楼中楼）。/x/v2/reply/reply，type=1，root=根评论 rpid，pn 从 1 开始。
     * 返回结构与 [comments] 一致，复用同一套解析。
     */
    suspend fun replies(aid: Long, rootId: Long, page: Int = 1): CommentPage = withContext(Dispatchers.IO) {
        require(aid > 0L) { "aid 无效" }
        require(rootId > 0L) { "rootId 无效" }
        val safePage = page.coerceAtLeast(1)
        val json = executeJson(
            getRequest(
                "https://api.bilibili.com/x/v2/reply/reply?type=1&oid=$aid&root=$rootId&pn=$safePage" +
                    "&ps=$PAGE_SIZE"
            )
        )
        val data = json.optJSONObject("data")
        val items = parseReplies(data?.optJSONArray("replies"))
        val pageObj = data?.optJSONObject("page")
        val total = pageObj?.optInt("count", 0) ?: items.size
        val hasMore = pageObj?.let { safePage * PAGE_SIZE < total } ?: (items.size >= PAGE_SIZE)
        CommentPage(page = safePage, total = total, items = items, hasMore = hasMore)
    }

    /** 把 replies 数组解析为 [Comment] 列表；正文为空的条目跳过。 */
    private fun parseReplies(replies: JSONArray?): List<Comment> = buildList {
        if (replies == null) return@buildList
        for (i in 0 until replies.length()) {
            val reply = replies.optJSONObject(i) ?: continue
            val member = reply.optJSONObject("member")
            val content = reply.optJSONObject("content")
            val message = content?.optString("message").orEmpty().trim()
            if (message.isEmpty()) continue
            add(
                Comment(
                    id = reply.optLong("rpid", 0L),
                    user = member?.optString("uname").orEmpty().ifBlank { "B 站用户" },
                    avatar = normalizeUrl(member?.optString("avatar").orEmpty()),
                    message = message,
                    like = reply.optInt("like", 0),
                    timeSec = reply.optLong("ctime", 0L),
                    replyCount = reply.optInt("rcount", 0),
                )
            )
        }
    }

    /** 拉取并解析 comment.bilibili.com/{cid}.xml，时间统一转为毫秒。 */
    suspend fun danmaku(cid: Long): List<DanmakuItem> = withContext(Dispatchers.IO) {
        require(cid > 0L) { "cid 无效" }
        val request = getRequest("https://comment.bilibili.com/$cid.xml")
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("弹幕请求失败：HTTP ${response.code}")
            }
            // B 站弹幕接口有两种坑：
            // 1) 老接口返回裸 deflate 字节且不带 Content-Encoding，OkHttp 不会自动解压；
            // 2) XML 里常有未转义实体，XmlPullParser 会抛 "unterminated entity ref"。
            // 所以这里先按字节取回，解压后再用正则逐条抽取 <d p="...">text</d>。
            val bytes = response.body?.bytes() ?: throw IllegalStateException("弹幕响应为空")
            val raw = decodeDanmakuBytes(bytes)
            val result = ArrayList<DanmakuItem>(256)
            val regex = Regex("<d p=\"([^\"]*)\"[^>]*>(.*?)</d>", setOf(RegexOption.DOT_MATCHES_ALL))
            for (match in regex.findAll(raw)) {
                if (result.size >= MAX_DANMAKU) break
                val parts = match.groupValues[1].split(',')
                val timeMs = ((parts.getOrNull(0)?.toDoubleOrNull() ?: 0.0) * 1000.0).toLong()
                val mode = parts.getOrNull(1)?.toIntOrNull() ?: 1
                val color = parts.getOrNull(3)?.toIntOrNull() ?: 0xFFFFFF
                val text = decodeEntities(match.groupValues[2]).trim()
                if (text.isNotEmpty()) {
                    result += DanmakuItem(timeMs = timeMs, text = text, mode = mode, color = color)
                }
            }
            result
        }
    }

    /** 弹幕响应可能是 raw deflate（无 zlib 头），也可能是明文 XML；逐个尝试。 */
    private fun decodeDanmakuBytes(bytes: ByteArray): String {
        val plain = String(bytes, Charsets.UTF_8)
        if (plain.contains("<d p=")) return plain
        for (nowrap in booleanArrayOf(true, false)) {
            val inflated = runCatching {
                java.util.zip.InflaterInputStream(
                    java.io.ByteArrayInputStream(bytes),
                    java.util.zip.Inflater(nowrap),
                ).use { String(it.readBytes(), Charsets.UTF_8) }
            }.getOrNull()
            if (inflated != null && inflated.contains("<d p=")) return inflated
        }
        return plain
    }

    /** 还原弹幕文本里的 XML 实体（未转义时直接保留原文）。 */
    private fun decodeEntities(input: String): String {
        if (!input.contains('&')) return input
        return input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    /** 点赞；重复点赞由服务端返回业务错误。 */
    suspend fun like(aid: Long) = withContext(Dispatchers.IO) {
        val csrf = requireCsrf()
        val form = FormBody.Builder()
            .add("aid", aid.toString())
            .add("like", "1")
            .add("csrf", csrf)
            .build()
        executeJson(postRequest("https://api.bilibili.com/x/web-interface/archive/like", form))
        Unit
    }

    /** 收藏到当前账号的默认收藏夹（找不到时使用第一个收藏夹）。 */
    suspend fun fav(aid: Long) {
        require(aid > 0L) { "aid 无效" }
        val csrf = requireCsrf()
        val mid = BiliSession.mid.value.toLongOrNull()
            ?: throw IllegalStateException("登录态缺少用户 ID，请重新登录")
        val folders = BilibiliApi.getFavFolders(mid)
        val folder = folders.firstOrNull { it.title.contains("默认") } ?: folders.firstOrNull()
            ?: throw IllegalStateException("当前账号没有可用收藏夹")
        val form = FormBody.Builder()
            .add("rid", aid.toString())
            .add("type", "2")
            .add("add_media_ids", folder.id.toString())
            .add("platform", "web")
            .add("csrf", csrf)
            .build()
        withContext(Dispatchers.IO) {
            executeJson(postRequest("https://api.bilibili.com/x/v3/fav/resource/deal", form))
        }
    }

    /** 投 1 枚币，不自动附带点赞。 */
    suspend fun coin(aid: Long) = withContext(Dispatchers.IO) {
        val csrf = requireCsrf()
        val form = FormBody.Builder()
            .add("aid", aid.toString())
            .add("multiply", "1")
            .add("select_like", "0")
            .add("csrf", csrf)
            .build()
        executeJson(postRequest("https://api.bilibili.com/x/web-interface/coin/add", form))
        Unit
    }

    private fun requireCsrf(): String {
        check(BiliSession.isLoggedIn()) { "请先登录 B 站账号" }
        return BiliSession.csrf().ifBlank { "登录态缺少 bili_jct，请重新登录" }
    }

    private fun getRequest(url: String): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .build()

    private fun postRequest(url: String, form: FormBody): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .post(form)
            .build()

    private fun executeJson(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("B 站请求失败：HTTP ${response.code}")
            }
            val json = JSONObject(body)
            val code = json.optInt("code", -1)
            if (code != 0) {
                val message = json.optString("message").ifBlank { BilibiliApi.friendlyError(code) }
                throw IllegalStateException(message)
            }
            return json
        }
    }

    private fun normalizeUrl(raw: String): String = when {
        raw.isBlank() -> ""
        raw.startsWith("//") -> "https:$raw"
        raw.startsWith("http://") || raw.startsWith("https://") -> raw
        else -> "https://$raw"
    }
}
