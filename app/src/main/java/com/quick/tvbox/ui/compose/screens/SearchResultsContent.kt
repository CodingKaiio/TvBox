package com.quick.tvbox.ui.compose.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.viewmodel.SearchGroup

private fun ApiConfig.siteName(video: Movie.Video): String =
    getSource(video.sourceKey)?.name?.takeIf { it.isNotBlank() } ?: video.sourceKey

private fun Movie.Video.info() = listOfNotNull(year.takeIf { it > 0 }?.toString(), type)
    .filter { it.isNotBlank() }.joinToString(" · ")

private fun Movie.Video.updateText() = note?.takeIf { it.isNotBlank() }
    ?: state?.takeIf { it.isNotBlank() && it != "0" }

/** 普通/快速搜索共用。先选择站点，再使用该条目的原始参数进入详情，不预选或切换播放源。 */
@Composable
internal fun SearchResultsContent(
    groups: List<SearchGroup>,
    config: ApiConfig,
    onNavigateDetail: (String, String) -> Unit,
    modifier: Modifier,
    posters: Boolean = true
) {
    val isMobile = LocalIsMobile.current
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    var choosingKey by remember { mutableStateOf<String?>(null) }
    var openedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var restoreFocus by remember { mutableStateOf(openedKey) }

    fun open(group: SearchGroup, video: Movie.Video) {
        choosingKey = null
        if (!isMobile) openedKey = group.key
        NavSessionStore.prepareDetailHint(video.name, video.pic)
        onNavigateDetail(video.sourceKey, video.id)
    }

    @Composable
    fun Result(group: SearchGroup) {
        val video = group.first
        val single = group.sources.singleOrNull()
        val badge = if (single != null) config.siteName(single) else "${group.sources.size} 个源"
        val click = {
            if (single != null) open(group, single) else choosingKey = group.key
        }
        val focus = resultFocus(restoreFocus == group.key) {
            restoreFocus = null
            openedKey = null
        }
        if (posters) {
            MediaPosterCard(
                title = video.name.orEmpty(), picUrl = video.pic, note = video.updateText(),
                subtitle = video.info(), sourceBadge = badge, onClick = click, modifier = focus
            )
        } else {
            SearchRow(video.name.orEmpty(), listOfNotNull(badge, video.info(), video.updateText()), focus, click)
        }
    }

    if (posters) {
        val spacing = if (isMobile) 10.dp else 12.dp
        LazyVerticalGrid(
            columns = GridCells.Fixed(if (isMobile) 3 else 4), state = gridState,
            horizontalArrangement = Arrangement.spacedBy(spacing), verticalArrangement = Arrangement.spacedBy(spacing),
            contentPadding = PaddingValues(bottom = 16.dp), modifier = modifier
        ) {
            gridItems(groups, key = { it.key }) { Result(it) }
        }
    } else {
        LazyColumn(
            state = listState, verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp), modifier = modifier
        ) {
            items(groups, key = { it.key }) { Result(it) }
        }
    }

    // 只记录卡片标识，弹窗打开时后来返回的站点也能追加到列表末尾。
    val selected = choosingKey?.let { key -> groups.firstOrNull { it.key == key } } ?: return
    TvAdaptiveDialog(
        title = "选择来源 · ${selected.sources.size} 个源",
        onDismiss = { choosingKey = null }, width = 510.dp
    ) {
        Text(selected.first.name.orEmpty(), fontSize = 15.sp, color = Color.White,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        val names = selected.sources.associate { it.sourceKey to config.siteName(it) }
        val counts = names.values.groupingBy { it }.eachCount()
        var focusFirst by remember { mutableStateOf(!isMobile) }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
            contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(selected.sources, key = { it.sourceKey }) { video ->
                val name = names.getValue(video.sourceKey)
                val label = if (counts[name] == 1) name else "$name · ${video.sourceKey}"
                val focus = resultFocus(focusFirst && video === selected.first) { focusFirst = false }
                SearchRow(label, listOfNotNull(video.updateText(), video.info(), video.last), focus) {
                    open(selected, video)
                }
            }
        }
    }
}

@Composable
private fun resultFocus(request: Boolean, onRequested: () -> Unit): Modifier {
    if (!request) return Modifier
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        requester.requestFocus()
        onRequested()
    }
    return Modifier.focusRequester(requester)
}

@Composable
private fun SearchRow(title: String, details: List<String>, modifier: Modifier, onClick: () -> Unit) {
    TvFocusableSurface(
        onClick = onClick, focusScale = 1.01f,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = details.filter { it.isNotBlank() }.joinToString(" · ")
            if (detail.isNotEmpty()) {
                Text(detail, color = Color(0xBBFFFFFF), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
