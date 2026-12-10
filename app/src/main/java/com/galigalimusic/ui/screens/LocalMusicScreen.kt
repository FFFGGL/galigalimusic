package com.galigalimusic.ui.screens

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.galigalimusic.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LocalTrack(
    val uri: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val albumArt: String?,
)

/** F-08：本地扫描最短时长（毫秒）；0 = 不过滤，短音频（铃声/提示音）也可见 */
private const val MIN_LOCAL_DURATION_MS = 0L

/** B-17：MediaStore 的 <unknown>/unknown/空 占位统一显示“未知艺术家” */
private fun displayArtist(raw: String?): String {
    val a = raw?.trim().orEmpty()
    return if (a.isEmpty() || a.equals("<unknown>", ignoreCase = true) ||
        a.equals("unknown", ignoreCase = true)
    ) "未知艺术家" else a
}

/** 扫描 MediaStore 音频库；查询失败时返回空列表 + 错误文案 */
private fun scanLocalAudio(context: android.content.Context): Pair<List<LocalTrack>, String?> {
    return try {
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
        )
        val list = mutableListOf<LocalTrack>()
        // F-08：默认不再按 DURATION>30000 过滤；阈值见 MIN_LOCAL_DURATION_MS
        val selection = if (MIN_LOCAL_DURATION_MS > 0) {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > $MIN_LOCAL_DURATION_MS"
        } else {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        }
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            proj,
            selection,
            null,
            // 注意：EMUI 的 MediaProvider 不认 "COLLATE LOCALIZED"（Invalid token），用普通排序
            "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(iId)
                )
                list += LocalTrack(
                    uri = uri.toString(),
                    title = c.getString(iTitle) ?: "未知标题",
                    artist = displayArtist(c.getString(iArtist)),
                    durationMs = c.getLong(iDur),
                    albumArt = Uri.parse("content://media/external/audio/albumart")
                        .buildUpon().appendPath(c.getLong(iAlbum).toString()).toString(),
                )
            }
        }
        list to null
    } catch (t: Throwable) {
        emptyList<LocalTrack>() to (t.message ?: t.javaClass.simpleName)
    }
}

/**
 * 本地音乐：扫描 MediaStore 音频库，点击即用统一播放器播放
 * （倍速/AB循环/定时等播放器能力全部生效；歌词走 LRCLIB 标题匹配）。
 */
@Composable
fun LocalMusicScreen(
    playerVm: PlayerViewModel,
    onBack: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var tracks by remember { mutableStateOf<List<LocalTrack>?>(null) }
    var granted by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    // B-09/E-03：denied=系统弹窗已拒绝；showRationale=首次申请前的说明弹窗
    var denied by remember { mutableStateOf(false) }
    var showRationale by remember { mutableStateOf(false) }
    val notifPermission = if (android.os.Build.VERSION.SDK_INT >= 33)
        android.Manifest.permission.READ_MEDIA_AUDIO
    else android.Manifest.permission.READ_EXTERNAL_STORAGE

    fun load() {
        scope.launch {
            val pair: Pair<List<LocalTrack>, String?> = withContext(Dispatchers.IO) { scanLocalAudio(context) }
            tracks = pair.first
            scanError = pair.second
        }
    }

    // B-09：系统权限弹窗回调后立刻重扫，替代固定 repeat(30) 轮询
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            granted = true
            denied = false
            load()
        } else {
            granted = false
            denied = true
        }
    }

    LaunchedEffect(Unit) {
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, notifPermission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            granted = true
            load()
        } else {
            // E-03：首次申请前先展示简短 rationale，用户确认后再弹系统权限框
            showRationale = true
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Text("←", style = MaterialTheme.typography.titleLarge) }
            Text("本地音乐", style = MaterialTheme.typography.headlineSmall)
        }
        Spacer(Modifier.height(8.dp))
        when {
            !granted -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("需要音频文件访问权限", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (denied) "权限被拒绝，无法读取本地音频；可重新申请或到系统设置中开启。"
                        else "用于扫描并播放手机中的本地音频文件。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row {
                        TextButton(onClick = {
                            // 从设置页返回后可能已手动授权：先复查，仍缺权限再弹系统框
                            if (androidx.core.content.ContextCompat.checkSelfPermission(context, notifPermission) ==
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                granted = true
                                denied = false
                                load()
                            } else {
                                permissionLauncher.launch(notifPermission)
                            }
                        }) { Text(if (denied) "重新申请" else "去授权") }
                        if (denied) {
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = {
                                context.startActivity(
                                    android.content.Intent(
                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null),
                                    )
                                )
                            }) { Text("去设置") }
                        }
                    }
                }
            }
            tracks == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            tracks!!.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("没有扫描到音频文件", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (scanError != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            scanError!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tracks!!) { t ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                playerVm.playExternal(
                                    uri = t.uri, title = t.title, author = t.artist,
                                    coverUrl = t.albumArt, sourceTag = "local",
                                )
                            },
                    ) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (t.albumArt != null) {
                                AsyncImage(
                                    model = t.albumArt, contentDescription = null,
                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
                                    contentScale = ContentScale.Crop,
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.MusicNote, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    t.artist,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            val m = t.durationMs / 60000
                            val s = (t.durationMs / 1000) % 60
                            Text(
                                "$m:%02d".format(s),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }

    // E-03：首次申请权限前的简短说明（同文件实现）
    if (showRationale) {
        AlertDialog(
            onDismissRequest = { showRationale = false },
            title = { Text("需要音频访问权限") },
            text = { Text("用于扫描并播放手机里的本地音频，仅读取音频文件，不会修改或删除任何内容。") },
            confirmButton = {
                TextButton(onClick = {
                    showRationale = false
                    permissionLauncher.launch(notifPermission)
                }) { Text("去授权") }
            },
            dismissButton = {
                TextButton(onClick = { showRationale = false }) { Text("暂不") }
            },
        )
    }
}
