package com.galigalimusic.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.galigalimusic.data.local.AppDatabase
import com.galigalimusic.data.remote.BilibiliApi
import com.galigalimusic.data.repository.PlaylistRepository
import com.galigalimusic.viewmodel.PlayerViewModel
import com.galigalimusic.viewmodel.SearchViewModel
import com.galigalimusic.ui.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SearchScreen(
    searchVm: SearchViewModel,
    playerVm: PlayerViewModel,
    db: AppDatabase,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { PlaylistRepository(db) }
    val playlists by repo.observePlaylists().collectAsState(initial = emptyList())
    var addTarget by remember { mutableStateOf<BilibiliApi.Song?>(null) }
    var newPlaylistName by remember { mutableStateOf("") }
    val query by searchVm.query.collectAsState()
    val results by searchVm.results.collectAsState()
    val suggestions by searchVm.suggestions.collectAsState()
    val loading by searchVm.loading.collectAsState()
    val loadingMore by searchVm.loadingMore.collectAsState()
    val error by searchVm.error.collectAsState()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    // 滚动到倒数第 3 项时自动加载下一页
    LaunchedEffect(listState, results.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { lastVisible ->
                if (results.isNotEmpty() && lastVisible >= results.size - 3 && !loading && !loadingMore) {
                    searchVm.loadMore()
                }
            }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        Text("搜索", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = searchVm::setQuery,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索 B 站音频 / 视频，或粘贴 BV 号") },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            trailingIcon = {
                FilledIconButton(onClick = { searchVm.search() }) {
                    Text("搜")
                }
            }
        )
        if (suggestions.isNotEmpty() && !loading) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    suggestions.forEach { suggestion ->
                        Text(
                            suggestion.value,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    searchVm.setQuery(suggestion.value)
                                    searchVm.search()
                                }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (error != null) {
            Text(
                "⚠️ $error",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable(onClick = onOpenSettings),
            )
        } else if (results.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "搜一首试试，比如「 Shape Of You 」",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(results) { song ->
                    SongRow(
                        song,
                        onClick = { playerVm.play(song) },
                        onPlayNext = {
                            playerVm.playNextInQueue(
                                song.bvid, song.cid, song.title,
                                song.author, song.coverUrl, song.durationSec,
                            )
                            android.widget.Toast.makeText(context, "将作为下一首播放", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        onAddToPlaylist = { addTarget = song },
                        onEnqueue = {
                            playerVm.enqueueLater(
                                song.bvid, song.cid, song.title,
                                song.author, song.coverUrl, song.durationSec,
                            )
                            android.widget.Toast.makeText(
                                context, "已加入播放队列", android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
                if (loadingMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
    addTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { addTarget = null },
            title = { Text("加入歌单") },
            text = {
                Column {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        label = { Text("新建歌单名称（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = {
                        val name = newPlaylistName.trim()
                        if (name.isNotEmpty()) scope.launch {
                            val id = withContext(Dispatchers.IO) { repo.create(name) }
                            withContext(Dispatchers.IO) { repo.addSong(id, target, target.cid) }
                            newPlaylistName = ""
                            addTarget = null
                            withContext(Dispatchers.Main) {
                                android.widget.Toast.makeText(context, "已加入新歌单「$name」", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) { Text("新建歌单并加入") }
                    playlists.forEach { pl ->
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { repo.addSong(pl.id, target, target.cid) }
                                addTarget = null
                                withContext(Dispatchers.Main) {
                                    android.widget.Toast.makeText(context, "已加入「${pl.title}」", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) { Text(pl.title) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun SongRow(
    song: BilibiliApi.Song,
    onClick: () -> Unit,
    onEnqueue: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = song.coverUrl,
                contentDescription = null,
                modifier = Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${song.author} · ${formatDuration(song.durationSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            IconButton(onClick = onPlayNext) { Text("▶", color = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = onAddToPlaylist) {
                Icon(Icons.Rounded.PlaylistAdd, contentDescription = "加入歌单", tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = onEnqueue) { Text("＋", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** 时长格式化见 [com.galigalimusic.ui.formatDuration]（全工程统一实现） */