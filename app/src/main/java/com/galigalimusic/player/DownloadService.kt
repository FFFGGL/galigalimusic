package com.galigalimusic.player

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService as Media3DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import com.galigalimusic.MainActivity

/**
 * 离线下载前台服务：内容写入 MediaCache（键 bvid|cid）。
 *
 * F-06：通知带 contentIntent（打开应用并附“直达下载页”extra）与“暂停/继续”action；
 * getScheduler 返回简化调度器，配合 Downloads.ensureServiceRunning 做进程重启恢复。
 * E-12：通知渠道只在 onCreate 创建一次。
 */
class DownloadService : Media3DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
) {
    companion object {
        const val CHANNEL_ID = "downloads"
        private const val FOREGROUND_NOTIFICATION_ID = 1

        /** 通知点击后希望直达下载页；MainActivity 目前未消费该 extra（见交付说明） */
        const val EXTRA_OPEN_DOWNLOADS = "com.galigalimusic.extra.OPEN_DOWNLOADS"

        private const val REQ_CONTENT = 1001
        private const val REQ_PAUSE = 1002
        private const val REQ_RESUME = 1003
    }

    override fun onCreate() {
        super.onCreate()
        // E-12：渠道只在这里创建一次；getForegroundNotification 会随进度反复回调，不能在里面建渠道。
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "下载", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun getDownloadManager(): DownloadManager = Downloads.get(applicationContext)

    /**
     * F-06：Media3 仅在 API < 31 且前台被允许时使用 scheduler（31+ 由前台服务自身维持）。
     * 官方 PlatformScheduler 需要 manifest 注册其 JobService 并声明 RECEIVE_BOOT_COMPLETED，
     * 本工程 manifest 不在本次可改文件范围内，故采用 AlarmManager 简化实现：
     * 条件不满足时每 ~15 分钟以 RESTART intent 尝试拉起服务，服务起来后 DownloadManager
     * 会重新评估 requirements；条件满足时 Media3 调用 cancel() 取消闹钟。
     * API 31+ 的进程重启恢复由 Downloads.ensureServiceRunning()（应用回到前台时）兜底。
     */
    override fun getScheduler(): Scheduler = RestartScheduler(applicationContext)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        val active = downloads.count {
            it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED ||
                it.state == Download.STATE_RESTARTING
        }
        val userPaused = downloads.count {
            it.state == Download.STATE_STOPPED && it.stopReason == Downloads.STOP_REASON_USER_PAUSED
        }
        val globallyPaused = Downloads.globallyPaused.value
        val resumable = globallyPaused || downloads.any {
            it.state == Download.STATE_STOPPED && it.stopReason == Download.STOP_REASON_NONE
        }

        // 点击通知：打开应用并带上“直达下载页”的 extra
        val contentIntent = PendingIntent.getActivity(
            this, REQ_CONTENT,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_DOWNLOADS, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.galigalimusic.R.drawable.ic_stat_download)
            .setContentTitle("galigalimusic 离线下载")
            .setContentText(
                when {
                    globallyPaused -> "已暂停（全部）"
                    active > 0 -> "正在下载 $active 项"
                    userPaused > 0 -> "已暂停 $userPaused 项"
                    else -> "下载完成"
                }
            )
            .setContentIntent(contentIntent)
            .setOngoing(active > 0 && !globallyPaused)
            .setOnlyAlertOnce(true)
        if (active > 0 && !globallyPaused) {
            builder.addAction(
                0, "暂停",
                servicePendingIntent(
                    REQ_PAUSE,
                    Media3DownloadService.buildPauseDownloadsIntent(this, DownloadService::class.java, true)
                )
            )
        }
        if (resumable) {
            builder.addAction(
                0, "继续",
                servicePendingIntent(
                    REQ_RESUME,
                    Media3DownloadService.buildResumeDownloadsIntent(this, DownloadService::class.java, true)
                )
            )
        }
        return builder.build()
    }

    private fun servicePendingIntent(requestCode: Int, intent: Intent): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= 26) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    /**
     * 简化 Scheduler：inexact repeating alarm + RESTART PendingIntent，
     * 不需要 manifest 注册组件，也不需要额外权限（inexact alarm 无权限要求）。
     */
    private class RestartScheduler(context: Context) : Scheduler {
        private companion object {
            /** 与 AndroidManifest 中 DownloadService 的 intent-filter 一致 */
            const val ACTION_RESTART = "androidx.media3.exoplayer.downloadService.action.RESTART"
            const val REQ_RESTART = 1004
        }

        private val appContext = context.applicationContext
        private val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        private var pending: PendingIntent? = null

        override fun getSupportedRequirements(requirements: Requirements): Requirements = requirements

        override fun schedule(
            requirements: Requirements,
            servicePackage: String,
            serviceAction: String,
        ): Boolean {
            // 31+ 后台拉起前台服务受限，且 Media3 在该版本不会使用 scheduler；放弃调度。
            if (Build.VERSION.SDK_INT >= 31) return false
            val intent = Intent(appContext, DownloadService::class.java)
                .setAction(serviceAction.ifEmpty { ACTION_RESTART })
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = if (Build.VERSION.SDK_INT >= 26) {
                PendingIntent.getForegroundService(appContext, REQ_RESTART, intent, flags)
            } else {
                PendingIntent.getService(appContext, REQ_RESTART, intent, flags)
            }
            return runCatching {
                alarmManager.setInexactRepeating(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                    AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                    pi,
                )
                pending = pi
                true
            }.getOrDefault(false)
        }

        override fun cancel(): Boolean {
            pending?.let { alarmManager.cancel(it) }
            pending = null
            return true
        }
    }
}
