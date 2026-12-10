package com.galigalimusic.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.galigalimusic.MainActivity
import com.galigalimusic.R
import com.galigalimusic.ui.components.FloatingLyricsView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 悬浮歌词前台服务。
 *
 * - 悬浮窗：SYSTEM_ALERT_WINDOW（TYPE_APPLICATION_OVERLAY）单行歌词，可拖动，点击在
 *   「展开 / 收起成小圆点」之间切换，坐标与展开态持久化在 SharedPreferences；
 * - 常驻通知：标题就是当前歌词行（状态栏/通知栏歌词），带「展开-收起 / 停止」两个 action；
 * - 数据入口只有 [push]：LyricsScreen 在歌词/歌名/播放态变化时下推时间轴，
 *   具体第几行由本服务自己按 elapsedRealtime 外推进度，因此离开歌词页、应用退到
 *   后台后歌词仍会继续走（回到歌词页会用真实进度重新锚定）。
 *
 * foregroundServiceType 复用已声明的 mediaPlayback（manifest 里已有
 * FOREGROUND_SERVICE_MEDIA_PLAYBACK），所以不需要新增任何 FGS 权限。
 */
class LyricsOverlayService : Service() {

    companion object {
        const val CHANNEL_ID = "lyrics_overlay"
        const val ACTION_START = "com.galigalimusic.action.LYRICS_OVERLAY_START"
        const val ACTION_UPDATE = "com.galigalimusic.action.LYRICS_OVERLAY_UPDATE"
        const val ACTION_TOGGLE = "com.galigalimusic.action.LYRICS_OVERLAY_TOGGLE"
        const val ACTION_STOP = "com.galigalimusic.action.LYRICS_OVERLAY_STOP"

        const val EXTRA_LINE = "line"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PLAYING = "playing"
        const val EXTRA_LINES = "lines"
        const val EXTRA_TIMES = "times"
        const val EXTRA_POSITION_MS = "positionMs"
        const val EXTRA_OFFSET_MS = "offsetMs"

        private const val NOTIF_ID = 4201
        private const val REQ_CONTENT = 4301
        private const val REQ_TOGGLE = 4302
        private const val REQ_STOP = 4303
        private const val PREFS = "lyrics_overlay"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val KEY_EXPANDED = "expanded"
        private const val TICK_MS = 400L

        private val _running = MutableStateFlow(false)

        /** 服务是否存活：LyricsScreen 观察它来切换「悬浮歌词 / 停止悬浮」 */
        val running: StateFlow<Boolean> = _running

        /**
         * 下推一帧数据（服务未起时相当于启动）。
         * lines/times 只在歌词或偏移变化时传，位置取调用瞬间的播放进度。
         */
        fun push(
            context: Context,
            title: String,
            playing: Boolean,
            lines: List<String>,
            times: LongArray,
            positionMs: Long,
            offsetMs: Long,
            fallbackLine: String,
        ) {
            send(context, ACTION_UPDATE) {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAYING, playing)
                putExtra(EXTRA_LINES, lines.toTypedArray())
                putExtra(EXTRA_TIMES, times)
                putExtra(EXTRA_POSITION_MS, positionMs)
                putExtra(EXTRA_OFFSET_MS, offsetMs)
                putExtra(EXTRA_LINE, fallbackLine)
            }
        }

