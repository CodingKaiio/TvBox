package com.quick.tvbox.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lzy.okgo.OkGo
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.AbsXml
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.catvod.crawler.JsLoader
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.SearchHelper
import com.quick.tvbox.viewmodel.SourceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 快速聚合同名搜片页（原 FastSearchActivity）：
 * - 顶部支持自动分词联想切换（SearchHelper.splitWords）；
 * - 左侧实时汇总返回结果的站点列表及命中数量，点击可按单站点过滤；
 * - 右侧流式展示全网命中海报网格。
 */
@Composable
fun FastSearchScreen(
    initialKeyword: String,
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onBack: () -> Unit
) {
    val vm: SourceViewModel = viewModel()
    val wordCandidates = remember(initialKeyword) {
        SearchHelper.splitWords(initialKeyword.trim()).distinct().filter { it.isNotEmpty() }
    }
    var activeWord by rememberSaveable(initialKeyword) {
        mutableStateOf(wordCandidates.firstOrNull() ?: initialKeyword.trim())
    }
    var selectedSourceFilter by rememberSaveable { mutableStateOf("_ALL_") }

    val scope = rememberCoroutineScope()
    val allHits = remember { mutableStateListOf<Movie.Video>() }
    var pendingCount by remember { mutableIntStateOf(0) }
    var fastSearchJob by remember { mutableStateOf<Job?>(null) }

    fun stopActiveFastSearch() {
        fastSearchJob?.cancel()
        fastSearchJob = null
        pendingCount = 0
        try {
            OkGo.getInstance().cancelTag("search")
            JsLoader.stopAll()
        } catch (_: Throwable) {
        }
        if (activeWord.isNotBlank() && allHits.isNotEmpty()) {
            NavSessionStore.cachedFastSearchWord = activeWord
            NavSessionStore.cachedFastSearchHits = allHits.toList()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            stopActiveFastSearch()
        }
    }

    LaunchedEffect(Unit) {
        AppEventBus.events.collect { ev ->
            if (ev is AppEvent.Refresh &&
                (ev.type == RefreshEvent.TYPE_QUICK_SEARCH_RESULT || ev.type == RefreshEvent.TYPE_SEARCH_RESULT)
            ) {
                val xml = ev.obj as? AbsXml
                xml?.movie?.videoList?.forEach { v ->
                    if (!v.id.isNullOrEmpty()) allHits.add(v)
                }
                if (activeWord.isNotBlank() && allHits.isNotEmpty()) {
                    NavSessionStore.cachedFastSearchWord = activeWord
                    NavSessionStore.cachedFastSearchHits = allHits.toList()
                }
                if (pendingCount > 0) pendingCount--
            }
        }
    }

    LaunchedEffect(activeWord) {
        if (activeWord.isNotBlank() &&
            NavSessionStore.cachedFastSearchWord == activeWord &&
            NavSessionStore.cachedFastSearchHits.isNotEmpty()
        ) {
            allHits.clear()
            allHits.addAll(NavSessionStore.cachedFastSearchHits)
            pendingCount = 0
            return@LaunchedEffect
        }
        stopActiveFastSearch()
        allHits.clear()
        selectedSourceFilter = "_ALL_"
        if (activeWord.isBlank()) return@LaunchedEffect
        NavSessionStore.cachedFastSearchWord = activeWord
        NavSessionStore.cachedFastSearchHits = emptyList()

        val checked = SearchHelper.getSourcesForSearch() ?: HashMap()
        val sources = ApiConfig.get().sourceBeanList
            ?.filter { it.isSearchable && it.isQuickSearch && checked.containsKey(it.key) }
            .orEmpty()
        pendingCount = sources.size
        fastSearchJob = scope.launch {
            val sem = Semaphore(5)
            sources.forEach { sb ->
                launch(Dispatchers.IO) {
                    sem.withPermit {
                        try {
                            vm.getQuickSearch(sb.key, activeWord)
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
    }

    val sourceCounts by remember {
        derivedStateOf {
            allHits.groupingBy { it.sourceKey.orEmpty() }.eachCount()
        }
    }
    val displayedVideos by remember {
        derivedStateOf {
            if (selectedSourceFilter == "_ALL_") allHits.toList()
            else allHits.filter { it.sourceKey == selectedSourceFilter }
        }
    }

    val isMobile = LocalIsMobile.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (isMobile) 14.dp else 22.dp,
                vertical = if (isMobile) 10.dp else 16.dp
            )
    ) {
        // 顶部返回与分词切换栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            TvActionButton(
                text = "返回",
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                compact = true,
                onClick = onBack
            )
            if (!isMobile) {
                Text(
                    text = "快速聚搜：",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(wordCandidates, key = { it }) { word ->
                    TvFilterChip(
                        text = word,
                        selected = word == activeWord,
                        onClick = { activeWord = word }
                    )
                }
            }
            if (pendingCount > 0) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (isMobile) "$pendingCount" else "检索中($pendingCount)",
                    color = Color(0xBBFFFFFF),
                    fontSize = 12.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        @Composable
        fun FastSearchGrid(columns: Int, modifier: Modifier = Modifier) {
            if (displayedVideos.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = modifier
                ) {
                    Text(
                        text = if (pendingCount > 0) "正在全网并发检索「$activeWord」..." else "暂无匹配的影视资源",
                        color = Color(0x88FFFFFF),
                        fontSize = 15.sp
                    )
                }
            } else {
                val spacing = if (isMobile) 10.dp else 12.dp
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = modifier
                ) {
                    itemsIndexed(
                        displayedVideos,
                        key = { idx, v -> "${v.sourceKey}_${v.id}_$idx" },
                        contentType = { _, _ -> "poster" }
                    ) { _, vod ->
                        val sName = ApiConfig.get().getSource(vod.sourceKey)?.name ?: vod.sourceKey
                        MediaPosterCard(
                            title = vod.name ?: "",
                            picUrl = vod.pic,
                            note = vod.note,
                            sourceBadge = sName,
                            onClick = {
                                stopActiveFastSearch()
                                NavSessionStore.prepareDetailHint(vod.name, vod.pic)
                                onNavigateDetail(vod.sourceKey.orEmpty(), vod.id.orEmpty())
                            }
                        )
                    }
                }
            }
        }

        val sourceEntries = sourceCounts.entries.toList()
        if (isMobile) {
            // 手机竖屏版：横向站点筛选胶囊栏 + 3列海报网格
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item(key = "_ALL_") {
                    TvFilterChip(
                        text = "全部 (${allHits.size})",
                        selected = selectedSourceFilter == "_ALL_",
                        onClick = { selectedSourceFilter = "_ALL_" }
                    )
                }
                items(sourceEntries, key = { it.key }) { (sKey, count) ->
                    val sName = ApiConfig.get().getSource(sKey)?.name ?: sKey
                    TvFilterChip(
                        text = "$sName ($count)",
                        selected = selectedSourceFilter == sKey,
                        onClick = { selectedSourceFilter = sKey }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            FastSearchGrid(columns = 3, modifier = Modifier.fillMaxSize())
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .width(210.dp)
                        .fillMaxHeight()
                        .background(Color(0x88161924), RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    item(key = "_ALL_") {
                        TvFocusableSurface(
                            onClick = { selectedSourceFilter = "_ALL_" },
                            selected = selectedSourceFilter == "_ALL_",
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "全部站点 (${allHits.size})",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    items(sourceEntries, key = { it.key }) { (sKey, count) ->
                        val sName = ApiConfig.get().getSource(sKey)?.name ?: sKey
                        TvFocusableSurface(
                            onClick = { selectedSourceFilter = sKey },
                            selected = selectedSourceFilter == sKey,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "$sName ($count)",
                                color = Color.White,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                FastSearchGrid(
                    columns = 4,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }
}
