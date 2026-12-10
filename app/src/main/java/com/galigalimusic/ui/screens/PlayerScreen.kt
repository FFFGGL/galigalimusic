package com.galigalimusic.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import com.galigalimusic.ui.theme.ThemeEngine
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.material3.CircularProgressIndicator
import coil.compose.AsyncImage
import com.galigalimusic.data.remote.BiliSession
import com.galigalimusic.data.remote.BilibiliSocial
import com.galigalimusic.viewmodel.PlayerViewModel
import com.galigalimusic.ui.formatMs
import com.galigalimusic.ui.formatDuration
import kotlinx.coroutines.launch

/**
 * 全屏播放页（方案 B-②）：强调色氛围背景 + 28dp 圆角封面 + 歌词区 +
 * 进度/控制 + 底部常驻「声音增强」状态条。
 */
@Composable
fun PlayerScreen(
    playerVm: PlayerViewModel,
    onBack: () -> Unit,
    onOpenLyrics: () -> Unit = {},
) {
    val current by playerVm.current.collectAsState()
    val playback by playerVm.playback.collectAsState()
    val resolving by playerVm.resolving.collectAsState()
    val history by playerVm.history.collectAsState()
    val queue by playerVm.queue.collectAsState()
    val sleepRemaining by playerVm.sleepRemainingSec.collectAsState()
    val sleepTracks by playerVm.sleepTracksRemaining.collectAsState()
    val boostOn by playerVm.volumeBoost.collectAsState()
    var seeking by remember { mutableStateOf<Float?>(null) }

    val cur = current
    val cs = MaterialTheme.colorScheme
    var showSleepTimer by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showSkipDialog by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    var showSocial by remember { mutableStateOf(false) }
    // 页面风格：经典 / 沉浸 / 极简（本地 remember，不持久化），控制信息密度与封面大小
    var pageStyle by remember { mutableStateOf(PlayerStyle.CLASSIC) }
    // 滚动弹幕：开关 + 透明度 + 当前分P 弹幕池（仅 B 站音源）
    var danmakuOn by remember { mutableStateOf(false) }
    var danmakuAlpha by remember { mutableStateOf(0.85f) }
    var danmakuPool by remember { mutableStateOf<List<BilibiliSocial.DanmakuItem>>(emptyList()) }
    var danmakuPoolCid by remember { mutableStateOf(0L) }
    val biliBvid = cur?.bvid.orEmpty()
    val isBiliTrack = biliBvid.isNotEmpty() && !biliBvid.startsWith("ext:")
    val danmakuCid = cur?.cid ?: 0L
    LaunchedEffect(danmakuOn, danmakuCid, isBiliTrack) {
        if (!danmakuOn || !isBiliTrack || danmakuCid <= 0L) return@LaunchedEffect
        if (danmakuPoolCid == danmakuCid) return@LaunchedEffect
        runCatching { BilibiliSocial.danmaku(danmakuCid) }
            .onSuccess { danmakuPool = it; danmakuPoolCid = danmakuCid }
            .onFailure { danmakuPool = emptyList(); danmakuPoolCid = danmakuCid }
    }

    // 进页面时与服务对齐（倍速/单曲循环/增益可能在进程重启后丢失）
    LaunchedEffect(Unit) { playerVm.syncState() }

    // 解析失败/播放器未就绪等一次性提示：用本地快照展示，再清 VM 侧状态
    var errorSnack by remember { mutableStateOf<String?>(null) }
    val errorMsg by playerVm.errorMessage.collectAsState()
    LaunchedEffect(errorMsg) {
        errorMsg?.let {
            errorSnack = it
            playerVm.clearError()
        }
    }
    // B6：追更订阅结果提示（复用错误条样式，5 秒自动消失）
    val subscribeMsg by playerVm.subscribeMsg.collectAsState()
    LaunchedEffect(subscribeMsg) {
        subscribeMsg?.let {
            errorSnack = it
            playerVm.consumeSubscribeMsg()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        cs.primaryContainer.copy(alpha = 0.9f),
                        cs.surface,
                        cs.background,
                    )
                )
            ),
    ) {
        // namida 风格动画背景：缓慢漂移的强调色光斑，垫在封面模糊层下
        val animBgEnabled by ThemeEngine.animatedBackground.collectAsState()
        com.galigalimusic.ui.components.AnimatedBackground(
            accent = cs.primary,
            enabled = animBgEnabled,
        )

        // 封面模糊铺底（namida 风格）：整屏一层高度虚化的封面，
        // 让播放页有「沉浸在封面颜色里」的氛围，而不是纯色渐变。
        // 只在有封面时绘制，且透明度压到 0.28，保证文字对比度不被吃掉。
        val coverForBg = current?.coverUrl
        if (!coverForBg.isNullOrBlank()) {
            AsyncImage(
                model = coverForBg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.55f }
                    .blur(56.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                cs.background.copy(alpha = 0.22f),
                                cs.background.copy(alpha = 0.58f),
                                cs.background.copy(alpha = 0.94f),
                            )
                        )
                    ),
            )
        }
        // 一次性错误条（解析失败/播放器未就绪），5 秒后自动消失
        val snack = errorSnack
        if (snack != null) {
            LaunchedEffect(snack) {
                kotlinx.coroutines.delay(5000)
                errorSnack = null
            }
            Surface(
                color = cs.errorContainer,
                contentColor = cs.onErrorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    snack,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                // 全面屏：内容避开状态栏与手势条，背景仍铺满整屏
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 顶栏：返回 + 播放模式（循环→随机→单曲循环）
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = cs.onSurface,
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { showSleepTimer = true }) {
                    Icon(
                        Icons.Rounded.Timer,
                        contentDescription = "定时关闭",
                        tint = if (sleepRemaining > 0 || sleepTracks > 0) cs.primary else cs.onSurfaceVariant,
                    )
                }
                // 播放队列入口（有待播项时高亮）
                IconButton(onClick = { showQueue = true }) {
                    Icon(
                        Icons.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = if (queue.isNotEmpty()) cs.primary else cs.onSurfaceVariant,
                    )
                }
                // B 站互动入口（评论/弹幕/三连）；外部音源不提供
                if (cur?.bvid?.startsWith("ext:") != true && !cur?.bvid.isNullOrEmpty()) {
                    IconButton(onClick = { showSocial = true }) {
                        Icon(
                            Icons.Rounded.ChatBubbleOutline,
                            contentDescription = "评论 / 弹幕 / 三连",
                            tint = cs.onSurfaceVariant,
                        )
                    }
                }
                // B6 追更：订阅/退订当前合集（已订阅高亮；外部音源不支持）
                if (cur?.bvid?.startsWith("ext:") != true && !cur?.bvid.isNullOrEmpty()) {
                    val subscribedBvids by playerVm.subscribedBvids.collectAsState()
                    val isSubscribed = subscribedBvids.contains(cur?.bvid)
                    IconButton(onClick = { playerVm.toggleSubscribeCurrent() }) {
                        Icon(
                            Icons.Rounded.NotificationsActive,
                            contentDescription = "追更订阅",
                            tint = if (isSubscribed) cs.primary else cs.onSurfaceVariant,
                        )
                    }
                }
                val playMode by playerVm.playMode.collectAsState()
                var downloadMessage by remember { mutableStateOf("") }
                // 外部音源（本地/AList）没有 B 站直链，无离线下载概念
                if (cur?.bvid?.startsWith("ext:") != true) {
                    IconButton(onClick = { playerVm.downloadCurrent { downloadMessage = it } }) {
                        Text("↓", color = cs.primary, style = MaterialTheme.typography.titleMedium)
                    }
                }
                IconButton(onClick = { playerVm.cyclePlayMode() }) {
                    Icon(
                        imageVector = when (playMode) {
                            com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.REPEAT_ALL ->
                                Icons.Rounded.Repeat
                            com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.SHUFFLE ->
                                Icons.Rounded.Shuffle
                            com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.REPEAT_ONE ->
                                Icons.Rounded.RepeatOne
                        },
                        contentDescription = when (playMode) {
                            com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.REPEAT_ALL -> "列表循环"
                            com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.SHUFFLE -> "随机播放"
                            com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.REPEAT_ONE -> "单曲循环"
                        },
                        tint = if (playMode == com.galigalimusic.viewmodel.PlayerViewModel.PlayMode.REPEAT_ALL)
                            cs.onSurfaceVariant else cs.primary,
                    )
                }
            }

            if (cur == null) {
                Spacer(Modifier.height(120.dp))
                Text("还没有在播放", color = cs.onSurfaceVariant)
                Text(
                    "去搜索或从历史里挑一首吧",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                return@Column
            }

            // 右上角快捷区：页面风格切换 + 弹幕开关（外部音源不显示弹幕）
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = cs.surfaceContainerHighest,
                    contentColor = cs.onSurfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.clickable { pageStyle = pageStyle.next() },
                ) {
                    Text(
                        "风格 · ${pageStyle.label()}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                if (isBiliTrack) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = if (danmakuOn) cs.primary else cs.surfaceContainerHighest,
                        contentColor = if (danmakuOn) cs.onPrimary else cs.onSurfaceVariant,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.clickable { danmakuOn = !danmakuOn },
                    ) {
                        Text(
                            if (danmakuOn) "弹幕 开" else "弹幕 关",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // 多形态布局：宽屏（≥840dp）左信息右播放控制，窄屏保持单栏
            val skipHead by playerVm.skipHeadSec.collectAsState()
            val skipTail by playerVm.skipTailSec.collectAsState()
            val pages by playerVm.pages.collectAsState()
            val onSeekCommit: () -> Unit = {
                seeking?.let { f -> playerVm.seekTo((f * playback.durationMs).toLong()) }
                seeking = null
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val wide = this.maxWidth >= 840.dp
                val wideWidth = this.maxWidth
                if (wideWidth >= 840.dp) {
                  Box(modifier = Modifier.fillMaxWidth()) {
                    // namida 风格大屏播放页：三栏（封面信息 / 控制+波形 / 队列），
                    // ≥1200dp 才出第三栏，840~1200dp 用两栏。
                    val triple = wideWidth >= 1200.dp
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        PlayerMainContent(
                            cur = cur,
                            resolving = resolving,
                            cs = cs,
                            playerVm = playerVm,
                            coverSize = pageStyle.coverSize(wide = wide),
                            onOpenSkipDialog = { showSkipDialog = true },
                            onOpenPages = { showPages = true },
                            style = pageStyle,
                            modifier = Modifier.weight(if (triple) 0.85f else 0.92f),
                        )
                        PlayerBottomSection(
                            playerVm = playerVm,
                            playback = playback,
                            cs = cs,
                            seeking = seeking,
                            onSeekingChange = { seeking = it },
                            onSeekCommit = onSeekCommit,
                            boostOn = boostOn,
                            hasHistory = history.isNotEmpty(),
                            onOpenLyrics = onOpenLyrics,
                            lyricHeight = pageStyle.lyricHeight(wide = wide),
                            style = pageStyle,
                            modifier = Modifier.weight(if (triple) 1.0f else 1.08f),
                        )
                        if (triple) {
                            QueuePane(playerVm = playerVm, cs = cs, modifier = Modifier.weight(0.8f))
                        }
                    }
                    if (danmakuOn && isBiliTrack && danmakuPool.isNotEmpty()) {
                        DanmakuOverlay(
                            items = danmakuPool,
                            positionMs = playback.positionMs,
                            isPlaying = playback.isPlaying,
                            alpha = danmakuAlpha,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                  }
                } else {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            PlayerMainContent(
                                cur = cur,
                                resolving = resolving,
                                cs = cs,
                                playerVm = playerVm,
                                coverSize = pageStyle.coverSize(wide = false),
                                onOpenSkipDialog = { showSkipDialog = true },
                                onOpenPages = { showPages = true },
                                style = pageStyle,
                            )
                            PlayerBottomSection(
                                playerVm = playerVm,
                                playback = playback,
                                cs = cs,
                                seeking = seeking,
                                onSeekingChange = { seeking = it },
                                onSeekCommit = onSeekCommit,
                                boostOn = boostOn,
                                hasHistory = history.isNotEmpty(),
                                onOpenLyrics = onOpenLyrics,
                                lyricHeight = pageStyle.lyricHeight(wide = false),
                                style = pageStyle,
                            )
                        }
                        // 弹幕层覆盖封面/歌词区域；无手势修饰符，点击穿透到下层控件
                        if (danmakuOn && isBiliTrack && danmakuPool.isNotEmpty()) {
                            DanmakuOverlay(
                                items = danmakuPool,
                                positionMs = playback.positionMs,
                                isPlaying = playback.isPlaying,
                                alpha = danmakuAlpha,
                                modifier = Modifier.matchParentSize(),
                            )
                        }
                    }
                }
            }
            // 弹窗：跳头尾 / 选集 / 队列 / 定时（布局无关，挂主作用域）
            if (showSkipDialog) {
                SkipHeadTailDialog(
                    headSec = skipHead,
                    tailSec = skipTail,
                    onPick = { h, t ->
                        playerVm.setSkipHeadTail(h, t)
                        showSkipDialog = false
                    },
                    onDismiss = { showSkipDialog = false },
                )
            }
            if (showPages) {
                val curCid = cur.cid
                PagesSheet(
                    pages = pages,
                    currentCid = curCid,
                    onPick = {
                        playerVm.playPage(it)
                        showPages = false
                    },
                    onDismiss = { showPages = false },
                )
            }
            if (showQueue) {
                QueueSheet(
                    queue = queue,
                    currentBvid = cur?.bvid,
                    currentCid = cur?.cid,
                    onPlay = { playerVm.playQueueItem(it); showQueue = false },
                    onMove = { id, delta -> playerVm.moveInQueue(id, delta) },
                    onRemove = { playerVm.removeFromQueue(it) },
                    onClear = { playerVm.clearQueue() },
                    onDismiss = { showQueue = false },
                )
            }
            if (showSleepTimer) {
                SleepTimerDialog(
                    remainingSec = sleepRemaining,
                    tracksRemaining = sleepTracks,
                    onPick = { minutes ->
                        if (minutes > 0) playerVm.setSleepTimer(minutes) else playerVm.clearSleepTimer()
                        showSleepTimer = false
                    },
                    onPickTracks = { n ->
                        playerVm.setSleepTimerTracks(n)
                        showSleepTimer = false
                    },
                    onDismiss = { showSleepTimer = false },
                )
            }
            if (showSocial) {
                val socialCur = cur
                if (socialCur != null && socialCur.bvid.isNotEmpty() && !socialCur.bvid.startsWith("ext:")) {
                    BiliSocialSheet(
                        bvid = socialCur.bvid,
                        cid = socialCur.cid,
                        title = socialCur.title,
                        danmakuOn = danmakuOn,
                        onDanmakuOn = { danmakuOn = it },
                        danmakuAlpha = danmakuAlpha,
                        onDanmakuAlpha = { danmakuAlpha = it },
                        onDismiss = { showSocial = false },
                    )
                }
            }
        }
    }
}

