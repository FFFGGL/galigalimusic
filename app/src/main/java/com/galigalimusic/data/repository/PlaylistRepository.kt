package com.galigalimusic.data.repository

import com.galigalimusic.data.local.AppDatabase
import com.galigalimusic.data.local.PlaylistEntity
import com.galigalimusic.data.local.PlaylistSongEntity
import com.galigalimusic.data.remote.BilibiliApi
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PreviewItem(val title: String, val songCount: Int)

enum class ImportMode { MERGE, REPLACE }

class PlaylistRepository(private val db: AppDatabase) {

    fun observePlaylists(): Flow<List<PlaylistEntity>> = db.playlistDao().observeAll()

    fun observeCounts() = db.playlistSongDao().observeCounts()

    fun observeSongs(playlistId: String): Flow<List<PlaylistSongEntity>> =
        db.playlistSongDao().observeSongs(playlistId)

    suspend fun create(title: String): String {
        val id = UUID.randomUUID().toString()
        db.playlistDao().upsert(PlaylistEntity(id = id, title = title.trim()))
        return id
    }

    suspend fun rename(id: String, title: String) = db.playlistDao().rename(id, title.trim())

    suspend fun delete(id: String) {
        db.playlistSongDao().clear(id)
        db.playlistDao().delete(id)
    }

    suspend fun addSong(playlistId: String, song: BilibiliApi.Song, cid: Long = 0L) {
        val pos = db.playlistSongDao().maxPosition(playlistId) + 1
        db.playlistSongDao().upsertAll(
            listOf(
                PlaylistSongEntity(
                    playlistId = playlistId,
                    bvid = song.bvid,
                    cid = cid,
                    title = song.title,
                    author = song.author,
                    coverUrl = song.coverUrl,
                    durationSec = song.durationSec,
                    position = pos,
                )
            )
        )
    }

    suspend fun removeSong(playlistId: String, bvid: String, cid: Long) =
        db.playlistSongDao().remove(playlistId, bvid, cid)

    // ===== 备份导出 / 导入（换机、重装场景） =====

    /** 导出全部歌单为 JSON 字符串 */
    suspend fun exportJson(): String {
        val root = JSONObject().apply {
            put("app", "galigalimusic")
            put("version", 1)
            put("exportedAt", System.currentTimeMillis())
        }
        val arr = JSONArray()
        db.playlistDao().getAll().forEach { pl ->
            val songs = db.playlistSongDao().getSongs(pl.id)
            val obj = JSONObject().apply {
                put("title", pl.title)
                put("favMediaId", pl.favMediaId ?: 0L)
            }
            val sa = JSONArray()
            songs.forEach { s ->
                sa.put(JSONObject().apply {
                    put("bvid", s.bvid)
                    put("cid", s.cid)
                    put("title", s.title)
                    put("author", s.author)
                    put("coverUrl", s.coverUrl)
                    put("durationSec", s.durationSec)
                })
            }
            obj.put("songs", sa)
            arr.put(obj)
        }
        root.put("playlists", arr)
        return root.toString(2)
    }

    /** 备份解析与选项恢复共用的曲目数据。 */
    private data class BackupSong(
        val bvid: String,
        val cid: Long,
        val title: String,
        val author: String,
        val coverUrl: String,
        val durationSec: Int,
    )

    private data class BackupPlaylist(val title: String, val songs: List<BackupSong>)

