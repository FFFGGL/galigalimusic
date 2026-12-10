package com.galigalimusic.util

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.galigalimusic.data.remote.BilibiliApi
import java.util.Locale

/** LRC 生成、分享、复制与 SAF 导出工具。 */
object LyricsShare {

    /** 按 [mm:ss.xx]歌词 的格式生成 LRC 文本。 */
    fun toLrc(lyrics: List<BilibiliApi.LrcLine>): String = buildString {
        lyrics.forEachIndexed { index, line ->
            val totalCentis = line.startMs.coerceAtLeast(0L) / 10L
            append(
                String.format(
                    Locale.US,
                    "[%02d:%02d.%02d]",
                    totalCentis / 6000L,
                    totalCentis / 100L % 60L,
                    totalCentis % 100L,
                )
            )
            append(line.text)
            if (index != lyrics.lastIndex) append('\n')
        }
    }

    fun share(context: Context, lrc: String, subject: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, lrc)
        }
        val chooser = Intent.createChooser(sendIntent, "分享/导出歌词")
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    fun copyToClipboard(
        context: Context,
        text: String,
        message: String = "歌词已复制到剪贴板",
    ) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("LRC 歌词", text))
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun suggestedFileName(title: String): String {
        val safe = title.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim(' ', '.')
            .take(80)
        return "${safe.ifBlank { "lyrics" }}.lrc"
    }

    fun writeToSaf(context: Context, uri: Uri, lrc: String): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)
            ?.use { writer -> writer.write(lrc) }
            ?: error("无法打开目标文件")
    }.isSuccess
}
