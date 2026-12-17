package com.quick.tvbox.ui.compose.screens

import android.widget.Toast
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import coil3.compose.AsyncImage
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.ui.compose.theme.LocalTvBoxPalette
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
    val palette = LocalTvBoxPalette.current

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

    // 若当前存在下载中队列且尚无已完成项，默认聚焦到「下载队列」Tab
    var activeTab by remember { mutableIntStateOf(0) }
    var autoSelectedInitialTab by remember { mutableIntStateOf(0) }
    LaunchedEffect(completedTasks.size, queueTasks.size) {
        if (autoSelectedInitialTab == 0 && (completedTasks.isNotEmpty() || queueTasks.isNotEmpty())) {
            autoSelectedInitialTab = 1
            if (completedTasks.isEmpty() && queueTasks.isNotEmpty()) {
                activeTab = 1
            }
        }
    }

    var usedBytes by remember { mutableLongStateOf(0L) }
    var availBytes by remember { mutableLongStateOf(0L) }
    LaunchedEffect(allTasks.size, completedTasks.size) {
        val (u, a) = withContext(Dispatchers.IO) { OfflineDownloadManager.getStorageSummary() }
        usedBytes = u
        availBytes = a
    }

    val expandedSeriesMap = remember { mutableStateMapOf<String, Boolean>() }
    var deleteSelection by remember { mutableStateOf<List<DownloadTaskEntity>?>(null) }
    var playSelection by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var missingEpisode by remember { mutableStateOf<DownloadTaskEntity?>(null) }

    LaunchedEffect(playSelection, activeTab) {
        val startTask = playSelection ?: return@LaunchedEffect
        if (activeTab != 0) {
            playSelection = null
            return@LaunchedEffect
        }
        val sortedValid = withContext(Dispatchers.IO) {
            completedTasks.filter {
                it.sourceKey == startTask.sourceKey && it.vodId == startTask.vodId &&
                    OfflineDownloadManager.hasLocalEpisode(it, verifySegments = it.taskId == startTask.taskId)
            }.sortedBy { it.episodeIndex }
        }
        if (playSelection != startTask) return@LaunchedEffect
        playSelection = null
        if (startTask !in allTasks) return@LaunchedEffect
        val targetPos = sortedValid.indexOfFirst { it.taskId == startTask.taskId }
        if (targetPos < 0) {
            missingEpisode = startTask
            return@LaunchedEffect
        }
        val flagName = "离线缓存"
        val vod = VodInfo().apply {
            id = "offline_${startTask.sourceKey}_${startTask.vodId}"
            name = startTask.vodName
            pic = startTask.vodPic
            sourceKey = ""
            playFlag = flagName
            playGroupCount = 20
            playGroup = targetPos / 20
            playIndex = targetPos % 20
            playNote = sortedValid[targetPos].episodeName
            seriesFlags = arrayListOf(VodInfo.VodSeriesFlag(flagName))
            seriesMap = linkedMapOf(
                flagName to sortedValid.map { item ->
                    VodInfo.VodSeries(item.episodeName, item.localPlayPath)
                }
            )
        }
        NavSessionStore.prepareVodPlay(sourceKey = "", vodInfo = vod)
        onNavigateVodPlay()
    }

    missingEpisode?.let { MissingEpisodeDialog(it) { missingEpisode = null } }
    deleteSelection?.let { episodes ->
        val first = episodes.first()
        TvAdaptiveDialog(
            title = "删除已缓存剧集？",
            width = 420.dp,
            dismissLabel = "取消",
            onDismiss = { deleteSelection = null }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "《${first.vodName}》 · ${first.sourceName}", color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp
                )
                Text(
                    text = "仅删除当前已缓存的 ${episodes.size} 集及其本地文件，下载队列中的任务不受影响。",
                    color = Color(0xCCFFFFFF), fontSize = 14.sp
                )
                TvActionButton(
                    text = "确认删除 ${episodes.size} 集", icon = Icons.Default.Delete, compact = true,
                    onClick = {
                        deleteSelection = null
                        OfflineDownloadManager.deleteCompletedSeries(episodes) { deleted ->
                            val message = if (deleted == episodes.size) "已删除 $deleted 集缓存"
                                else "已删除 $deleted 集，其余缓存已变更或无法删除"
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }
    }

    val horizontalPad = if (isMobile) 14.dp else 24.dp
    val verticalPad = if (isMobile) 10.dp else 16.dp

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
                    TvActionButton(
                        text = "返回",
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        compact = true,
                        onClick = onBack
                    )
                }
                Column {
                    Text(
                        text = "离线缓存",
                        color = Color.White,
                        fontSize = if (isMobile) 19.sp else 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "已用 ${OfflineDownloadManager.formatBytes(usedBytes)} · 剩余 ${OfflineDownloadManager.formatBytes(availBytes)}",
                        color = Color(0x99FFFFFF),
                        fontSize = 11.sp
                    )
                }
            }

            if (queueTasks.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvActionButton(
                        text = "全部开始",
                        icon = Icons.Default.PlayArrow,
                        compact = true,
                        onClick = { OfflineDownloadManager.resumeAll() }
                    )
                    TvActionButton(
                        text = "全部暂停",
                        icon = Icons.Default.Pause,
                        compact = true,
                        onClick = { OfflineDownloadManager.pauseAll() }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Tab 切换栏
        val groupedCompleted = remember(completedTasks) {
            completedTasks.groupBy { "${it.sourceKey}|${it.vodId}" }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            TvFilterChip(
                text = "已缓存 (${groupedCompleted.size}部 / ${completedTasks.size}集)",
                selected = activeTab == 0,
                onClick = { activeTab = 0 }
            )
            TvFilterChip(
                text = "下载队列 (${queueTasks.size})",
                selected = activeTab == 1,
                onClick = { activeTab = 1 }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (activeTab == 0) {
            if (groupedCompleted.isEmpty()) {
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
                val seriesEntries = remember(groupedCompleted) { groupedCompleted.entries.toList() }
                val posterPlaceholder = remember { ColorPainter(Color(0xFF1B1F2E)) }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 20.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(seriesEntries, key = { it.key }) { (seriesKey, episodes) ->
                        val sortedEps = remember(episodes) { episodes.sortedBy { it.episodeIndex } }
                        val first = sortedEps.first()
                        val totalSeriesBytes = remember(sortedEps) { sortedEps.sumOf { it.downloadedBytes.coerceAtLeast(0L) } }
                        val isExpanded = expandedSeriesMap[seriesKey] ?: (seriesEntries.size <= 3)

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xCC181B28))
                                .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
                                .padding(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                AsyncImage(
                                    model = TvBoxCoilLoader.wrapModel(first.vodPic),
                                    contentDescription = first.vodName,
                                    contentScale = ContentScale.Crop,
                                    placeholder = posterPlaceholder,
                                    error = posterPlaceholder,
                                    modifier = Modifier
                                        .width(56.dp)
                                        .aspectRatio(0.72f)
                                        .clip(RoundedCornerShape(8.dp))
                                )

                                Column(
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = first.vodName,
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "站源：${first.sourceName}  ·  共缓存 ${sortedEps.size} 集  ·  ${OfflineDownloadManager.formatBytes(totalSeriesBytes)}",
                                        color = Color(0xAAFFFFFF),
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                TvActionButton(
                                    text = if (isExpanded) "收起" else "选集",
                                    icon = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    compact = true,
                                    onClick = { expandedSeriesMap[seriesKey] = !isExpanded }
                                )
                                TvActionButton(
                                    text = "删剧",
                                    icon = Icons.Default.Delete,
                                    compact = true,
                                    onClick = {
                                        playSelection = null
                                        deleteSelection = sortedEps
                                    }
                                )
                            }

                            if (isExpanded) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    sortedEps.forEach { epTask ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            TvFocusableSurface(
                                                onClick = { playSelection = epTask },
                                                focusScale = 1.01f,
                                                defaultBg = Color(0xFF222638),
                                                focusedBg = palette.primary,
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.PlayArrow,
                                                            contentDescription = null,
                                                            tint = Color.White,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                        Text(
                                                            text = epTask.episodeName,
                                                            color = Color.White,
                                                            fontSize = 13.sp,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    val fmtBadge = if (epTask.streamType == DownloadTaskEntity.STREAM_HLS) "HLS" else "MP4"
                                                    Text(
                                                        text = "$fmtBadge · ${OfflineDownloadManager.formatBytes(epTask.downloadedBytes)}",
                                                        color = Color(0xAAFFFFFF),
                                                        fontSize = 11.sp
                                                    )
                                                }
                                            }
                                            TvActionButton(
                                                text = "删",
                                                icon = Icons.Default.Delete,
                                                compact = true,
                                                onClick = { OfflineDownloadManager.deleteTask(epTask.taskId) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // 下载队列 Tab
            if (queueTasks.isEmpty()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text("当前没有正在进行的下载任务", color = Color(0x88FFFFFF), fontSize = 15.sp)
                }
            } else {
                val posterPlaceholder = remember { ColorPainter(Color(0xFF1B1F2E)) }
                LazyColumn(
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
                            onDelete = { OfflineDownloadManager.deleteTask(task.taskId) }
                        )
                    }
                }
            }
        }
    }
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
            "$segPart${OfflineDownloadManager.formatSpeed(task.speedBytesPerSec)}"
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
                    text = "${task.vodName} · ${task.episodeName}",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "[${task.sourceName} / ${task.playFlag}]  $statusText",
                    color = statusColor,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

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

            TvActionButton(
                text = "删",
                icon = Icons.Default.Delete,
                compact = true,
                onClick = onDelete
            )
        }

        LinearProgressIndicator(
            progress = { task.progressFraction },
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color(0x33FFFFFF),
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
        )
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
