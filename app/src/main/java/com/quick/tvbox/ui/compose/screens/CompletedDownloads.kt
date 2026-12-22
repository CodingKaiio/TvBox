package com.quick.tvbox.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader

@Composable
internal fun CompletedDownloads(
    series: List<DownloadSeries>,
    listState: LazyListState,
    expanded: Map<String, Boolean>,
    onExpand: (String, Boolean) -> Unit,
    watched: Set<String>,
    selection: Set<DownloadTaskEntity>?,
    onSelect: (List<DownloadTaskEntity>) -> Unit,
    onDelete: (List<DownloadTaskEntity>) -> Unit,
    onPlay: (DownloadTaskEntity) -> Unit,
    onFiles: (DownloadTaskEntity) -> Unit
) {
    val placeholder = remember { ColorPainter(Color(0xFF1B1F2E)) }
    // 剧头和每一集分别是惰性列表项；长剧展开时只组合当前可见集，不嵌套纵向滚动容器。
    LazyColumn(
        state = listState, modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(7.dp), contentPadding = PaddingValues(bottom = 20.dp)
    ) {
        series.forEach { group ->
            val open = expanded[group.key] ?: (series.size <= 3)
            item(key = group.key, contentType = "series") {
                val first = group.first
                Row(
                    Modifier.fillMaxWidth().background(Color(0xCC181B28), RoundedCornerShape(12.dp)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    AsyncImage(
                        model = TvBoxCoilLoader.wrapModel(first.vodPic), contentDescription = null,
                        contentScale = ContentScale.Crop, placeholder = placeholder, error = placeholder,
                        modifier = Modifier.width(46.dp).aspectRatio(0.72f).clip(RoundedCornerShape(6.dp))
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(first.vodName, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(first.sourceName, color = Color.LightGray, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${group.episodes.size} 集 · ${OfflineDownloadManager.formatBytes(group.bytes)}",
                            color = Color.LightGray, fontSize = 12.sp)
                    }
                    TvActionButton(if (open) "收起" else "选集", { onExpand(group.key, !open) }, compact = true)
                    if (selection == null) {
                        TvActionButton("删剧", { onDelete(group.episodes) }, compact = true)
                    } else {
                        val checked = selection.containsAll(group.episodes)
                        TvActionButton(if (checked) "取消全剧" else "选全剧", { onSelect(group.episodes) },
                            selected = checked, compact = true)
                    }
                }
            }
            if (open) items(group.episodes, key = { it.taskId }, contentType = { "episode" }) { task ->
                val checked = selection?.contains(task) == true
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    TvFocusableSurface(
                        onClick = { if (selection == null) onPlay(task) else onSelect(listOf(task)) },
                        onLongClick = { onSelect(listOf(task)) },
                        selected = checked, focusScale = 1.01f, defaultBg = Color(0xFF222638),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f).semantics { if (selection != null) selected = checked }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            val icon = when {
                                selection == null -> Icons.Default.PlayArrow
                                checked -> Icons.Default.CheckBox
                                else -> Icons.Default.CheckBoxOutlineBlank
                            }
                            Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(task.episodeLabel, color = Color.White, fontSize = 14.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val type = if (task.streamType == DownloadTaskEntity.STREAM_HLS) "HLS" else "直链"
                                Text("$type · ${OfflineDownloadManager.formatBytes(task.downloadedBytes)} · ${task.playFlag.ifBlank { "默认线路" }}",
                                    color = Color(0xBBFFFFFF), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (task.taskId in watched) Text("已看", color = Color(0xFF9AE3B1), fontSize = 12.sp)
                        }
                    }
                    if (selection == null) {
                        TvActionButton("路径", { onFiles(task) }, compact = true)
                        TvActionButton("删除", { onDelete(listOf(task)) }, compact = true)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeleteDownloadsDialog(
    episodes: List<DownloadTaskEntity>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val queued = episodes.first().status != DownloadTaskEntity.STATUS_COMPLETED
    val bytes = episodes.sumOf { it.downloadedBytes.coerceAtLeast(0) }
    TvAdaptiveDialog(
        title = if (queued) "删除下载任务？" else "删除已缓存剧集？",
        width = 480.dp, dismissLabel = "取消", onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (queued) "将移除任务和本地未完成的文件。" else
                    "将删除选中的 ${episodes.size} 集及其本地文件（约 ${OfflineDownloadManager.formatBytes(bytes)}），不影响下载队列。",
                color = Color.LightGray, fontSize = 14.sp
            )
            LazyColumn(
                Modifier.weight(1f, fill = false).heightIn(max = 200.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(episodes, key = { it.taskId }) { episode ->
                    Text(episode.fullLabel(), color = Color.White, fontSize = 14.sp)
                }
            }
            TvActionButton(if (queued) "确认删除任务" else "确认删除 ${episodes.size} 集",
                onConfirm, icon = Icons.Default.Delete, compact = true)
        }
    }
}