    private fun parseBackup(json: String): List<BackupPlaylist> {
        val root = runCatching { JSONObject(json) }.getOrNull()
            ?: throw IllegalArgumentException("不是有效的备份文件")
        val arr = root.optJSONArray("playlists") ?: return emptyList()
        val playlists = mutableListOf<BackupPlaylist>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim().ifEmpty { "导入的歌单" }
            val songsArr = obj.optJSONArray("songs") ?: JSONArray()
            val songs = mutableListOf<BackupSong>()
            for (j in 0 until songsArr.length()) {
                val song = songsArr.optJSONObject(j) ?: continue
                val bvid = song.optString("bvid").trim()
                if (bvid.isEmpty()) continue
                songs += BackupSong(
                    bvid = bvid,
                    cid = song.optLong("cid", 0L),
                    title = song.optString("title"),
                    author = song.optString("author"),
                    coverUrl = song.optString("coverUrl"),
                    durationSec = song.optInt("durationSec"),
                )
            }
            playlists += BackupPlaylist(title, songs)
        }
        return playlists
    }

    /** 解析备份中的歌单名称与可导入曲目数，不写数据库。 */
    fun previewJson(json: String): List<PreviewItem> =
        parseBackup(json).map { PreviewItem(title = it.title, songCount = it.songs.size) }

    /**
     * 按选项恢复备份。MERGE 保留现有歌单并按 bvid+cid 合并；REPLACE 清空现有歌单后恢复。
     * selectedTitles 为 null 时选择全部；空集合或未匹配到内容时不修改数据库。
     * 返回 (新建歌单数, 新增歌曲数)。
     */
    suspend fun importJsonWithOptions(
        json: String,
        mode: ImportMode,
        selectedTitles: Set<String>? = null,
    ): Pair<Int, Int> {
        val playlists = parseBackup(json).filter { selectedTitles == null || it.title in selectedTitles }
        if (playlists.isEmpty()) return 0 to 0

        if (mode == ImportMode.REPLACE) {
            db.playlistDao().getAll().forEach { delete(it.id) }
        }

        var newPlaylists = 0
        var newSongs = 0
        for (playlist in playlists) {
            val existing = db.playlistDao().getByTitle(playlist.title)
            val id = existing?.id ?: run { newPlaylists++; create(playlist.title) }
            val known = db.playlistSongDao().getSongs(id).map { it.bvid to it.cid }.toHashSet()
            var pos = db.playlistSongDao().maxPosition(id)
            for (song in playlist.songs) {
                val key = song.bvid to song.cid
                if (!known.add(key)) continue
                pos += 1
                newSongs += 1
                db.playlistSongDao().upsertAll(
                    listOf(
                        PlaylistSongEntity(
                            playlistId = id,
                            bvid = song.bvid,
                            cid = song.cid,
                            title = song.title,
                            author = song.author,
                            coverUrl = song.coverUrl,
                            durationSec = song.durationSec,
                            position = pos,
                        )
                    )
                )
            }
        }
        return newPlaylists to newSongs
    }

    /** 兼容原导入入口：合并全部歌单，同名合并并按 bvid+cid 去重；返回 (新建歌单数, 新增歌曲数)。 */
    suspend fun importJson(json: String): Pair<Int, Int> {
        val root = runCatching { JSONObject(json) }.getOrNull()
            ?: throw IllegalArgumentException("不是有效的备份文件")
        val arr = root.optJSONArray("playlists") ?: return 0 to 0
        var newPlaylists = 0
        var newSongs = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim().ifEmpty { "导入的歌单" }
            val songsArr = obj.optJSONArray("songs") ?: JSONArray()
            val existing = db.playlistDao().getByTitle(title)
            val id = existing?.id ?: run { newPlaylists++; create(title) }
            val known = db.playlistSongDao().getSongs(id).map { it.bvid to it.cid }.toHashSet()
            var pos = db.playlistSongDao().maxPosition(id)
            for (j in 0 until songsArr.length()) {
                val s = songsArr.optJSONObject(j) ?: continue
                val bvid = s.optString("bvid").trim()
                if (bvid.isEmpty()) continue
                val cid = s.optLong("cid", 0L)
                if (bvid to cid in known) continue
                pos += 1
                newSongs += 1
                db.playlistSongDao().upsertAll(
                    listOf(
                        PlaylistSongEntity(
                            playlistId = id,
                            bvid = bvid,
                            cid = cid,
                            title = s.optString("title"),
                            author = s.optString("author"),
                            coverUrl = s.optString("coverUrl"),
                            durationSec = s.optInt("durationSec"),
                            position = pos,
                        )
                    )
                )
            }
        }
        return newPlaylists to newSongs
    }

    /**
     * 导入 B 站收藏夹：新建歌单并拉取收藏夹内全部视频。
     * 返回歌单 id 与导入条数。
     */
    suspend fun importFav(mediaId: Long, favTitle: String): Pair<String, Int> {
        val existing = db.playlistDao().getByFavMediaId(mediaId)
        val id = existing?.id ?: create(favTitle)
        val songs = BilibiliApi.getFavVideos(mediaId)
        val known = db.playlistSongDao().getSongs(id).map { it.bvid }.toHashSet()
        val fresh = songs.filter { it.bvid !in known }
        var base = db.playlistSongDao().maxPosition(id) + 1
        if (fresh.isNotEmpty()) {
            db.playlistSongDao().upsertAll(fresh.mapIndexed { i, s ->
                PlaylistSongEntity(
                    playlistId = id, bvid = s.bvid,
                    // 带上接口返回的 cid：否则多P 有声书从歌单点播永远回到 P1
                    cid = s.cid,
                    title = s.title, author = s.author, coverUrl = s.coverUrl,
                    durationSec = s.durationSec, position = base + i,
                )
            })
            base += fresh.size
        }

        // 老数据补全：历史导入的 cid 全是 0，而主键含 cid 不能原地改 →
        // 先记下原 position，删掉 cid=0 的行，再按补好的 cid 以原 position 重插
        runCatching {
            val stale = db.playlistSongDao().getSongs(id).filter { it.cid <= 0L }
            if (stale.isNotEmpty()) {
                val cidByBvid = songs.associate { it.bvid to it.cid }
                val fixed = stale.map { row ->
                    val c = cidByBvid[row.bvid] ?: 0L
                    if (c > 0L) row.copy(cid = c)
                    else row.copy(position = base + row.position) // 查不到 cid 的保序挪到末尾
                }
                db.playlistSongDao().deleteZeroCidRows(id)
                // 补到 cid 的按原 position 插回；查不到的（已失效）本来就该留在原位，一并插回
                db.playlistSongDao().upsertAll(fixed)
            }
        }

        db.playlistDao().markFavSynced(id, mediaId, System.currentTimeMillis())
        return id to fresh.size
    }

    // ===== B7 外部歌单导入（m3u / 歌单名清单） =====

    /**
     * 导入外部条目到歌单（同名则合并，按 bvid+cid 去重）。
     *
     * · bvid 条目：拉 view 接口补 cid/标题/封面（cid=0 无法播放，必须补）
     * · extUri 条目：本地文件，以 ext: 前缀入库（播放器免解析直连）
     * · 纯标题条目（歌单名清单）：先搜索取首个结果，再按上两条处理
     *
     * @return (新增歌曲数, 未匹配数)
     */
    suspend fun importExternal(
        playlistTitle: String,
        entries: List<ExternalEntry>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Pair<Int, Int> {
        val title = playlistTitle.trim().ifEmpty { "导入的歌单" }
        val existing = db.playlistDao().getByTitle(title)
        val id = existing?.id ?: create(title)
        val known = db.playlistSongDao().getSongs(id)
            .map { it.bvid to it.cid }.toHashSet()
        var pos = db.playlistSongDao().maxPosition(id)
        var added = 0
        var missed = 0
        entries.forEachIndexed { i, entry ->
            onProgress(i, entries.size)
            // 统一解析为 (条目, cid)；cid 仅 B 站条目需要
            val resolved: Pair<ExternalEntry, Long>? = when {
                // 本地文件：直接用（cid 无意义）
                entry.extUri.isNotEmpty() -> entry to 0L
                // 有 BV 号：补全元信息 + 首个分P cid（cid=0 无法播放，必须补）
                entry.bvid.isNotEmpty() -> {
                    val meta = runCatching { BilibiliApi.getVideoMeta(entry.bvid) }.getOrNull()
                    // F-04: 封面用视频元数据补全；VideoMeta 不含时长，保留源文件（#EXTINF）时长
                    if (meta == null) null else entry.copy(
                        title = meta.title.ifBlank { entry.title }.ifBlank { meta.bvid },
                        author = meta.author.ifBlank { entry.author },
                        coverUrl = meta.coverUrl.ifBlank { entry.coverUrl },
                    ) to meta.firstCid
                }
                // 歌单名清单：搜索取第一个结果，再补 cid
                else -> {
                    // F-05: 「作者 - 标题」主组合先搜，未命中再试「标题 - 作者」反向组合
                    val keyword = listOf(entry.title, entry.author)
                        .filter { it.isNotBlank() }.joinToString(" ")
                    val altKeyword = listOf(entry.altTitle, entry.altAuthor)
                        .filter { it.isNotBlank() }.joinToString(" ")
                    var hit = runCatching { BilibiliApi.searchVideos(keyword) }
                        .getOrNull()?.firstOrNull()
                    var matchedAlt = false
                    if (hit == null && altKeyword.isNotBlank() && altKeyword != keyword) {
                        hit = runCatching { BilibiliApi.searchVideos(altKeyword) }
                            .getOrNull()?.firstOrNull()
                        matchedAlt = hit != null
                    }
                    if (hit == null) null else {
                        val meta = runCatching { BilibiliApi.getVideoMeta(hit.bvid) }.getOrNull()
                        ExternalEntry(
                            bvid = hit.bvid,
                            title = hit.title,
                            author = hit.author.ifBlank { if (matchedAlt) entry.altAuthor else entry.author },
                            // F-04: 搜索命中自带封面/时长，缺失时回退源文件保留值
                            coverUrl = hit.coverUrl.ifBlank { entry.coverUrl },
                            durationSec = if (hit.durationSec > 0) hit.durationSec else entry.durationSec,
                        ) to (meta?.firstCid ?: 0L)
                    }
                }
            }
            val (finalEntry, cid) = resolved ?: run { missed++; return@forEachIndexed }
            val key = if (finalEntry.bvid.isNotEmpty()) finalEntry.bvid to cid
            else "ext:${finalEntry.extUri}" to 0L
            if (key in known) return@forEachIndexed
            known += key
            pos += 1
            added += 1
            db.playlistSongDao().upsertAll(
                listOf(
                    PlaylistSongEntity(
                        playlistId = id,
                        bvid = key.first,
                        cid = key.second,
                        title = finalEntry.title,
                        author = finalEntry.author,
                        // F-04: 不再一律清空——保留源文件解析/元数据补全的封面与时长
                        coverUrl = finalEntry.coverUrl,
                        durationSec = finalEntry.durationSec,
                        position = pos,
                    )
                )
            )
        }
        onProgress(entries.size, entries.size)
        return added to missed
    }
}
