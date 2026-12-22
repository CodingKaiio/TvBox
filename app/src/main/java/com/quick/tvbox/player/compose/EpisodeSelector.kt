package com.quick.tvbox.player.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.ui.compose.theme.LocalTvBoxPalette

/** 切站时同步清空上个站点的标记，不在格子内查询 Room 或扫描磁盘。 */
@Composable
internal fun rememberEpisodeDownloads(sourceKey: String, vodId: String?): List<DownloadTaskEntity> {
    if (sourceKey.isEmpty() || vodId.isNullOrEmpty()) return emptyList()
    return key(sourceKey, vodId) {
        val tasks = remember { AppDataManager.get().downloadTaskDao.observeByVod(sourceKey, vodId) }
        tasks.collectAsState(initial = emptyList()).value
    }
}

internal fun cachedEpisodeIndices(tasks: List<DownloadTaskEntity>, flag: String): Set<Int> =
    tasks.asSequence().filter { it.playFlag == flag && it.status == DownloadTaskEntity.STATUS_COMPLETED }
        .map { it.episodeIndex }.toSet()

/** 排序只改变展示顺序。所有点击、连播和历史仍使用原线路的绝对下标。 */
internal class EpisodeOrder(private val count: Int, private val reverse: Boolean) {
    val groups = (count + 19) / 20
    fun groupAt(position: Int) = if (reverse) groups - 1 - position else position
    fun positionOf(index: Int) = if (reverse) count - 1 - index else index
    fun indices(group: Int): List<Int> {
        val range = group * 20 until minOf(count, (group + 1) * 20)
        return (if (reverse) range.reversed() else range).toList()
    }

    fun groupFor(index: Int) = if (index in 0 until count) index / 20 else groupAt(0).coerceAtLeast(0)
}

@Composable
internal fun EpisodePickerDialog(
    vodInfo: VodInfo, playingFlag: String, playingIndex: Int,
    onReverseOrder: (Boolean) -> Unit, onSelect: (String, Int) -> Unit, onDismiss: () -> Unit,
    downloads: List<DownloadTaskEntity>,
    initialFlag: String = playingFlag, hasPlayback: Boolean = true,
    detailState: SaveableStateHolder? = null, onBrowseFlag: (String) -> Unit = {}
) {
    // 浏览线路和分组不切流。自动连播时更新正在播放的标记，不能把旧的集号写回播放器。
    var flag by remember(vodInfo) { mutableStateOf(initialFlag) }
    var reverse by remember(vodInfo) { mutableStateOf(vodInfo.reverseSort) }
    val count = vodInfo.seriesMap?.get(flag)?.size ?: 0
    @Composable fun panel() {
        EpisodeSelector(
            vodInfo, playingFlag, playingIndex, flag, reverse, hasPlayback, downloads,
            onBrowse = { flag = it; onBrowseFlag(it) },
            onReverse = { reverse = it; onReverseOrder(it) },
            onSelect = { target, index ->
                onDismiss()
                if (!hasPlayback || target != playingFlag || index != playingIndex) onSelect(target, index)
            }
        )
    }
    TvAdaptiveDialog(title = "选集  ·  共 $count 集", width = 424.dp, playerPanel = true, onDismiss = onDismiss) {
        if (detailState == null) panel() else detailState.SaveableStateProvider("picker") { panel() }
    }
}