/** 时长格式化统一实现在 [com.galigalimusic.ui.formatMs] */

/**
 * 本地识别按钮：无字幕时的兜底。状态机驱动文案与进度（模型下载/音频下载/解码/推理）。
 */
@Composable
fun RecognizeButton(
    state: com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState,
    progress: Int,
    msg: String,
    onClick: () -> Unit,
    onCancel: () -> Unit = {},
    canRecognize: Boolean = true,
) {
    val busy = state in setOf(
        com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DOWNLOADING_MODEL,
        com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DOWNLOADING_AUDIO,
        com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DECODING,
        com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.TRANSCRIBING,
    )
    val cs = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                color = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable(enabled = !busy && canRecognize) { onClick() },
            ) {
                Text(
                    if (!canRecognize) "本地/网盘音源暂不支持识别" else if (busy) "识别中…" else "🎤 本地识别生成歌词",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            // 识别可能跑十几分钟，必须能中途停（已识别部分会保留）
            if (busy) {
                Surface(
                    color = cs.surfaceContainerHigh,
                    contentColor = cs.onSurfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.clickable { onCancel() },
                ) {
                    Text(
                        "取消",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        if (busy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                when (state) {
                    com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DOWNLOADING_MODEL ->
                        "下载识别模型 $progress%（约 78MB，仅首次）"
                    com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DOWNLOADING_AUDIO ->
                        "下载音频 $progress%"
                    com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DECODING -> "解码音频…"
                    com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.TRANSCRIBING ->
                        "本地识别中 $progress%（离线，请稍候）"
                    else -> ""
                },
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }
        if (state == com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.DONE) {
            Spacer(Modifier.height(4.dp))
            Text(
                msg.ifEmpty { "识别完成 ✓" },
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary,
            )
        }
        if (state == com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.ERROR) {
            Spacer(Modifier.height(4.dp))
            Text(msg, style = MaterialTheme.typography.labelSmall, color = cs.error)
        }
    }
}

/**
 * 跳过头尾设置：有声书每集固定长度的片头曲/片尾曲，全局秒数，持久化。
 */
@Composable
private fun SkipHeadTailDialog(
    headSec: Int,
    tailSec: Int,
    onPick: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var head by remember { mutableStateOf(headSec) }
    var tail by remember { mutableStateOf(tailSec) }
    val headOptions = listOf(0, 5, 10, 15, 30, 60)
    val tailOptions = listOf(0, 5, 10, 15, 20)

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳过片头片尾") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("片头（起播自动跳过）", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    headOptions.forEach { s ->
                        FilledTonalButton(
                            onClick = { head = s },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (head == s) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.width(56.dp),
                        ) { Text(if (s == 0) "关" else "${s}s") }
                    }
                }
                Text("片尾（提前切下一集）", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    tailOptions.forEach { s ->
                        FilledTonalButton(
                            onClick = { tail = s },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (tail == s) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.width(56.dp),
                        ) { Text(if (s == 0) "关" else "${s}s") }
                    }
                }
                Text(
                    "对所有视频生效；A↔B 循环进行时优先 AB。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(head, tail) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 定时关闭对话框：15/30/60/90 分钟；已设置时显示剩余并可取消。
 */
@Composable
private fun SleepTimerDialog(
    remainingSec: Long,
    tracksRemaining: Int,
    onPick: (Int) -> Unit,
    onPickTracks: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("定时关闭") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (remainingSec > 0) {
                    Text(
                        "已设置：剩余 " + formatMs(remainingSec * 1000),
                        color = cs.primary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (tracksRemaining > 0) {
                    Text(
                        "已设置：再听 $tracksRemaining 集后停止",
                        color = cs.primary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text("按时间", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(15, 30, 60, 90).forEach { m ->
                        FilledTonalButton(onClick = { onPick(m) }) { Text("$m 分钟") }
                    }
                }
                Text("按集数", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(1, 2, 3, 5).forEach { n ->
                        FilledTonalButton(onClick = { onPickTracks(n) }) { Text("$n 集") }
                    }
                }
                if (remainingSec > 0 || tracksRemaining > 0) {
                    TextButton(onClick = { onPick(0) }) { Text("取消定时") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/**
 * 分P 选集面板（Plan B 下拉弹层）：列出全部分P，当前项高亮，点击切换播放。
 * 非 private：歌词页（LyricsScreen）也复用它做「分P 选择列表」。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PagesSheet(
    pages: List<com.galigalimusic.data.remote.BilibiliApi.VideoPage>,
    currentCid: Long,
    onPick: (com.galigalimusic.data.remote.BilibiliApi.VideoPage) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cs.surfaceContainerHigh,
    ) {
        Text(
            "选集 · 共 ${pages.size}P",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        LazyColumn(modifier = Modifier.fillMaxWidth().height(420.dp)) {
            itemsIndexed(pages) { _, page ->
                val active = page.cid == currentCid
                Surface(
                    color = if (active) cs.secondaryContainer else Color.Transparent,
                    contentColor = if (active) cs.onSecondaryContainer else cs.onSurface,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .clickable { onPick(page) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "P${page.page}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.width(46.dp),
                        )
                        Text(
                            page.part,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            formatDuration(page.durationSec),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/**
 * 播放队表面板：稍后播放/下一首播放的待播列表。
 * 点行立即播放；上下箭头调序；× 移除；右上角清空。
 * 播放中/当前项高亮；队列会在 skipNext 与自然播完时自动弹队首。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(
    queue: List<com.galigalimusic.data.local.QueueEntity>,
    currentBvid: String?,
    currentCid: Long?,
    onPlay: (com.galigalimusic.data.local.QueueEntity) -> Unit,
    onMove: (Long, Int) -> Unit,
    onRemove: (Long) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cs.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "播放队列 · ${queue.size} 首",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (queue.isNotEmpty()) {
                TextButton(onClick = onClear) { Text("清空") }
            }
        }
        if (queue.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().height(160.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "队列为空\n在搜索/歌单里点「+ 稍后播放」加入",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(420.dp)) {
                itemsIndexed(queue) { index, item ->
                    val active = item.bvid == currentBvid && item.cid == currentCid
                    Surface(
                        color = if (active) cs.secondaryContainer else Color.Transparent,
                        contentColor = if (active) cs.onSecondaryContainer else cs.onSurface,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 3.dp)
                            .clickable { onPlay(item) },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) cs.primary else cs.onSurfaceVariant,
                                modifier = Modifier.width(28.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (active) {
                                    Text(
                                        "播放中",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary,
                                    )
                                } else if (item.author.isNotEmpty()) {
                                    Text(
                                        item.author,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onMove(item.id, -1) },
                                enabled = index > 0,
                            ) {
                                Icon(
                                    Icons.Rounded.ArrowUpward,
                                    contentDescription = "上移",
                                    tint = if (index > 0) cs.onSurfaceVariant else cs.outlineVariant,
                                )
                            }
                            IconButton(
                                onClick = { onMove(item.id, +1) },
                                enabled = index < queue.lastIndex,
                            ) {
                                Icon(
                                    Icons.Rounded.ArrowDownward,
                                    contentDescription = "下移",
                                    tint = if (index < queue.lastIndex) cs.onSurfaceVariant else cs.outlineVariant,
                                )
                            }
                            IconButton(onClick = { onRemove(item.id) }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "移出队列",
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

/**
 * 歌词面板：当前行高亮放大，其余半透明；随播放自动滚动；点击行 seek 到该行起点。
 */@Composable
private fun LyricPanel(
    lyrics: List<com.galigalimusic.data.remote.BilibiliApi.LrcLine>,
    state: com.galigalimusic.viewmodel.PlayerViewModel.LyricsState,
    positionMs: Long,
    fontScale: Float = 1f,
    onOpenLyrics: () -> Unit,
    recognizeState: com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState,
    recognizeProgress: Int,
    recognizeMsg: String,
    onRecognize: () -> Unit,
    onCancelRecognize: () -> Unit = {},
    canRecognize: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.clickable(onClick = onOpenLyrics),
        color = cs.surfaceContainer.copy(alpha = 0.55f),
        contentColor = cs.onSurfaceVariant,
        shape = RoundedCornerShape(18.dp),
    ) {
        when {
            state == com.galigalimusic.viewmodel.PlayerViewModel.LyricsState.LOADING -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在获取 AI 字幕…", style = MaterialTheme.typography.labelSmall)
                }
            }
            state == com.galigalimusic.viewmodel.PlayerViewModel.LyricsState.NONE -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("暂无字幕", style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(8.dp))
                        RecognizeButton(
                            state = recognizeState,
                            progress = recognizeProgress,
                            msg = recognizeMsg,
                            onClick = onRecognize,
                            onCancel = onCancelRecognize,
                            canRecognize = canRecognize,
                        )
                    }
                }
            }
            else -> {
                // 紧凑预览：当前句居中放大；点行进整页歌词（整页内点行才是 seek）
                Column(Modifier.fillMaxSize()) {
                    com.galigalimusic.ui.components.LyricScroll(
                        lyrics = lyrics,
                        positionMs = positionMs,
                        activeColor = cs.primary,
                        idleColor = cs.onSurfaceVariant.copy(alpha = 0.5f),
                        activeSize = 15.sp * fontScale,
                        idleSize = 11.sp * fontScale,
                        onSeek = { onOpenLyrics() },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    when (recognizeState) {
                        com.galigalimusic.viewmodel.PlayerViewModel.RecognizeState.TRANSCRIBING -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LinearProgressIndicator(
                                    progress = { recognizeProgress / 100f },
                                    modifier = Modifier.weight(1f).height(3.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "识别中 $recognizeProgress%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        // 完成后提示「共 N 句（仅前 20 分钟）」，10 秒后由 VM 清空 msg：
                        // 长音频只识别前一段，不告诉用户会以为是整集都识别了。
                        // 只判 msg 非空而不判 DONE 状态——状态会被定时器先复位，
                        // 之前绑在 DONE 上导致提示根本来不及显示。
                        else -> {
                            if (recognizeMsg.isNotEmpty()) {
                                Text(
                                    recognizeMsg,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 播放页主体上半部分（封面 + 曲目信息 + 功能 pills）。
 */
@Composable
private fun PlayerMainContent(
    cur: PlayerViewModel.Current,
    resolving: Boolean,
    cs: androidx.compose.material3.ColorScheme,
    playerVm: PlayerViewModel,
    coverSize: androidx.compose.ui.unit.Dp,
    onOpenSkipDialog: () -> Unit,
    onOpenPages: () -> Unit,
    style: PlayerStyle = PlayerStyle.CLASSIC,
    modifier: Modifier = Modifier,
) {
    val pages by playerVm.pages.collectAsState()
    val speed by playerVm.speed.collectAsState()
    val abA by playerVm.abPointA.collectAsState()
    val abB by playerVm.abPointB.collectAsState()
    val skipHead by playerVm.skipHeadSec.collectAsState()
    val skipTail by playerVm.skipTailSec.collectAsState()
    val lyricsState by playerVm.lyricsState.collectAsState()

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 封面
        Box {
            if (cur.coverUrl.isBlank()) {
                Box(
                    modifier = Modifier
                        .size(coverSize)
                        .clip(RoundedCornerShape(28.dp))
                        .background(cs.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("♪", style = MaterialTheme.typography.displayMedium, color = cs.primary)
                }
            } else {
                AsyncImage(
                    model = cur.coverUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .size(coverSize)
                        .clip(RoundedCornerShape(28.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            if (resolving) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(44.dp),
                    color = cs.primary,
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            cur.title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            color = cs.onSurface,
        )
        // 信息密度：极简隐藏作者与操作胶囊；沉浸只保留第一行胶囊
        if (style != PlayerStyle.MINIMAL) {
        Spacer(Modifier.height(2.dp))
        Text(
            cur.author,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )

        // 当前分P 醒目提示 + 倍速 + 选集入口
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            if (cur.pageLabel.isNotEmpty()) {
                Surface(
                    color = cs.primary,
                    contentColor = cs.onPrimary,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        "▶ 正在播放 · ${cur.pageLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            Surface(
                color = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable { playerVm.cycleSpeed() },
            ) {
                Text(
                    "${speed}x",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            if (pages.size > 1) {
                Surface(
                    color = cs.secondaryContainer,
                    contentColor = cs.onSecondaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.clickable { onOpenPages() },
                ) {
                    Text(
                        "≡ 选集 · 共 ${pages.size}P",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }

        if (style == PlayerStyle.CLASSIC) {
        // AB 循环 + 跳过头尾 + 字幕偏移/来源（第二行 pills）
        Spacer(Modifier.height(6.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            Surface(
                color = if (abA != null && abB != null) cs.primary else cs.secondaryContainer,
                contentColor = if (abA != null && abB != null) cs.onPrimary else cs.onSecondaryContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable { playerVm.abStep() },
            ) {
                Text(
                    when {
                        abA == null -> "A↔B 循环 · 关"
                        abB == null -> "A ${formatMs(abA ?: 0L)} · 点此设 B"
                        else -> "A↔B ${formatMs(abA ?: 0L)}~${formatMs(abB ?: 0L)} · 清除"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            Surface(
                color = if (skipHead > 0 || skipTail > 0) cs.tertiary else cs.secondaryContainer,
                contentColor = if (skipHead > 0 || skipTail > 0) cs.onTertiary else cs.onSecondaryContainer,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable { onOpenSkipDialog() },
            ) {
                Text(
                    if (skipHead > 0 || skipTail > 0) "跳头尾 ${skipHead}s/${skipTail}s"
                    else "跳头尾 · 关",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            // 歌词偏移：听书场景延迟字幕很常见，播放页也要能顺手调，不必进整页歌词
            if (lyricsState == PlayerViewModel.LyricsState.LOADED) {
                val offsetMs by playerVm.lyricOffsetMs.collectAsState()
                Surface(
                    color = if (offsetMs != 0L) cs.primary else cs.secondaryContainer,
                    contentColor = if (offsetMs != 0L) cs.onPrimary else cs.onSecondaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.clickable {
                        if (offsetMs != 0L) playerVm.resetLyricOffset()
                        else playerVm.adjustLyricOffset(500L)
                    },
                ) {
                    Text(
                        if (offsetMs == 0L) "字幕偏移" else "偏移 ${if (offsetMs > 0) "+" else ""}${offsetMs / 1000.0}s · 点此归零",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            // 歌词来源 + 切源：让用户清楚现在用的是官方字幕还是本地识别，
            // 且能一键互换（两者共存，不是覆盖关系）
            val lyricsSrc by playerVm.lyricsSource.collectAsState()
            if (lyricsState == PlayerViewModel.LyricsState.LOADED && lyricsSrc != null) {
                val isWhisper =
                    lyricsSrc == com.galigalimusic.whisper.WhisperLocal.LyricSource.WHISPER
                // 已校正版是最高优先级来源，不参与「官方↔识别」互换
                val isEdited =
                    lyricsSrc == com.galigalimusic.whisper.WhisperLocal.LyricSource.EDITED
                val canSwitch = playerVm.hasLocalLyrics() && !isEdited
                Surface(
                    color = if (isWhisper || isEdited) cs.tertiary else cs.secondaryContainer,
                    contentColor = if (isWhisper || isEdited) cs.onTertiary else cs.onSecondaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.clickable(enabled = canSwitch) {
                        playerVm.switchLyricSource()
                    },
                ) {
                    Text(
                        when {
                            isEdited -> "已校正字幕"
                            !canSwitch -> if (isWhisper) "本地识别字幕" else "B站字幕"
                            isWhisper -> "本地识别 · 换回官方"
                            else -> "B站官方 · 用本地识别"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }
        }
        }
    }
}

/**
 * 播放页主体下半部分（歌词 + 进度 + 控制行 + 声音增强条）。
 */
@Composable
private fun PlayerBottomSection(
    playerVm: PlayerViewModel,
    playback: PlayerViewModel.Playback,
    cs: androidx.compose.material3.ColorScheme,
    seeking: Float?,
    onSeekingChange: (Float?) -> Unit,
    onSeekCommit: () -> Unit,
    boostOn: Boolean,
    hasHistory: Boolean,
    onOpenLyrics: () -> Unit,
    lyricHeight: androidx.compose.ui.unit.Dp,
    style: PlayerStyle = PlayerStyle.CLASSIC,
    modifier: Modifier = Modifier,
) {
    // 歌词区：B 站 AI 字幕优先，随播放居中滚动；点击进整页歌词
    val lyrics by playerVm.lyrics.collectAsState()
    val lyricsState by playerVm.lyricsState.collectAsState()
    val recognizeState by playerVm.recognizeState.collectAsState()
    val recognizeProgress by playerVm.recognizeProgress.collectAsState()
    val recognizeMsg by playerVm.recognizeMsg.collectAsState()
    val fontScale by playerVm.lyricFontScale.collectAsState()
    val currentForRecognize by playerVm.current.collectAsState()
    val waveformPeaks by playerVm.waveform.collectAsState()
    val canRecognize = (currentForRecognize?.cid ?: 0L) > 0L

    Column(modifier = modifier.fillMaxWidth()) {
        Spacer(Modifier.height(14.dp))
        LyricPanel(
            lyrics = lyrics,
            state = lyricsState,
            positionMs = playback.positionMs + playerVm.lyricOffsetMs.collectAsState().value,
            fontScale = fontScale,
            onOpenLyrics = onOpenLyrics,
            recognizeState = recognizeState,
            recognizeProgress = recognizeProgress,
            recognizeMsg = recognizeMsg,
            onRecognize = { playerVm.recognizeLocally() },
            onCancelRecognize = { playerVm.cancelRecognize() },
            canRecognize = canRecognize,
            modifier = Modifier
                .fillMaxWidth()
                .height(lyricHeight),
        )

        // 进度
        Spacer(Modifier.height(18.dp))
        val sliderValue = seeking
            ?: if (playback.durationMs > 0) {
                (playback.positionMs.toFloat() / playback.durationMs).coerceIn(0f, 1f)
            } else 0f
        // namida 风格频谱可视化器（可选，需录音权限）
        val spectrumEnabled by ThemeEngine.spectrumVisualizer.collectAsState()
        if (spectrumEnabled) {
            val sessionId = runCatching {
                com.galigalimusic.PlaybackConnection.service.value?.audioSessionId() ?: 0
            }.getOrDefault(0)
            com.galigalimusic.ui.components.SpectrumVisualizer(
                audioSessionId = sessionId,
                enabled = spectrumEnabled,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        // namida 风格波形进度条（真实峰值优先，未算完时按曲目 seed 生成伪波形；拖动/点按可 seek）
        com.galigalimusic.ui.components.WaveformSeekBar(
            progress = sliderValue,
            seed = (currentForRecognize?.bvid ?: "") + "|" + (currentForRecognize?.cid ?: 0L),
            peaks = waveformPeaks,
            barCount = 140,
            enabled = playback.durationMs > 0,
            onSeekPreview = { f ->
                if (playback.durationMs > 0) onSeekingChange(f)
            },
            onSeekCommit = { f ->
                if (playback.durationMs > 0) {
                    onSeekingChange(f)
                    onSeekCommit()
                }
            },
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                formatMs(playback.positionMs),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "-" + formatMs((playback.durationMs - playback.positionMs).coerceAtLeast(0)),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }

        // 控制行
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { playerVm.skipPrevious() }, enabled = hasHistory) {
                Icon(
                    Icons.Rounded.SkipPrevious,
                    contentDescription = "上一首",
                    tint = cs.onSurface,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(Modifier.width(18.dp))
            // 26dp 圆角方形主按钮（设计稿样式）
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = cs.primary,
                contentColor = cs.onPrimary,
                modifier = Modifier.size(64.dp),
            ) {
                IconButton(onClick = { playerVm.toggle() }) {
                    Icon(
                        if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playback.isPlaying) "暂停" else "播放",
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            Spacer(Modifier.width(18.dp))
            IconButton(onClick = { playerVm.skipNext() }, enabled = hasHistory) {
                Icon(
                    Icons.Rounded.SkipNext,
                    contentDescription = "下一首",
                    tint = cs.onSurface,
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        Spacer(Modifier.weight(1f))

        // 底部常驻「声音增强」状态条（极简风格隐藏）
        if (style != PlayerStyle.MINIMAL) {
        Surface(
            color = cs.secondaryContainer,
            contentColor = cs.onSecondaryContainer,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (boostOn) "♪ 声音增强：音量增益 +60%" else "♪ 声音增强：关闭",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = boostOn,
                    onCheckedChange = { playerVm.setVolumeBoost(it) },
                )
            }
        }
        }
    }
}

private enum class SocialTab { COMMENTS, DANMAKU, ACTIONS }

private fun SocialTab.label(): String = when (this) {
    SocialTab.COMMENTS -> "评论"
    SocialTab.DANMAKU -> "弹幕"
    SocialTab.ACTIONS -> "三连"
}

/**
 * B 站互动弹层：评论分页、弹幕列表与点赞/收藏/投币。
 * 外部音源不会打开本弹层；写操作依赖 BiliSession 登录态与 bili_jct。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun BiliSocialSheet(
    bvid: String,
    cid: Long,
    title: String,
    danmakuOn: Boolean = false,
    onDanmakuOn: (Boolean) -> Unit = {},
    danmakuAlpha: Float = 0.85f,
    onDanmakuAlpha: (Float) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var tab by remember(bvid) { mutableStateOf(SocialTab.COMMENTS) }
    var aid by remember(bvid) { mutableStateOf<Long?>(null) }
    var comments by remember(bvid) { mutableStateOf<List<BilibiliSocial.Comment>>(emptyList()) }
    var commentsPage by remember(bvid) { mutableStateOf(1) }
    var commentsHasMore by remember(bvid) { mutableStateOf(false) }
    var commentsLoading by remember(bvid) { mutableStateOf(false) }
    var commentsError by remember(bvid) { mutableStateOf<String?>(null) }
    var danmaku by remember(bvid) { mutableStateOf<List<BilibiliSocial.DanmakuItem>>(emptyList()) }
    var danmakuLoading by remember(bvid) { mutableStateOf(false) }
    var danmakuError by remember(bvid) { mutableStateOf<String?>(null) }
    var actionBusy by remember(bvid) { mutableStateOf(false) }
    var actionStatus by remember(bvid) { mutableStateOf<String?>(null) }
    // 楼中楼：当前展开的根评论 + 子回复分页状态
    var replyRoot by remember(bvid) { mutableStateOf<BilibiliSocial.Comment?>(null) }
    var replies by remember(bvid) { mutableStateOf<List<BilibiliSocial.Comment>>(emptyList()) }
    var repliesPage by remember(bvid) { mutableStateOf(1) }
    var repliesHasMore by remember(bvid) { mutableStateOf(false) }
    var repliesLoading by remember(bvid) { mutableStateOf(false) }
    var repliesError by remember(bvid) { mutableStateOf<String?>(null) }

    fun loadComments(page: Int, append: Boolean) {
        if (commentsLoading) return
        scope.launch {
            commentsLoading = true
            commentsError = null
            runCatching {
                val targetAid = aid ?: BilibiliSocial.resolveAid(bvid).also { aid = it }
                BilibiliSocial.comments(targetAid, page)
            }.onSuccess { result ->
                comments = if (append) comments + result.items else result.items
                commentsPage = result.page
                commentsHasMore = result.hasMore
            }.onFailure { commentsError = it.message ?: "评论加载失败" }
            commentsLoading = false
        }
    }

    fun loadReplies(root: BilibiliSocial.Comment, page: Int, append: Boolean) {
        if (repliesLoading) return
        scope.launch {
            repliesLoading = true
            repliesError = null
            runCatching {
                val targetAid = aid ?: BilibiliSocial.resolveAid(bvid).also { aid = it }
                BilibiliSocial.replies(targetAid, root.id, page)
            }.onSuccess { result ->
                replies = if (append) replies + result.items else result.items
                repliesPage = result.page
                repliesHasMore = result.hasMore
            }.onFailure { repliesError = it.message ?: "回复加载失败" }
            repliesLoading = false
        }
    }

    fun openReplies(root: BilibiliSocial.Comment) {
        replyRoot = root
        replies = emptyList()
        repliesPage = 1
        repliesHasMore = false
        repliesError = null
        loadReplies(root, 1, false)
    }

    fun loadDanmaku() {
        if (danmakuLoading) return
        scope.launch {
            danmakuLoading = true
            danmakuError = null
            runCatching { BilibiliSocial.danmaku(cid) }
                .onSuccess { danmaku = it }
                .onFailure { danmakuError = it.message ?: "弹幕加载失败" }
            danmakuLoading = false
        }
    }

    fun performAction(label: String, action: suspend (Long) -> Unit) {
        if (!BiliSession.isLoggedIn()) {
            actionStatus = "请先在设置页登录 B 站账号"
            return
        }
        if (actionBusy) return
        scope.launch {
            actionBusy = true
            actionStatus = "${label}中…"
            runCatching {
                val targetAid = aid ?: BilibiliSocial.resolveAid(bvid).also { aid = it }
                action(targetAid)
            }.onSuccess { actionStatus = "${label}成功" }
                .onFailure { actionStatus = "${label}失败：${it.message ?: "未知错误"}" }
            actionBusy = false
        }
    }

    LaunchedEffect(tab, bvid) {
        when (tab) {
            SocialTab.COMMENTS -> if (comments.isEmpty() && commentsError == null) loadComments(1, false)
            SocialTab.DANMAKU -> if (danmaku.isEmpty() && danmakuError == null) loadDanmaku()
            SocialTab.ACTIONS -> Unit
        }
    }

    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cs.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                "B 站互动",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Text(
                title,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SocialTab.entries.forEach { item ->
                    Surface(
                        color = if (tab == item) cs.primary else cs.surfaceContainerHighest,
                        contentColor = if (tab == item) cs.onPrimary else cs.onSurfaceVariant,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.weight(1f).clickable {
                            tab = item
                            replyRoot = null
                        },
                    ) {
                        Text(
                            item.label(),
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            when (tab) {
                SocialTab.COMMENTS -> {
                    val root = replyRoot
                    if (root != null) {
                        // 子回复视图：返回上一级 + 根评论 + 楼中楼列表
                        Column(modifier = Modifier.fillMaxWidth()) {
                            TextButton(
                                onClick = { replyRoot = null },
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) { Text("‹ 返回评论列表") }
                            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                                SocialCommentRow(root)
                            }
                            when {
                                repliesLoading && replies.isEmpty() -> Box(
                                    modifier = Modifier.fillMaxWidth().height(300.dp),
                                    contentAlignment = Alignment.Center,
                                ) { CircularProgressIndicator() }

                                replies.isEmpty() -> SocialLoadState(
                                    message = repliesError ?: "这条评论还没有回复",
                                    onRetry = if (repliesError != null) { { loadReplies(root, 1, false) } } else null,
                                )

                                else -> LazyColumn(
                                    modifier = Modifier.fillMaxWidth().height(360.dp),
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                                ) {
                                    items(replies, key = { it.id }) { reply -> SocialCommentRow(reply) }
                                    item {
                                        if (repliesLoading) {
                                            Box(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                                contentAlignment = Alignment.Center,
                                            ) { CircularProgressIndicator(modifier = Modifier.size(24.dp)) }
                                        } else if (repliesHasMore) {
                                            TextButton(
                                                onClick = { loadReplies(root, repliesPage + 1, true) },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) { Text("加载更多回复") }
                                        }
                                        repliesError?.takeIf { replies.isNotEmpty() }?.let {
                                            Text(
                                                "加载失败：${it}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.error,
                                                modifier = Modifier.padding(vertical = 8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else when {
                    commentsLoading && comments.isEmpty() -> Box(
                        modifier = Modifier.fillMaxWidth().height(360.dp),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator() }

                    comments.isEmpty() -> SocialLoadState(
                        message = commentsError ?: "暂无评论，来抢沙发",
                        onRetry = if (commentsError != null) { { loadComments(1, false) } } else null,
                    )

                    else -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(400.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        items(comments, key = { it.id }) { comment ->
                            SocialCommentRow(comment, onOpenReplies = { openReplies(comment) })
                        }
                        item {
                            if (commentsLoading) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) { CircularProgressIndicator(modifier = Modifier.size(24.dp)) }
                            } else if (commentsHasMore) {
                                TextButton(
                                    onClick = { loadComments(commentsPage + 1, true) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("加载更多评论") }
                            }
                            commentsError?.takeIf { comments.isNotEmpty() }?.let {
                                Text(
                                    "加载失败：${it}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
                }

                SocialTab.DANMAKU -> Column(modifier = Modifier.fillMaxWidth()) {
                    // 弹幕开关 + 透明度：作用于播放页的滚动弹幕层
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "播放页滚动弹幕",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(checked = danmakuOn, onCheckedChange = onDanmakuOn)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "透明度",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Slider(
                            value = danmakuAlpha,
                            onValueChange = { onDanmakuAlpha(it.coerceIn(0.2f, 1f)) },
                            valueRange = 0.2f..1f,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Text(
                            "${(danmakuAlpha * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    when {
                    danmakuLoading && danmaku.isEmpty() -> Box(
                        modifier = Modifier.fillMaxWidth().height(360.dp),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator() }

                    danmaku.isEmpty() -> SocialLoadState(
                        message = danmakuError ?: "暂无弹幕",
                        onRetry = if (danmakuError != null) { { loadDanmaku() } } else null,
                    )

                    else -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(400.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        itemsIndexed(danmaku) { _, item -> SocialDanmakuRow(item) }
                    }
                }
                }

                SocialTab.ACTIONS -> Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                ) {
                    Text(
                        "给「${title}」点赞、收藏、投币",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (BiliSession.isLoggedIn()) "使用当前 B 站账号 · 投币 1 枚" else "需先在设置页登录 B 站账号",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { performAction("点赞") { BilibiliSocial.like(it) } },
                            enabled = !actionBusy,
                            modifier = Modifier.weight(1f),
                        ) { Text("点赞") }
                        FilledTonalButton(
                            onClick = { performAction("收藏") { BilibiliSocial.fav(it) } },
                            enabled = !actionBusy,
                            modifier = Modifier.weight(1f),
                        ) { Text("收藏") }
                        FilledTonalButton(
                            onClick = { performAction("投币") { BilibiliSocial.coin(it) } },
                            enabled = !actionBusy,
                            modifier = Modifier.weight(1f),
                        ) { Text("投币") }
                    }
                    actionStatus?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (it.contains("成功")) cs.primary else cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SocialLoadState(message: String, onRetry: (() -> Unit)? = null) {
    Box(
        modifier = Modifier.fillMaxWidth().height(360.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            onRetry?.let { retry ->
                TextButton(onClick = retry) { Text("重试") }
            }
        }
    }
}

@Composable
private fun SocialCommentRow(
    comment: BilibiliSocial.Comment,
    onOpenReplies: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (comment.avatar.isBlank()) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(comment.user.take(1), style = MaterialTheme.typography.labelLarge, color = cs.primary)
            }
        } else {
            AsyncImage(
                model = comment.avatar,
                contentDescription = null,
                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)),
                contentScale = ContentScale.Crop,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                comment.user,
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                comment.message,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurface,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    append("赞 ${comment.like}")
                    if (comment.replyCount > 0) append(" · 回复 ${comment.replyCount}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            if (onOpenReplies != null) {
                Text(
                    if (comment.replyCount > 0) "查看回复 ${comment.replyCount} ›" else "查看回复 ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    modifier = Modifier
                        .clickable { onOpenReplies() }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SocialDanmakuRow(item: BilibiliSocial.DanmakuItem) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            formatMs(item.timeMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp),
        )
        Text(
            item.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 播放页风格：控制信息密度与封面/歌词尺寸（本地 remember，不持久化）。 */
private enum class PlayerStyle {
    CLASSIC,
    IMMERSIVE,
    MINIMAL,
    ;

    fun label(): String = when (this) {
        CLASSIC -> "经典"
        IMMERSIVE -> "沉浸"
        MINIMAL -> "极简"
    }

    fun next(): PlayerStyle = when (this) {
        CLASSIC -> IMMERSIVE
        IMMERSIVE -> MINIMAL
        MINIMAL -> CLASSIC
    }

    fun coverSize(wide: Boolean): androidx.compose.ui.unit.Dp = when (this) {
        CLASSIC -> if (wide) 300.dp else 180.dp
        IMMERSIVE -> if (wide) 340.dp else 240.dp
        MINIMAL -> if (wide) 200.dp else 120.dp
    }

    fun lyricHeight(wide: Boolean): androidx.compose.ui.unit.Dp = when (this) {
        CLASSIC -> if (wide) 240.dp else 110.dp
        IMMERSIVE -> if (wide) 280.dp else 150.dp
        MINIMAL -> if (wide) 160.dp else 72.dp
    }
}

private const val DANMAKU_TRAVEL_MS = 7200L
private const val DANMAKU_MAX_LANES = 8
private const val DANMAKU_MAX_VISIBLE = 60

/** 贪心分配弹幕轨道：同轨道前后两条至少间隔一次飞行时长，尽量避免重叠。 */
private fun assignDanmakuLanes(items: List<BilibiliSocial.DanmakuItem>): Map<BilibiliSocial.DanmakuItem, Int> {
    val busyUntil = LongArray(DANMAKU_MAX_LANES)
    val out = HashMap<BilibiliSocial.DanmakuItem, Int>(items.size)
    var fallback = 0
    for (item in items) {
        var lane = -1
        for (l in 0 until DANMAKU_MAX_LANES) {
            if (busyUntil[l] <= item.timeMs) { lane = l; break }
        }
        if (lane < 0) { lane = fallback % DANMAKU_MAX_LANES; fallback++ }
        busyUntil[lane] = item.timeMs + DANMAKU_TRAVEL_MS
        out[item] = lane
    }
    return out
}

/** 有序弹幕中第一条 timeMs >= target 的下标（二分）。 */
private fun danmakuLowerBound(items: List<BilibiliSocial.DanmakuItem>, target: Long): Int {
    var lo = 0
    var hi = items.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (items[mid].timeMs < target) lo = mid + 1 else hi = mid
    }
    return lo
}

/**
 * 滚动弹幕层：覆盖在播放页封面/歌词区域之上。
 * 以 playback.positionMs 为基准（播放中按帧插值，暂停/seek 立即对齐），按弹幕 time 取可见窗口，
 * 用 offset 位移绘制；不注册任何手势修饰符，点击照常穿透到下层控件。
 */
@Composable
private fun DanmakuOverlay(
    items: List<BilibiliSocial.DanmakuItem>,
    positionMs: Long,
    isPlaying: Boolean,
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    val sorted = remember(items) { items.sortedBy { it.timeMs } }
    val laneMap = remember(sorted) { assignDanmakuLanes(sorted) }
    val posState = rememberUpdatedState(positionMs)
    val playingState = rememberUpdatedState(isPlaying)
    val smooth = remember { mutableLongStateOf(positionMs) }

    LaunchedEffect(sorted) {
        var anchorMs = posState.value
        var anchorFrame = -1L
        while (true) {
            withFrameMillis { frame ->
                val target = posState.value
                if (anchorFrame < 0L || target != anchorMs || !playingState.value) {
                    anchorMs = target
                    anchorFrame = frame
                    smooth.value = target
                } else {
                    smooth.value = anchorMs + (frame - anchorFrame)
                }
            }
        }
    }

    val visible by remember(sorted) {
        derivedStateOf {
            val pos = smooth.value
            val out = ArrayList<BilibiliSocial.DanmakuItem>()
            var i = danmakuLowerBound(sorted, pos - DANMAKU_TRAVEL_MS)
            while (i < sorted.size && sorted[i].timeMs <= pos && out.size < DANMAKU_MAX_VISIBLE) {
                out.add(sorted[i])
                i++
            }
            out.toList()
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val lanePx = with(density) { 24.dp.toPx() }
        val fontPx = with(density) { 14.sp.toPx() }
        val laneCount = ((with(density) { maxHeight.toPx() } - lanePx) / lanePx).toInt().coerceAtLeast(1)
        Box(modifier = Modifier.fillMaxSize()) {
            visible.forEach { item ->
                val lane = (laneMap[item] ?: 0) % laneCount
                val laneY = lane * lanePx
                val textWidth = item.text.length * fontPx
                Text(
                    text = item.text,
                    fontSize = 14.sp,
                    maxLines = 1,
                    softWrap = false,
                    color = Color(0xFF000000L or item.color.toLong()).copy(alpha = alpha.coerceIn(0f, 1f)),
                    style = TextStyle(
                        shadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(1f, 1f), 2f),
                    ),
                    modifier = Modifier.offset {
                        val progress = ((smooth.value - item.timeMs).toFloat() / DANMAKU_TRAVEL_MS)
                            .coerceIn(0f, 1f)
                        IntOffset((widthPx - progress * (widthPx + textWidth)).toInt(), laneY.toInt())
                    },
                )
            }
        }
    }
}

/** 大屏播放页第三栏：播放队列。点击切歌，长按删除，顶部清空。 */
@androidx.compose.runtime.Composable
private fun QueuePane(
    playerVm: PlayerViewModel,
    cs: androidx.compose.material3.ColorScheme,
    modifier: Modifier = Modifier,
) {
    val queue by playerVm.queue.collectAsState()
    Column(modifier = modifier.fillMaxHeight()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "播放队列",
                style = MaterialTheme.typography.titleSmall,
                color = cs.primary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${queue.size} 首",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            if (queue.isNotEmpty()) {
                Text(
                    "清空",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { playerVm.clearQueue() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        if (queue.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                Text(
                    "队列是空的\n在歌曲/歌单上选「下一首播放」即可加入",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        } else {
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier.fillMaxWidth().height(420.dp),
            ) {
                items(queue, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { playerVm.playQueueItem(item) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = item.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                item.author,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        androidx.compose.material3.IconButton(
                            onClick = { playerVm.removeFromQueue(item.id) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                androidx.compose.material.icons.Icons.Rounded.Close,
                                contentDescription = "移除",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