        /** 停止服务（通知上的「停止」同样走这里） */
        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, LyricsOverlayService::class.java)) }
        }

        private fun send(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            val intent = Intent(context, LyricsOverlayService::class.java)
                .setAction(action)
                .apply(extras)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayView: FloatingLyricsView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var line: String = ""
    private var title: String = ""
    private var playing: Boolean = false
    private var expanded: Boolean = true
    private var notifiedSignature: String? = null

    private var lines: List<String> = emptyList()
    private var times: LongArray = LongArray(0)
    private var offsetMs: Long = 0L
    private var basePositionMs: Long = 0L
    private var baseElapsed: Long = 0L
    private var ticking = false

    private val ticker = object : Runnable {
        override fun run() {
            advance()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        expanded = prefs.getBoolean(KEY_EXPANDED, true)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> toggleExpanded()
            else -> applyIncoming(intent)
        }
        // 必须尽快进前台，否则 startForegroundService 的 5 秒窗口会被系统判超时
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        _running.value = true
        startTicking()
        applyOverlay()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        _running.value = false
        stopTicking()
        removeOverlay()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun applyIncoming(intent: Intent?) {
        val data = intent ?: return
        if (data.hasExtra(EXTRA_TITLE)) title = data.getStringExtra(EXTRA_TITLE).orEmpty()
        if (data.hasExtra(EXTRA_PLAYING)) playing = data.getBooleanExtra(EXTRA_PLAYING, false)
        if (data.hasExtra(EXTRA_LINES) && data.hasExtra(EXTRA_TIMES)) {
            val texts = data.getStringArrayExtra(EXTRA_LINES)?.toList()
            val stamps = data.getLongArrayExtra(EXTRA_TIMES)
            if (texts != null && stamps != null && stamps.isNotEmpty()) {
                lines = texts
                times = stamps
            }
        }
        if (data.hasExtra(EXTRA_POSITION_MS)) {
            basePositionMs = data.getLongExtra(EXTRA_POSITION_MS, basePositionMs)
            baseElapsed = SystemClock.elapsedRealtime()
        }
        if (data.hasExtra(EXTRA_OFFSET_MS)) offsetMs = data.getLongExtra(EXTRA_OFFSET_MS, offsetMs)
        // 没有歌词列表时（例如本地下拉还没解析完）退化为直接显示下推的那一行
        if (times.isEmpty() && data.hasExtra(EXTRA_LINE)) {
            line = data.getStringExtra(EXTRA_LINE).orEmpty()
        }
    }

    // ---------------------------------------------------------------- 进度推进

    private fun startTicking() {
        if (ticking) return
        ticking = true
        handler.postDelayed(ticker, TICK_MS)
    }

    private fun stopTicking() {
        ticking = false
        handler.removeCallbacks(ticker)
    }

    /**
     * 播放进度：以最后一次下推的 positionMs 为锚点，按 elapsedRealtime 外推。
     * 不直接读 MusicService 的 ExoPlayer——currentPlayer() 在播放器为空时会新建实例，
     * 悬浮窗只是只读消费方，不该带这种副作用。
     */
    private fun positionMs(): Long {
        val drift = if (playing) SystemClock.elapsedRealtime() - baseElapsed else 0L
        return basePositionMs + drift + offsetMs
    }

    private fun activeLine(): String {
        if (times.isEmpty()) return line
        val pos = positionMs()
        var index = -1
        for (i in times.indices) {
            if (times[i] <= pos) index = i else break
        }
        if (index < 0) return ""
        return lines.getOrElse(index) { "" }
    }

    private fun advance() {
        val next = activeLine()
        if (next == line) return
        line = next
        overlayView?.setData(line, title, playing)
        refreshNotification()
    }

    // ---------------------------------------------------------------- 前台通知

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "悬浮歌词",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "状态栏/通知栏歌词"
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    },
                )
            }
        }
    }

    private fun pendingFlags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            REQ_CONTENT,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            pendingFlags(),
        )
        val toggleIntent = PendingIntent.getService(
            this,
            REQ_TOGGLE,
            Intent(this, LyricsOverlayService::class.java).setAction(ACTION_TOGGLE),
            pendingFlags(),
        )
        val stopIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, LyricsOverlayService::class.java).setAction(ACTION_STOP),
            pendingFlags(),
        )
        val lyric = line.ifBlank { if (playing) "♪ 正在播放" else "♪ 已暂停" }
        val sub = if (title.isBlank()) {
            if (playing) "播放中" else "已暂停"
        } else {
            title + " · " + if (playing) "播放中" else "已暂停"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(lyric)
            .setContentText(sub)
            .setStyle(NotificationCompat.BigTextStyle().bigText(lyric + "\n" + sub))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentIntent)
            .addAction(R.drawable.ic_stat_update, if (expanded) "收起" else "展开", toggleIntent)
            .addAction(R.drawable.ic_stat_update, "停止", stopIntent)
            .build()
    }

    private fun signature(): String =
        line + "\u0000" + title + "\u0000" + playing + "\u0000" + expanded

    private fun enterForeground(): Boolean {
        val notification = buildNotification()
        notifiedSignature = signature()
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (_: Throwable) {
            // Android 14+ 对 mediaPlayback 有前置条件；起不来要说明，不要静默失败
            runCatching { Toast.makeText(this, "悬浮歌词启动失败", Toast.LENGTH_SHORT).show() }
            false
        }
    }

    private fun refreshNotification() {
        if (signature() == notifiedSignature) return
        notifiedSignature = signature()
        runCatching {
            val nm = NotificationManagerCompat.from(this)
            if (nm.areNotificationsEnabled()) nm.notify(NOTIF_ID, buildNotification())
        }
    }

    // ---------------------------------------------------------------- 悬浮窗

    private fun canDraw(): Boolean = Settings.canDrawOverlays(this)

    private fun applyOverlay() {
        if (!canDraw()) {
            removeOverlay()
            refreshNotification()
            return
        }
        if (overlayView == null) addOverlay()
        overlayView?.setData(line, title, playing)
        overlayView?.expanded = expanded
        val view = overlayView
        val params = overlayParams
        if (view != null && params != null) updateLayout(view, params)
        refreshNotification()
    }

    private fun addOverlay() {
        val wm = windowManager ?: return
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        @Suppress("DEPRECATION")
        val windowType = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(KEY_X, 0)
            y = prefs.getInt(KEY_Y, (resources.displayMetrics.heightPixels * 0.3f).toInt())
        }
        val view = FloatingLyricsView(this).apply {
            setData(this@LyricsOverlayService.line, this@LyricsOverlayService.title, this@LyricsOverlayService.playing)
            expanded = this@LyricsOverlayService.expanded
            onDrag = { dx, dy ->
                val p = overlayParams
                if (p != null) {
                    p.x = (p.x + dx.toInt()).coerceAtLeast(0)
                    p.y = (p.y + dy.toInt()).coerceAtLeast(0)
                    updateLayout(this, p)
                }
            }
            onTap = { toggleExpanded() }
        }
        val added = runCatching {
            wm.addView(view, params)
            true
        }.getOrDefault(false)
        if (!added) return
        overlayView = view
        overlayParams = params
    }

    private fun updateLayout(view: FloatingLyricsView, params: WindowManager.LayoutParams) {
        val wm = windowManager ?: return
        runCatching {
            if (view.isAttachedToWindow) wm.updateViewLayout(view, params)
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        val params = overlayParams
        overlayParams = null
        if (params != null) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_X, params.x)
                .putInt(KEY_Y, params.y)
                .putBoolean(KEY_EXPANDED, expanded)
                .apply()
        }
        runCatching { windowManager?.removeView(view) }
    }

    private fun toggleExpanded() {
        expanded = !expanded
        overlayView?.expanded = expanded
        refreshNotification()
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_EXPANDED, expanded)
            .apply()
    }
}