/** 详情页手机横滑、电视选集墙，打开「全部」后两端共用下方/侧边选集面板。 */
@Composable
internal fun EpisodeSelector(
    info: VodInfo, playingFlag: String, playingIndex: Int, flag: String, reverse: Boolean, hasPlayback: Boolean,
    downloads: List<DownloadTaskEntity>,
    onBrowse: (String) -> Unit, onReverse: (Boolean) -> Unit, onSelect: (String, Int) -> Unit,
    onOpenAll: (() -> Unit)? = null
) {
    val mobile = LocalIsMobile.current
    val panel = onOpenAll == null
    val strip = !panel && mobile
    val flags = remember(info) { info.seriesMap?.keys.orEmpty().toList() }
    val episodes = info.seriesMap?.get(flag).orEmpty()
    val cached = remember(downloads, flag) { cachedEpisodeIndices(downloads, flag) }
    if (episodes.isEmpty()) {
        Text("暂无剧集，请尝试换源", color = Color.LightGray, fontSize = 14.sp)
        return
    }
    val order = remember(episodes.size, reverse) { EpisodeOrder(episodes.size, reverse) }
    val current = if (flag == playingFlag) playingIndex else -1
    // 只有线路、集号或排序真的变化时才重新定位；返回详情不再用 LaunchedEffect 覆盖已恢复的滚动。
    var group by key(flag, current, episodes.size, reverse) {
        rememberSaveable { mutableIntStateOf(order.groupFor(current)) }
    }
    val playingName = info.seriesMap?.get(playingFlag)?.getOrNull(playingIndex)?.name.orEmpty()

    @Composable fun lines(modifier: Modifier) {
        val state = key(flag) { rememberLazyListState(flags.indexOf(flag).coerceAtLeast(0)) }
        LazyRow(modifier, state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(flags, key = { it }) { name ->
                TvFilterChip(name.ifBlank { "默认线路" }, name == flag, { onBrowse(name) }, Modifier.widthIn(max = 168.dp))
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (panel) 6.dp else 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (panel) {
                Text(if (hasPlayback) "正在播放  ·  ${playingName.ifBlank { "第${playingIndex + 1}集" }}" else info.name.orEmpty(),
                    color = Color(0xDDFFFFFF), fontSize = 13.sp, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Text("选集", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                if (!mobile && flags.size > 1) lines(Modifier.weight(1f))
                else Spacer(Modifier.weight(1f))
            }
            TvActionButton(if (reverse) "倒序" else "正序", { onReverse(!reverse) },
                icon = Icons.AutoMirrored.Filled.Sort, compact = true)
            if (onOpenAll != null) {
                TvActionButton("全部 ${episodes.size} 集  ›", onOpenAll, compact = true)
            }
        }
        if ((panel || strip) && flags.size > 1) lines(Modifier.fillMaxWidth())

        @Composable fun episode(index: Int, modifier: Modifier) {
            val title = episodes[index].name?.takeIf { it.isNotBlank() } ?: "第${index + 1}集"
            EpisodeCell(title, current == index, index in cached, modifier) { onSelect(flag, index) }
        }

        if (strip) {
            val state = key(flag, current, episodes.size, reverse) {
                val position = if (current in episodes.indices) order.positionOf(current) else 0
                rememberLazyListState((position - 1).coerceAtLeast(0))
            }
            LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(episodes.size) { position ->
                    episode(order.positionOf(position), Modifier.widthIn(min = 72.dp, max = 180.dp))
                }
            }
        } else {
            if (order.groups > 1) {
                val state = key(flag, episodes.size, reverse, group) {
                    rememberLazyListState((order.groupAt(group) - 1).coerceAtLeast(0))
                }
                LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(order.groups) { position ->
                        val g = order.groupAt(position)
                        TvFilterChip("${g * 20 + 1}-${minOf(episodes.size, g * 20 + 20)}", g == group, { group = g })
                    }
                }
            }
            val indices = remember(order, group) { order.indices(group) }
            val longTitles = indices.any { episodes[it].name.orEmpty().length > 6 }
            val focus = remember { FocusRequester() }
            var requestInitialFocus by remember { mutableStateOf(panel && !mobile) }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val columns = when {
                    !panel -> if (longTitles) 4 else 8
                    longTitles -> if (maxWidth < 290.dp) 1 else 2
                    maxWidth < 300.dp -> 3
                    else -> 4
                }
                val target = indices.indexOf(current).coerceAtLeast(0)
                val grid = key(flag, episodes.size, reverse, group, target, columns) {
                    rememberLazyGridState(target / columns * columns)
                }
                LazyVerticalGrid(columns = GridCells.Fixed(columns), state = grid,
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(3.dp)) {
                    items(indices, key = { it }) { index ->
                        val initial = requestInitialFocus && index == indices[target]
                        episode(index, if (initial) Modifier.focusRequester(focus) else Modifier)
                        if (initial) LaunchedEffect(Unit) {
                            focus.requestFocus()
                            requestInitialFocus = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeCell(label: String, active: Boolean, cached: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val palette = LocalTvBoxPalette.current
    TvFocusableSurface(onClick, modifier.height(44.dp).semantics { selected = active }, selected = active,
        shape = RoundedCornerShape(9.dp), focusScale = 1.035f, defaultBg = Color(0xFF242834),
        contentPadding = PaddingValues(horizontal = 6.dp)) { focused ->
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
            if (active) Icon(Icons.Default.PlayArrow, null, tint = if (focused) palette.onPrimary else palette.primary,
                modifier = Modifier.size(14.dp))
            Text(label, color = if (focused) palette.onPrimary else Color.White, fontSize = 13.sp,
                fontWeight = if (active || focused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (cached) Icon(
            Icons.Default.DownloadDone, contentDescription = "已缓存",
            tint = if (focused) palette.onPrimary else Color(0xFF65D7AF),
            modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 2.dp).size(11.dp)
        )
    }
}
