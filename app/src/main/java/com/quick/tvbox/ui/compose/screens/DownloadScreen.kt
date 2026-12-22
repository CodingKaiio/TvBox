package com.quick.tvbox.ui.compose.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.download.PlaybackPriority
import com.quick.tvbox.download.watchedEpisodeIds
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 离线缓存管理中心（同时适配手机竖屏版底部 Tab 与电视横屏版）：
 * - 「已缓存」Tab：按剧集聚合归档，点击任意已缓存选集无需网络直接拉起 ExoPlayer 离线播放，并自动支持同剧集离线连播与断点记忆；
 * - 「下载队列」Tab：实时进度条、分片计数/字节数、实时网速、单任务暂停/继续/重试/删除与全局全部开始/全部暂停。
 */
@Composable
fun DownloadScreen(
    showBackButton: Boolean = true,
    onNavigateVodPlay: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val isMobile = LocalIsMobile.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(Unit) {
        OfflineDownloadManager.ensureInitialized()
    }

    val allTasksFlow = remember { AppDataManager.get().downloadTaskDao.observeAll() }
    val allTasks by allTasksFlow.collectAsState(initial = emptyList())

    val completedTasks = remember(allTasks) {
        allTasks.filter { it.status == DownloadTaskEntity.STATUS_COMPLETED }
    }
    val queueTasks = remember(allTasks) {
        allTasks.filter { it.status != DownloadTaskEntity.STATUS_COMPLETED }
    }

    val series = remember(completedTasks) { downloadSeries(completedTasks) }
    var watched by remember { mutableStateOf(emptySet<String>()) }
    // Room 的队列进度频繁变动；仅已完成记录变化或从播放器返回时读取观看历史。
    LaunchedEffect(lifecycle, completedTasks) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            watched = if (completedTasks.isEmpty()) emptySet() else try {
                watchedEpisodeIds(completedTasks)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptySet()
            }
        }
    }

    val completedState = rememberLazyListState()
    val queueState = rememberLazyListState()
    var expanded by rememberSaveable { mutableStateOf(mapOf<String, Boolean>()) }
    var savedTab by rememberSaveable { mutableIntStateOf(-1) }
    val activeTab = if (savedTab >= 0) savedTab else if (completedTasks.isEmpty() && queueTasks.isNotEmpty()) 1 else 0
    LaunchedEffect(allTasks.isNotEmpty()) {
        if (savedTab < 0 && allTasks.isNotEmpty()) savedTab = activeTab
    }

    var usedBytes by remember { mutableLongStateOf(0L) }
    var availBytes by remember { mutableLongStateOf(0L) }
    var rootPath by remember { mutableStateOf("") }
    LaunchedEffect(allTasks.size, completedTasks.size) {
        withContext(Dispatchers.IO) {
            runCatching { OfflineDownloadManager.getDownloadRootDir().absolutePath }.getOrNull()
        }?.let { rootPath = it }
        val summary = withContext(Dispatchers.IO) {
            runCatching { OfflineDownloadManager.getStorageSummary() }.getOrNull()
        } ?: return@LaunchedEffect
        usedBytes = summary.first
        availBytes = summary.second
    }

    var folder by remember { mutableStateOf<DownloadFolder?>(null) }
    var selection by remember { mutableStateOf<Set<DownloadTaskEntity>?>(null) }
    var deleteSelection by remember { mutableStateOf<List<DownloadTaskEntity>?>(null) }
    var playSelection by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var missingEpisode by remember { mutableStateOf<DownloadTaskEntity?>(null) }

    BackHandler(enabled = selection != null) { selection = null }
    LaunchedEffect(completedTasks) {
        selection = selection?.intersect(completedTasks.toHashSet())?.takeIf { completedTasks.isNotEmpty() }
    }

    fun select(episodes: List<DownloadTaskEntity>) {
        playSelection = null
        selection = selection.orEmpty().toggleDownloads(episodes)
    }

    fun browse(task: DownloadTaskEntity?) {
        playSelection = null
        folder = DownloadFolder(task)
    }

    LaunchedEffect(playSelection, activeTab) {
        val startTask = playSelection ?: return@LaunchedEffect
        if (activeTab != 0) {
            playSelection = null
            return@LaunchedEffect
        }
        val vod = OfflinePlaylist.create(completedTasks, startTask)
        if (playSelection != startTask) return@LaunchedEffect
        playSelection = null
        if (startTask !in allTasks) return@LaunchedEffect
        if (vod == null) {
            missingEpisode = startTask
            return@LaunchedEffect
        }
        NavSessionStore.prepareVodPlay(sourceKey = "", vodInfo = vod)
        onNavigateVodPlay()
    }

    missingEpisode?.let { MissingEpisodeDialog(it) { missingEpisode = null } }
    folder?.let { DownloadFilesDialog(it, allTasks) { folder = null } }
    deleteSelection?.let { episodes ->
        DeleteDownloadsDialog(episodes, onDismiss = { deleteSelection = null }) {
            deleteSelection = null
            selection = null
            if (episodes.first().status == DownloadTaskEntity.STATUS_COMPLETED) {
                OfflineDownloadManager.deleteCompletedEpisodes(episodes) { deleted ->
                    val result = if (deleted == episodes.size) "已删除 $deleted 集缓存" else
                        "已删除 $deleted 集，${episodes.size - deleted} 集未删除：正在播放、记录已变更或文件不可写"
                    Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                }
            } else {
                OfflineDownloadManager.deleteTask(episodes.first().taskId) { deleted ->
                    val result = if (deleted) "已删除下载任务" else "删除失败：正在播放、任务状态已变更或文件不可写"
                    Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val horizontalPad = if (isMobile) 14.dp else 24.dp
    val verticalPad = if (isMobile) 10.dp else 16.dp

    @Composable fun queueActions() {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvActionButton("全部开始", { OfflineDownloadManager.resumeAll() }, icon = Icons.Default.PlayArrow, compact = true)
            TvActionButton("全部暂停", { OfflineDownloadManager.pauseAll() }, icon = Icons.Default.Pause, compact = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = horizontalPad, vertical = verticalPad)
    ) {
        // 顶部标题与磁盘空间概览
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (showBackButton) {
                    val back = { if (selection != null) selection = null else onBack() }
                    if (isMobile) {
                        IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                        }
                    } else {
                        TvActionButton("返回", back, icon = Icons.AutoMirrored.Filled.ArrowBack, compact = true)
                    }
                }
                Column {
                    Text(
                        text = "离线缓存",
                        color = Color.White,
                        fontSize = if (isMobile) 19.sp else 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (!isMobile || !showBackButton) StorageSummary(usedBytes, availBytes)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activeTab == 0 && completedTasks.isNotEmpty() && selection == null) {
                    TvActionButton("批量管理", { select(emptyList()) }, compact = true)
                }
                DownloadThreadsButton()
                if (!isMobile && queueTasks.isNotEmpty()) queueActions()
            }
        }

        if (isMobile && showBackButton) StorageSummary(usedBytes, availBytes)
        Spacer(Modifier.height(8.dp))
        DownloadDirectoryButton(rootPath) { browse(null) }
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val selected = selection
            if (selected != null) {
                TvActionButton(if (selected.size == completedTasks.size) "清空选择" else "全选",
                    { select(completedTasks) }, compact = true)
                TvActionButton("删除 ${selected.size} 集", { deleteSelection = selected.toList() },
                    enabled = selected.isNotEmpty(), selected = selected.isNotEmpty(), compact = true)
                TvActionButton("取消", { selection = null }, compact = true)
            } else {
                TvFilterChip(
                    text = "已缓存 (${series.size}部 / ${completedTasks.size}集)",
                    selected = activeTab == 0, onClick = { savedTab = 0 },
                    modifier = if (isMobile) Modifier.weight(1.25f) else Modifier
                )
                TvFilterChip(
                    text = "下载队列 (${queueTasks.size})",
                    selected = activeTab == 1, onClick = { savedTab = 1 },
                    modifier = if (isMobile) Modifier.weight(1f) else Modifier
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (activeTab == 0) {
            if (series.isEmpty()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = null,
                            tint = Color(0x44FFFFFF),
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("暂无已缓存的离线视频", color = Color(0x88FFFFFF), fontSize = 15.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("在任意影视详情页点击「离线缓存」即可下载剧集", color = Color(0x66FFFFFF), fontSize = 12.sp)
                    }
                }
            } else {
                CompletedDownloads(
                    series = series, listState = completedState, expanded = expanded,
                    onExpand = { key, open -> expanded = expanded + (key to open) },
                    watched = watched, selection = selection, onSelect = ::select,
                    onDelete = { playSelection = null; deleteSelection = it },
                    onPlay = { playSelection = it }, onFiles = ::browse
                )
            }
        } else {
            // 下载队列 Tab
            if (queueTasks.isEmpty()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text("当前没有正在进行的下载任务", color = Color(0x88FFFFFF), fontSize = 15.sp)
                }
            } else {
                if (isMobile) {
                    queueActions()
                    Spacer(Modifier.height(8.dp))
                }
                val limited by PlaybackPriority.limited.collectAsState()
                Text(
                    if (limited) "播放优先中 · 下载已限速，缓冲不足时会暂缓" else "播放视频时，下载会自动限速让路",
                    color = if (limited) Color(0xFFFFD54F) else Color.LightGray, fontSize = 12.sp
                )
                Spacer(Modifier.height(8.dp))
                val posterPlaceholder = remember { ColorPainter(Color(0xFF1B1F2E)) }
                LazyColumn(
                    state = queueState,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 20.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(queueTasks, key = { it.taskId }) { task ->
                        DownloadQueueItemCard(
                            task = task,
                            posterPlaceholder = posterPlaceholder,
                            onPause = { OfflineDownloadManager.pauseTask(task.taskId) },
                            onResume = { OfflineDownloadManager.resumeTask(task.taskId) },
                            onRetry = { OfflineDownloadManager.retryTask(task.taskId) },
                            onFiles = { browse(task) },
                            onDelete = { deleteSelection = listOf(task) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageSummary(used: Long, available: Long) {
    Text(
        text = "已用 ${OfflineDownloadManager.formatBytes(used)} · 剩余 ${OfflineDownloadManager.formatBytes(available)}",
        color = Color(0x99FFFFFF), fontSize = 11.sp
    )
}

@Composable
private fun MissingEpisodeDialog(episode: DownloadTaskEntity, onDismiss: () -> Unit) {
    TvAdaptiveDialog(title = "缓存不完整", width = 420.dp, dismissLabel = "取消", onDismiss = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = "《${episode.vodName}》 · ${episode.episodeName}", color = Color.White,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp
            )
            Text("本集文件缺失或已损坏，请重新下载。", color = Color(0xCCFFFFFF), fontSize = 14.sp)
            TvActionButton(
                text = "重新下载", icon = Icons.Default.Download, compact = true,
                onClick = {
                    OfflineDownloadManager.retryTask(episode.taskId)
                    onDismiss()
                }
            )
        }
    }
}

@Composable
private fun DownloadQueueItemCard(
    task: DownloadTaskEntity,
    posterPlaceholder: ColorPainter,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onFiles: () -> Unit,
    onDelete: () -> Unit
) {
    val statusText = when (task.status) {
        DownloadTaskEntity.STATUS_QUEUED -> "排队等待中"
        DownloadTaskEntity.STATUS_RESOLVING -> "正在解析播放源..."
        DownloadTaskEntity.STATUS_DOWNLOADING -> {
            val segPart = if (task.totalSegments > 1) {
                "分片 ${task.completedSegments}/${task.totalSegments} · "
            } else if (task.totalBytes > 0L) {
                "${OfflineDownloadManager.formatBytes(task.downloadedBytes)} / ${OfflineDownloadManager.formatBytes(task.totalBytes)} · "
            } else {
                "${OfflineDownloadManager.formatBytes(task.downloadedBytes)} · "
            }
            val eta = task.remainingTime()?.let { " · 约剩 $it" }.orEmpty()
            "$segPart${OfflineDownloadManager.formatSpeed(task.speedBytesPerSec)}$eta"
        }
        DownloadTaskEntity.STATUS_PAUSED -> "已暂停 (${task.progressPermille / 10}%)"
        DownloadTaskEntity.STATUS_FAILED -> "失败：${task.errorMsg.ifBlank { "网络异常" }}"
        else -> ""
    }

    val statusColor = when (task.status) {
        DownloadTaskEntity.STATUS_FAILED -> Color(0xFFFF8A80)
        DownloadTaskEntity.STATUS_PAUSED -> Color(0xFFFFD54F)
        DownloadTaskEntity.STATUS_DOWNLOADING -> Color(0xFF81C784)
        else -> Color(0xBBFFFFFF)
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xCC181B28))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            AsyncImage(
                model = TvBoxCoilLoader.wrapModel(task.vodPic),
                contentDescription = task.vodName,
                contentScale = ContentScale.Crop,
                placeholder = posterPlaceholder,
                error = posterPlaceholder,
                modifier = Modifier
                    .width(46.dp)
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(6.dp))
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "${task.vodName} · ${task.episodeLabel}",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${task.sourceName} / ${task.playFlag}",
                    color = Color.LightGray,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(statusText, color = statusColor, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(
            progress = { task.progressFraction },
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color(0x33FFFFFF),
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (task.status) {
                DownloadTaskEntity.STATUS_QUEUED,
                DownloadTaskEntity.STATUS_RESOLVING,
                DownloadTaskEntity.STATUS_DOWNLOADING -> {
                    TvActionButton(
                        text = "暂停",
                        icon = Icons.Default.Pause,
                        compact = true,
                        onClick = onPause
                    )
                }
                DownloadTaskEntity.STATUS_PAUSED -> {
                    TvActionButton(
                        text = "继续",
                        icon = Icons.Default.PlayArrow,
                        selected = true,
                        compact = true,
                        onClick = onResume
                    )
                }
                DownloadTaskEntity.STATUS_FAILED -> {
                    TvActionButton(
                        text = "重试",
                        icon = Icons.Default.Refresh,
                        selected = true,
                        compact = true,
                        onClick = onRetry
                    )
                }
            }

            TvActionButton("路径", onFiles, compact = true)
            TvActionButton("删除", onDelete, icon = Icons.Default.Delete, compact = true)
        }
    }
}

/**
 * 详情页「离线缓存选集面板」：
 * 支持切换线路与 20 集分组，单集点击即刻加入下载队列（或恢复已暂停/重试失败任务），亦支持一键缓存本组 / 一键缓存全剧。
 */
@Composable
fun EpisodeBatchDownloadDialog(
    sourceKey: String,
    vodInfo: VodInfo,
    initialFlag: String,
    onOpenDownloadCenter: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val isMobile = LocalIsMobile.current
    val flags = remember(vodInfo) { vodInfo.seriesFlags?.map { it.name }.orEmpty() }
    var activeFlag by remember(initialFlag, flags) {
        mutableStateOf(
            initialFlag.takeIf { flags.contains(it) } ?: flags.firstOrNull().orEmpty()
        )
    }
    val episodes = remember(vodInfo, activeFlag) {
        vodInfo.seriesMap?.get(activeFlag).orEmpty()
    }
    val groupSize = 20
    val groupCount = ((episodes.size + groupSize - 1) / groupSize).coerceAtLeast(1)
    var activeGroup by remember(activeFlag) { mutableIntStateOf(0) }

    val tasksFlow = remember(sourceKey, vodInfo.id) {
        AppDataManager.get().downloadTaskDao.observeByVod(sourceKey, vodInfo.id.orEmpty())
    }
    val vodTasks by tasksFlow.collectAsState(initial = emptyList())
    val taskByKey = remember(vodTasks) {
        vodTasks.associateBy { "${it.playFlag}|${it.episodeIndex}" }
    }

    var checkEpisode by remember(activeFlag) { mutableStateOf<DownloadTaskEntity?>(null) }
    var missingEpisode by remember(activeFlag) { mutableStateOf<DownloadTaskEntity?>(null) }
    LaunchedEffect(checkEpisode) {
        val task = checkEpisode ?: return@LaunchedEffect
        val available = withContext(Dispatchers.IO) {
            OfflineDownloadManager.hasLocalEpisode(task, verifySegments = true)
        }
        checkEpisode = null
        if (task !in vodTasks) return@LaunchedEffect
        if (available) Toast.makeText(context, "${task.episodeName} 已缓存完成", Toast.LENGTH_SHORT).show()
        else missingEpisode = task
    }

    fun enqueue(indices: List<Int>, label: String? = null) {
        OfflineDownloadManager.enqueueEpisodes(sourceKey, vodInfo, activeFlag, indices) { added ->
            val message = when {
                added == 0 -> "未新增任务，请检查选集或缓存状态"
                label != null -> "已加入缓存：$label"
                else -> "已将 $added 集加入缓存队列"
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    TvAdaptiveDialog(
        title = "离线缓存：${vodInfo.name.orEmpty()}",
        width = 660.dp,
        onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 线路切换
            if (flags.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(flags, key = { it }) { flag ->
                        TvFilterChip(
                            text = flag,
                            selected = flag == activeFlag,
                            onClick = { activeFlag = flag }
                        )
                    }
                }
            }

            // 分组切换
            if (groupCount > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(groupCount) { gIdx ->
                        val startNo = gIdx * groupSize + 1
                        val endNo = minOf((gIdx + 1) * groupSize, episodes.size)
                        TvFilterChip(
                            text = "$startNo-$endNo",
                            selected = gIdx == activeGroup,
                            onClick = { activeGroup = gIdx }
                        )
                    }
                }
            }

            // 批量操作栏
            val groupStart = activeGroup * groupSize
            val groupEndExclusive = minOf(groupStart + groupSize, episodes.size)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    text = "缓存本组",
                    icon = Icons.Default.Download,
                    compact = true,
                    onClick = { enqueue((groupStart until groupEndExclusive).toList()) }
                )
                if (episodes.size > groupSize) {
                    TvActionButton(
                        text = "缓存全剧(${episodes.size})",
                        compact = true,
                        onClick = { enqueue(episodes.indices.toList()) }
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                TvActionButton(
                    text = "管理缓存(${vodTasks.size})",
                    selected = vodTasks.isNotEmpty(),
                    compact = true,
                    onClick = {
                        onDismiss()
                        onOpenDownloadCenter()
                    }
                )
            }

            val subEpisodes = remember(episodes, groupStart, groupEndExclusive) {
                if (groupStart < groupEndExclusive) episodes.subList(groupStart, groupEndExclusive) else emptyList()
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 3 else 4),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isMobile) 280.dp else 240.dp)
            ) {
                itemsIndexed(subEpisodes, key = { idx, _ -> groupStart + idx }) { localIdx, ep ->
                    val globalIdx = groupStart + localIdx
                    val existing = taskByKey["$activeFlag|$globalIdx"]
                    val epLabel = ep.name?.takeIf { it.isNotBlank() } ?: "第${globalIdx + 1}集"

                    val statusBadge = when (existing?.status) {
                        DownloadTaskEntity.STATUS_COMPLETED -> "✓ "
                        DownloadTaskEntity.STATUS_RESOLVING -> "解析 "
                        DownloadTaskEntity.STATUS_DOWNLOADING -> "${existing.progressPermille / 10}% "
                        DownloadTaskEntity.STATUS_QUEUED -> "排队 "
                        DownloadTaskEntity.STATUS_PAUSED -> "暂停 "
                        DownloadTaskEntity.STATUS_FAILED -> "重试 "
                        else -> ""
                    }
                    val bgColor = when (existing?.status) {
                        DownloadTaskEntity.STATUS_COMPLETED -> Color(0x552E7D32)
                        DownloadTaskEntity.STATUS_DOWNLOADING,
                        DownloadTaskEntity.STATUS_RESOLVING,
                        DownloadTaskEntity.STATUS_QUEUED -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        DownloadTaskEntity.STATUS_PAUSED -> Color(0x44FFA000)
                        DownloadTaskEntity.STATUS_FAILED -> Color(0x44D32F2F)
                        else -> Color(0xFF232738)
                    }

                    TvFocusableSurface(
                        onClick = {
                            when (existing?.status) {
                                DownloadTaskEntity.STATUS_COMPLETED -> checkEpisode = existing
                                DownloadTaskEntity.STATUS_DOWNLOADING,
                                DownloadTaskEntity.STATUS_RESOLVING,
                                DownloadTaskEntity.STATUS_QUEUED -> {
                                    OfflineDownloadManager.pauseTask(existing.taskId)
                                    Toast.makeText(context, "已暂停 $epLabel", Toast.LENGTH_SHORT).show()
                                }
                                DownloadTaskEntity.STATUS_FAILED -> {
                                    OfflineDownloadManager.retryTask(existing.taskId)
                                    Toast.makeText(context, "正在重试 $epLabel", Toast.LENGTH_SHORT).show()
                                }
                                else -> enqueue(listOf(globalIdx), epLabel)
                            }
                        },
                        defaultBg = bgColor,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "$statusBadge$epLabel",
                            color = Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
    missingEpisode?.let { MissingEpisodeDialog(it) { missingEpisode = null } }
}
