package com.galigalimusic.player

import android.content.Context
import androidx.media3.common.MediaMetadata
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand

/**
 * 定制媒体通知（锁屏/通知栏/蓝牙车机共用同一份）。
 *
 * 两个目的：
 * 1) **歌词上锁屏**：ColorOS / MIUI 等国产 ROM 的锁屏歌词，本质是读取媒体通知的
 *    「副标题」文本并滚动显示。这里把 [LyricLineHolder.current] 当作 contentText 返回，
 *    系统锁屏就会显示当前这句歌词。
 * 2) **上一集 / 下一集按钮**：Media3 默认只在播放列表有多项时才显示切歌键；
 *    我们是「单曲 MediaItem + ViewModel 管队列」，所以默认通知里没有切集键。
 *    这里用自定义 SessionCommand 补两个按钮，点击回调给 ViewModel 的 skipNext/skipPrevious。
 */
class LyricNotificationProvider(context: Context) :
    DefaultMediaNotificationProvider(context) {

    override fun getNotificationContentText(metadata: MediaMetadata): CharSequence {
        val line = if (LyricLineHolder.enabled) LyricLineHolder.current else null
        if (!line.isNullOrBlank()) return line
        return super.getNotificationContentText(metadata) ?: ""
    }
}

/** 当前歌词行（线程安全的快照；由 MusicService 在每句切换时写入） */
object LyricLineHolder {
    /** 当前歌词行（由 ViewModel 心跳按播放位置推入） */
    @Volatile
    var current: String? = null

    /** 总开关：设置页「锁屏歌词」；关掉则通知正文回落到作者名 */
    @Volatile
    var enabled: Boolean = true

    private const val PREFS = "playback"
    private const val KEY = "lock_lyrics"

    /** 读取持久化开关（MainActivity/ThemeEngine 启动时调用） */
    fun init(context: android.content.Context) {
        enabled = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY, true)
    }

    fun setEnabled(context: android.content.Context, on: Boolean) {
        enabled = on
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, on).apply()
    }
}

/** 自定义会话命令 */
object PlayerCommands {
    const val CMD_PREV = "com.galigalimusic.PREV"
    const val CMD_NEXT = "com.galigalimusic.NEXT"
    const val PREV_BUTTON_ID = 1001
    const val NEXT_BUTTON_ID = 1002
}
