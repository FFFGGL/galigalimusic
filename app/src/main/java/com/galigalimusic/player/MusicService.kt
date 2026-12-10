package com.galigalimusic.player

import android.net.Uri
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.galigalimusic.MainActivity

/**
 * 前台播放服务：持有 ExoPlayer + MediaSession，提供后台播放与系统媒体通知。
 * UI 通过 LocalBinder 直接拿到播放器实例进行控制（同进程，简单可靠）。
 */
class MusicService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private val volumeBoost = VolumeBoostProcessor(1.0f)

    // 均衡器与混响走系统 AudioFX（挂在播放器 audio session 上），不再自建 PCM 处理链：
    // 自建链在多处理器同时激活时会把 AudioSink 卡死（表现为一直 BUFFERING、进度不动）。
    private var systemEq: android.media.audiofx.Equalizer? = null
    private var systemReverb: android.media.audiofx.PresetReverb? = null
    private var eqBandsDb: FloatArray = FloatArray(10)
    private var eqOn = false
    private var reverbName = "关"

    inner class LocalBinder : Binder() {
        fun getPlayer(): ExoPlayer = getOrCreatePlayer()
        fun getService(): MusicService = this@MusicService
    }

    private val binder = LocalBinder()

    private fun getOrCreatePlayer(): ExoPlayer {
        if (player == null) {
            // 音效处理器经 RenderersFactory→AudioSink 注入（ExoPlayer.Builder 无 setAudioProcessors）
            val renderersFactory = object : DefaultRenderersFactory(this) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink =
                    DefaultAudioSink.Builder(context)
                        .setAudioProcessors(arrayOf(volumeBoost))
                        .build()
            }
            // B 站 upos CDN 校验 Referer（缺失 → 403）；跨协议重定向：CDN 常 302 到真实节点
            val httpFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setDefaultRequestProperties(
                    mapOf(
                        "Referer" to "https://www.bilibili.com/",
                        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36",
                    )
                )
                .setAllowCrossProtocolRedirects(true)
            // AList WebDAV 需要逐请求 Basic 认证：在数据源层按 host 动态注入（设置随时可改）。
            // 底座用 DefaultDataSource（content:// 本地文件也走这里，http 才落到 httpFactory）
            val routedFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpFactory)
            val authedHttpFactory = androidx.media3.datasource.DataSource.Factory {
                androidx.media3.datasource.ResolvingDataSource(
                    routedFactory.createDataSource(),
                    androidx.media3.datasource.ResolvingDataSource.Resolver { dataSpec ->
                        val host = dataSpec.uri.host ?: return@Resolver dataSpec
                        val alistHost = runCatching {
                            java.net.URI(com.galigalimusic.data.remote.ExternalSources.getUrl(this@MusicService)).host
                        }.getOrNull()
                        if (host != alistHost || alistHost == null) return@Resolver dataSpec
                        val auth = com.galigalimusic.data.remote.ExternalSources.authHeaders(this@MusicService)
                        if (auth.isEmpty()) return@Resolver dataSpec
                        dataSpec.buildUpon()
                            .setHttpRequestHeaders(dataSpec.httpRequestHeaders + auth)
                            .build()
                    },
                )
            }
            // 播放内容落盘缓存：本地识别直接读缓存不重复下载；缓存键 = bvid|cid（与直链无关）
            val dataSourceFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(MediaCache.get(applicationContext))
                .setUpstreamDataSourceFactory(authedHttpFactory)
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            val mediaSourceFactory =
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory)
            player = ExoPlayer.Builder(this, renderersFactory, mediaSourceFactory)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.CONTENT_TYPE_MUSIC)
                        .build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
            player?.playWhenReady = true
            attachAudioFx()
        }
        return player!!
    }

    /** 把系统均衡器/混响挂到当前播放会话上；任何失败都只放弃音效，不影响播放。 */
    private fun attachAudioFx() {
        val sessionId = runCatching { player?.audioSessionId ?: 0 }.getOrDefault(0)
        if (sessionId == 0) return
        runCatching {
            systemEq?.release()
            systemEq = android.media.audiofx.Equalizer(0, sessionId).also { eq ->
                eq.enabled = false
                applyEqToSystem(eq)
            }
        }
        runCatching {
            systemReverb?.release()
            systemReverb = android.media.audiofx.PresetReverb(0, sessionId).also { rv ->
                rv.enabled = false
                rv.preset = android.media.audiofx.PresetReverb.PRESET_NONE
            }
        }
    }

    /** 系统均衡器一般只有 5 段：把 10 段折叠成 5 段（相邻两段取均值）。 */
    private fun applyEqToSystem(eq: android.media.audiofx.Equalizer) {
        runCatching {
            val count = eq.numberOfBands.toInt()
            if (count <= 0) return@runCatching
            var range = 0
            runCatching { range = eq.bandLevelRange[1].toInt() }
            val fold = if (count >= 10) 1 else (10 + count - 1) / count
            for (band in 0..count - 1) {
                var sum = 0f
                var n = 0
                for (i in 0 until fold) {
                    val idx = band * fold + i
                    if (idx < eqBandsDb.size) { sum += eqBandsDb[idx]; n++ }
                }
                val db = if (n > 0) sum / n else 0f
                val level = (db / 12f * range).toInt()
                    .coerceIn(-range.coerceAtLeast(1), range.coerceAtLeast(1))
                runCatching { eq.setBandLevel(band.toShort(), level.toShort()) }
            }
        }
    }

    fun setGain(g: Float) {
        volumeBoost.setGain(g)
    }

    fun setNormalize(on: Boolean) {
        volumeBoost.setNormalize(on)
    }

    fun setEqBands(gainsDb: FloatArray) {
        eqBandsDb = FloatArray(10).also { out ->
            for (i in 0 until minOf(10, gainsDb.size)) out[i] = gainsDb[i].coerceIn(-12f, 12f)
        }
        systemEq?.let { applyEqToSystem(it) }
    }

    fun setEqEnabled(enabled: Boolean) {
        eqOn = enabled
        runCatching { systemEq?.enabled = enabled }
    }

    /** 保留旧签名：延迟/反馈参数由预设决定，这里只做占位以兼容调用方。 */
    fun setDelay(ms: Int, mix: Float, feedback: Float) = Unit

    fun setDelay(ms: Long, mix: Float, feedback: Float) = Unit

    fun setReverbPreset(preset: String) {
        reverbName = preset
        val mapped = when (preset) {
            "大厅" -> android.media.audiofx.PresetReverb.PRESET_LARGEROOM
            "剧场" -> android.media.audiofx.PresetReverb.PRESET_MEDIUMROOM
            "回声" -> android.media.audiofx.PresetReverb.PRESET_PLATE
            else -> android.media.audiofx.PresetReverb.PRESET_NONE
        }
        runCatching {
            systemReverb?.let { rv ->
                rv.preset = mapped
                rv.enabled = mapped != android.media.audiofx.PresetReverb.PRESET_NONE
            }
        }
    }

    /** 供 UI/VM 直读播放器状态（同进程，简单可靠） */
    fun currentPlayer(): ExoPlayer = getOrCreatePlayer()

    /** 单曲循环（列表循环/随机的播完切集逻辑由 VM 的播完检测处理） */
    fun setRepeatOne(on: Boolean) {
        getOrCreatePlayer().repeatMode =
            if (on) androidx.media3.common.Player.REPEAT_MODE_ONE
            else androidx.media3.common.Player.REPEAT_MODE_OFF
    }

    /** 倍速播放（变速不变调） */
    fun setSpeed(speed: Float) {
        getOrCreatePlayer().setPlaybackSpeed(speed)
    }

    override fun onCreate() {
        super.onCreate()
        val player = getOrCreatePlayer()
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
            },
            PendingIntent.FLAG_IMMUTABLE
        )
        // 通知栏/锁屏：用定制 Provider，把当前歌词塞进副标题，并补上切集按钮
        runCatching {
            setMediaNotificationProvider(
                com.galigalimusic.player.LyricNotificationProvider(this).apply {
                    setSmallIcon(com.galigalimusic.R.drawable.ic_stat_music)
                }
            )
        }
        // 让「下一集/上一集」在系统默认通知里也生效：
        // media3 的默认按钮调的是 Player.seekToNext()，但我们是单曲 MediaItem，直接调用是空操作。
        // 这里包一层 ForwardingPlayer，把 seekToNext/seekToPrevious 接到 ViewModel 的切集逻辑上。
        val forwarding = object : androidx.media3.common.ForwardingPlayer(player) {
            override fun seekToNext() { onSkipNext?.invoke() }
            override fun seekToNextMediaItem() { onSkipNext?.invoke() }
            override fun seekToPrevious() { onSkipPrevious?.invoke() }
            override fun seekToPreviousMediaItem() { onSkipPrevious?.invoke() }
            override fun hasNextMediaItem(): Boolean = true
            override fun hasPreviousMediaItem(): Boolean = true
            override fun getAvailableCommands(): androidx.media3.common.Player.Commands {
                val base = super.getAvailableCommands()
                return base.buildUpon()
                    .add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT)
                    .add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }
        }
        val builtSession = MediaSession.Builder(this, forwarding)
            .setSessionActivity(sessionActivity)
            .setCallback(SessionCallback())
            .build()
        session = builtSession
        addSession(builtSession)
    }

    fun playUrl(url: String, title: String, author: String, coverUrl: String? = null, cacheKey: String? = null) {
        val player = getOrCreatePlayer()
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(author)
            .apply { if (!coverUrl.isNullOrBlank()) setArtworkUri(Uri.parse(coverUrl)) }
            .build()
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(metadata)
            .apply { if (cacheKey != null) setCustomCacheKey(cacheKey) }
            .build()
        player.setMediaItem(item)
        player.prepare()
        player.play()
    }

    fun seekTo(positionMs: Long) = getOrCreatePlayer().seekTo(positionMs)

    /** 更新「当前歌词行」到锁屏/通知栏；不触发播放状态变化，只刷新通知文本 */
    fun updateLyricLine(line: String?) {
        if (com.galigalimusic.player.LyricLineHolder.current == line) return
        com.galigalimusic.player.LyricLineHolder.current = line
        // 锁屏歌词：国产 ROM（ColorOS/MIUI）读的是媒体通知正文，走 onUpdateNotification 刷新即可。
        // 不用 replaceMediaItem 改 metadata——实测会重置播放位置，代价太大。
        session?.let { runCatching { onUpdateNotification(it) } }
    }

    /** 切集回调：由 MainActivity 把 ViewModel 的 skipNext/skipPrevious 挂上来 */
    companion object {
        @Volatile
        var onSkipNext: (() -> Unit)? = null

        @Volatile
        var onSkipPrevious: (() -> Unit)? = null

        const val ACTION_LOCAL = "com.galigalimusic.LOCAL_BIND"
    }

    /**
     * 会话回调：注册「上一集 / 下一集」两个自定义命令 + 通知栏按钮。
     * Media3 默认只在播放列表多项时显示切歌键，我们单曲 MediaItem，所以要自己补。
     */
    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val prevCmd = androidx.media3.session.SessionCommand(
                com.galigalimusic.player.PlayerCommands.CMD_PREV, android.os.Bundle.EMPTY
            )
            val nextCmd = androidx.media3.session.SessionCommand(
                com.galigalimusic.player.PlayerCommands.CMD_NEXT, android.os.Bundle.EMPTY
            )
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(prevCmd)
                .add(nextCmd)
                .build()

            // 不再自建 CommandButton：ForwardingPlayer 已把 seekToNext/seekToPrevious 接上，
            // media3 默认就会渲染 上一集 / 暂停 / 下一集 三个按钮，避免出现两套重复图标。
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: androidx.media3.session.SessionCommand,
            args: android.os.Bundle,
        ): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
            when (customCommand.customAction) {
                com.galigalimusic.player.PlayerCommands.CMD_PREV -> onSkipPrevious?.invoke()
                com.galigalimusic.player.PlayerCommands.CMD_NEXT -> onSkipNext?.invoke()
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(
                androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
            )
        }
    }

    /** 当前播放器的 audio session id，供频谱可视化器（Visualizer）挂载 */
    fun audioSessionId(): Int = runCatching { getOrCreatePlayer().audioSessionId }.getOrDefault(0)

    override fun onBind(intent: Intent?): android.os.IBinder? {
        // 应用内本地绑定走自定义 action；系统媒体会话（通知/锁屏）交由父类处理
        if (intent?.action == ACTION_LOCAL) return binder
        return super.onBind(intent)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.release()
        session = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
