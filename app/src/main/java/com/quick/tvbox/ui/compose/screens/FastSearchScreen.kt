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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.SearchHelper
import com.quick.tvbox.viewmodel.SearchViewModel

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
    onBack: () -> Unit,
    config: ApiConfig = ApiConfig.get()
) {
    val vm: SearchViewModel = viewModel()
    val wordCandidates = remember(initialKeyword) {
        SearchHelper.splitWords(initialKeyword.trim()).distinct().filter { it.isNotEmpty() }
    }
    var activeWord by rememberSaveable(initialKeyword) {
        mutableStateOf(wordCandidates.firstOrNull() ?: initialKeyword.trim())
    }
    var requestId by rememberSaveable(initialKeyword) { mutableIntStateOf(0) }
    val session = remember(config, activeWord, requestId) {
        vm.session(config, activeWord, quick = true, requestId = requestId)
    }
    val sites = session.results.sites
    val all = session.results.all
    val pendingCount = session.remaining
    var selectedSourceFilter by rememberSaveable(session) { mutableStateOf("") }
    LaunchedEffect(session) {
        // 导航恢复时 rememberSaveable 可能带回旧订阅的站点筛选，只接受当前缓存中的站点。
        if (sites.none { it.key == selectedSourceFilter }) selectedSourceFilter = ""
        vm.resumeSearch(session)
    }
    val displayedVideos = sites.firstOrNull { it.key == selectedSourceFilter }?.items ?: all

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
                        onClick = {
                            if (word == activeWord && pendingCount == 0) requestId++
                            activeWord = word
                        }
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
        fun FastSearchGrid(modifier: Modifier) {
            if (displayedVideos.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = modifier
                ) {
                    Text(
                        text = when {
                            pendingCount > 0 -> "正在全网并发检索「$activeWord」..."
                            session.keys.isEmpty() -> "没有可快速搜索的站点，请检查订阅和搜源勾选"
                            session.failures == session.keys.size -> "站点请求失败或超时，请点击搜索词重试"
                            else -> "暂无匹配的影视资源"
                        },
                        color = Color(0x88FFFFFF),
                        fontSize = 15.sp
                    )
                }
            } else {
                key(activeWord, requestId) {
                    // 切回「全部」或任意站点时恢复各自的滚动位置，不沿用另一组结果的偏移。
                    rememberSaveableStateHolder().SaveableStateProvider(selectedSourceFilter) {
                        SearchResultsContent(displayedVideos, config, onNavigateDetail, modifier)
                    }
                }
            }
        }

        if (isMobile) {
            // 手机竖屏版：横向站点筛选胶囊栏 + 3列海报网格
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item(key = "") {
                    TvFilterChip(
                        text = "全部 (${all.size})",
                        selected = selectedSourceFilter.isEmpty(),
                        onClick = { selectedSourceFilter = "" }
                    )
                }
                items(sites, key = { it.key }) { (sKey, rows) ->
                    val sName = config.getSource(sKey)?.name ?: sKey
                    TvFilterChip(
                        text = "$sName (${rows.size})",
                        selected = selectedSourceFilter == sKey,
                        onClick = { selectedSourceFilter = sKey }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            FastSearchGrid(modifier = Modifier.fillMaxSize())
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
                    item(key = "") {
                        TvFocusableSurface(
                            onClick = { selectedSourceFilter = "" },
                            selected = selectedSourceFilter.isEmpty(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "全部站点 (${all.size})",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    items(sites, key = { it.key }) { (sKey, rows) ->
                        val sName = config.getSource(sKey)?.name ?: sKey
                        TvFocusableSurface(
                            onClick = { selectedSourceFilter = sKey },
                            selected = selectedSourceFilter == sKey,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "$sName (${rows.size})",
                                color = Color.White,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                FastSearchGrid(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }
}
