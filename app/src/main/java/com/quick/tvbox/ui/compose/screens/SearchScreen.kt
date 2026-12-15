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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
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
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.lzy.okgo.OkGo
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.AbsXml
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.cache.SearchHistory
import com.quick.tvbox.catvod.crawler.JsLoader
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import com.quick.tvbox.event.ServerEvent
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.QrCodeImage
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.SearchHelper
import com.quick.tvbox.viewmodel.SourceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private val KEYBOARD_KEYS = listOf(
    "清空", "退格", "A", "B", "C", "D",
    "E", "F", "G", "H", "I", "J",
    "K", "L", "M", "N", "O", "P",
    "Q", "R", "S", "T", "U", "V",
    "W", "X", "Y", "Z", "1", "2",
    "3", "4", "5", "6", "7", "8",
    "9", "0"
)

/**
 * 全网聚合搜索页（双模支持：左侧电视遥控器首字母虚拟键盘 + 扫码远程输入 + 手机原生软键盘输入框）：
 * - 支持参与搜索站点勾选弹窗（SearchHelper）、缩略图海报网格/文字列表双视图切换（SEARCH_VIEW）、搜索历史与豆瓣热搜榜单推荐；
 * - 多站点协程限流并发搜索，结果实时流式上屏。
 */
@Composable
fun SearchScreen(
    initialQuery: String,
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onNavigateFastSearch: (keyword: String) -> Unit,
    onBack: () -> Unit
) {
    val vm: SourceViewModel = viewModel()
    val scope = rememberCoroutineScope()

    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var activeSearchedWord by rememberSaveable { mutableStateOf("") }
    var isPosterView by remember { mutableStateOf(Hawk.get(HawkConfig.SEARCH_VIEW, 1) == 1) }
    var showQrDialog by remember { mutableStateOf(false) }
    var showSourcesDialog by remember { mutableStateOf(false) }

    val searchResults = remember { mutableStateListOf<Movie.Video>() }
    var pendingSiteCount by remember { mutableIntStateOf(0) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val historyFlow = remember { AppDataManager.get().searchDao.observeAll() }
    val searchHistories by historyFlow.collectAsState(initial = emptyList())

    val hotWords = remember {
        try {
            val hotJson = Hawk.get("home_hot", "")
            if (hotJson.isNotEmpty()) {
                val arr = Gson().fromJson(hotJson, JsonObject::class.java)?.getAsJsonArray("data")
                arr?.mapNotNull { it.asJsonObject.get("title")?.asString }?.take(15).orEmpty()
            } else emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun cancelActiveSearchRequests() {
        searchJob?.cancel()
        searchJob = null
        pendingSiteCount = 0
        try {
            OkGo.getInstance().cancelTag("search")
            JsLoader.stopAll()
        } catch (_: Throwable) {
        }
        if (activeSearchedWord.isNotEmpty() && searchResults.isNotEmpty()) {
            NavSessionStore.cachedSearchQuery = activeSearchedWord
            NavSessionStore.cachedSearchResults = searchResults.toList()
        }
    }

    fun openDetailFromSearch(vod: Movie.Video) {
        cancelActiveSearchRequests()
        NavSessionStore.prepareDetailHint(vod.name, vod.pic)
        onNavigateDetail(vod.sourceKey.orEmpty(), vod.id.orEmpty())
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelActiveSearchRequests()
        }
    }

    fun triggerSearch(word: String) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        query = trimmed
        activeSearchedWord = trimmed
        cancelActiveSearchRequests()
        searchResults.clear()
        NavSessionStore.cachedSearchQuery = trimmed
        NavSessionStore.cachedSearchResults = emptyList()

        // 写入 Room 搜索历史
        scope.launch(Dispatchers.IO) {
            try {
                val dao = AppDataManager.get().searchDao
                val existing = dao.getByKeywords(trimmed)
                existing?.forEach { dao.delete(it) }
                dao.insert(SearchHistory().apply { searchKeyWords = trimmed })
            } catch (_: Throwable) {
            }
        }

        val checkedMap = SearchHelper.getSourcesForSearch() ?: HashMap()
        val targets = ApiConfig.get().sourceBeanList
            ?.filter { it.isSearchable && checkedMap.containsKey(it.key) }
            .orEmpty()
        pendingSiteCount = targets.size

        searchJob = scope.launch {
            val sem = Semaphore(4)
            targets.forEach { sb ->
                launch(Dispatchers.IO) {
                    sem.withPermit {
                        try {
                            vm.getSearch(sb.key, trimmed)
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
    }

    // 接收流式搜索结果与远程扫码输入（从详情页返回时直接秒级恢复缓存结果，不重复发包）
    LaunchedEffect(Unit) {
        if (activeSearchedWord.isNotBlank() &&
            NavSessionStore.cachedSearchQuery == activeSearchedWord &&
            NavSessionStore.cachedSearchResults.isNotEmpty()
        ) {
            if (searchResults.isEmpty()) {
                searchResults.addAll(NavSessionStore.cachedSearchResults)
            }
        } else if (initialQuery.isNotBlank()) {
            if (NavSessionStore.cachedSearchQuery == initialQuery.trim() &&
                NavSessionStore.cachedSearchResults.isNotEmpty()
            ) {
                activeSearchedWord = initialQuery.trim()
                searchResults.clear()
                searchResults.addAll(NavSessionStore.cachedSearchResults)
            } else {
                triggerSearch(initialQuery)
            }
        }
        AppEventBus.events.collect { ev ->
            when (ev) {
                is AppEvent.Refresh -> {
                    if (ev.type == RefreshEvent.TYPE_SEARCH_RESULT) {
                        val xml = ev.obj as? AbsXml
                        xml?.movie?.videoList?.forEach { v ->
                            if (!v.id.isNullOrEmpty()) searchResults.add(v)
                        }
                        if (activeSearchedWord.isNotEmpty() && searchResults.isNotEmpty()) {
                            NavSessionStore.cachedSearchQuery = activeSearchedWord
                            NavSessionStore.cachedSearchResults = searchResults.toList()
                        }
                        if (pendingSiteCount > 0) pendingSiteCount--
                    }
                }
                is AppEvent.Server -> {
                    if (ev.type == ServerEvent.SERVER_SEARCH) {
                        val remoteWord = (ev.obj as? String)?.trim().orEmpty()
                        if (remoteWord.isNotEmpty()) {
                            showQrDialog = false
                            triggerSearch(remoteWord)
                        }
                    }
                }
                is AppEvent.RemoteInput -> {
                    showQrDialog = false
                    triggerSearch(ev.text)
                }
                else -> {}
            }
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 16.dp)
    ) {
        // ====== 左栏：输入面板 + 遥控器虚拟键盘 ======
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .width(310.dp)
                .fillMaxHeight()
                .background(Color(0x88161924), RoundedCornerShape(14.dp))
                .padding(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    text = "返回",
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    compact = true,
                    onClick = onBack
                )
                TvActionButton(
                    text = "扫码输入",
                    icon = Icons.Default.QrCode2,
                    compact = true,
                    onClick = { showQrDialog = true }
                )
                TvActionButton(
                    text = "搜索源",
                    icon = Icons.Default.Tune,
                    compact = true,
                    onClick = { showSourcesDialog = true }
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("输入片名或拼音首字母") },
                    modifier = Modifier.weight(1f)
                )
                TvActionButton(
                    text = "搜",
                    icon = Icons.Default.Search,
                    selected = true,
                    compact = true,
                    onClick = { triggerSearch(query) }
                )
            }

            // 6列遥控器虚拟键盘
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(KEYBOARD_KEYS, key = { _, k -> k }) { _, keyLabel ->
                    TvFocusableSurface(
                        onClick = {
                            when (keyLabel) {
                                "清空" -> {
                                    query = ""
                                    activeSearchedWord = ""
                                    searchResults.clear()
                                }
                                "退格" -> {
                                    if (query.isNotEmpty()) {
                                        query = query.dropLast(1)
                                    }
                                }
                                else -> {
                                    query += keyLabel
                                }
                            }
                        },
                        contentPadding = PaddingValues(vertical = 8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = keyLabel,
                            color = Color.White,
                            fontSize = if (keyLabel.length > 1) 11.sp else 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
            }
        }

        // ====== 右栏：历史/热搜词 或 流式搜索结果 ======
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (activeSearchedWord.isEmpty()) "搜索历史与热门影视"
                        else "「$activeSearchedWord」搜索结果 (${searchResults.size})",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (pendingSiteCount > 0) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text("剩余 $pendingSiteCount 站...", color = Color(0xAAFFFFFF), fontSize = 12.sp)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activeSearchedWord.isNotEmpty()) {
                        TvActionButton(
                            text = "快搜分栏",
                            compact = true,
                            onClick = { onNavigateFastSearch(activeSearchedWord) }
                        )
                    }
                    TvActionButton(
                        text = if (isPosterView) "海报" else "列表",
                        icon = if (isPosterView) Icons.Default.GridView else Icons.Default.ViewList,
                        compact = true,
                        onClick = {
                            isPosterView = !isPosterView
                            Hawk.put(HawkConfig.SEARCH_VIEW, if (isPosterView) 1 else 0)
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (activeSearchedWord.isEmpty()) {
                // 未发起搜索时展示搜索历史与热搜榜
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (searchHistories.isNotEmpty()) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("历史搜索", color = Color(0xCCFFFFFF), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                TvActionButton(
                                    text = "清空历史",
                                    icon = Icons.Default.DeleteSweep,
                                    compact = true,
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            AppDataManager.get().searchDao.deleteAll()
                                        }
                                    }
                                )
                            }
                        }
                        item {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                searchHistories.take(8).forEach { h ->
                                    TvActionButton(
                                        text = h.searchKeyWords ?: "",
                                        compact = true,
                                        onClick = { triggerSearch(h.searchKeyWords ?: "") }
                                    )
                                }
                            }
                        }
                    }

                    if (hotWords.isNotEmpty()) {
                        item {
                            Text("豆瓣热搜榜", color = Color(0xCCFFFFFF), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        items(hotWords.chunked(3)) { rowWords ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                rowWords.forEach { w ->
                                    TvActionButton(
                                        text = w,
                                        modifier = Modifier.weight(1f),
                                        onClick = { triggerSearch(w) }
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (searchResults.isEmpty()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = if (pendingSiteCount > 0) "正在检索各大站点，请稍候..." else "未找到相关影视结果",
                        color = Color(0x88FFFFFF),
                        fontSize = 15.sp
                    )
                }
            } else if (isPosterView) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(
                        searchResults,
                        key = { idx, v -> "${v.sourceKey}_${v.id}_$idx" },
                        contentType = { _, _ -> "poster" }
                    ) { _, vod ->
                        val sName = ApiConfig.get().getSource(vod.sourceKey)?.name ?: vod.sourceKey
                        MediaPosterCard(
                            title = vod.name ?: "",
                            picUrl = vod.pic,
                            note = vod.note,
                            sourceBadge = sName,
                            onClick = { openDetailFromSearch(vod) }
                        )
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        searchResults,
                        key = { "${it.sourceKey}_${it.id}_${it.hashCode()}" }
                    ) { vod ->
                        val sName = ApiConfig.get().getSource(vod.sourceKey)?.name ?: vod.sourceKey
                        TvFocusableSurface(
                            onClick = { openDetailFromSearch(vod) },
                            focusScale = 1.01f,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "[$sName]  ${vod.name}",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!vod.note.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(vod.note, color = Color(0xBBFFFFFF), fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 手机扫码远程输入弹窗
    if (showQrDialog) {
        val serverUrl = remember { ControlManager.get().getAddress(false).orEmpty() }
        TvAdaptiveDialog(
            title = "手机扫码远程输入搜索词",
            width = 460.dp,
            onDismiss = { showQrDialog = false }
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                QrCodeImage(content = serverUrl, modifier = Modifier.size(200.dp))
                Text(
                    text = "手机与电视连接同一 Wi-Fi，扫码或浏览器访问：\n$serverUrl",
                    color = Color(0xDDFFFFFF),
                    fontSize = 13.sp
                )
            }
        }
    }

    // 搜索参与源勾选弹窗
    if (showSourcesDialog) {
        SearchSourcesCheckboxDialog(onDismiss = { showSourcesDialog = false })
    }
}

@Composable
private fun SearchSourcesCheckboxDialog(
    onDismiss: () -> Unit
) {
    val allSearchable = remember {
        ApiConfig.get().sourceBeanList?.filter { it.isSearchable }.orEmpty()
    }
    val checkedState = remember {
        val map = SearchHelper.getSourcesForSearch() ?: HashMap()
        mutableStateMapOf<String, Boolean>().apply {
            allSearchable.forEach { sb ->
                put(sb.key, map.containsKey(sb.key))
            }
        }
    }

    fun persist() {
        val out = HashMap<String, String>()
        checkedState.forEach { (k, v) -> if (v) out[k] = "1" }
        SearchHelper.putCheckedSources(out)
    }

    TvAdaptiveDialog(
        title = "勾选参与搜索的数据源 (${checkedState.count { it.value }}/${allSearchable.size})",
        width = 660.dp,
        onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = "全选",
                    compact = true,
                    onClick = {
                        allSearchable.forEach { checkedState[it.key] = true }
                        persist()
                    }
                )
                TvActionButton(
                    text = "全不选",
                    compact = true,
                    onClick = {
                        allSearchable.forEach { checkedState[it.key] = false }
                        persist()
                    }
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
            ) {
                items(allSearchable.size, key = { allSearchable[it].key }) { idx ->
                    val sb = allSearchable[idx]
                    val checked = checkedState[sb.key] == true
                    TvFocusableSurface(
                        onClick = {
                            checkedState[sb.key] = !checked
                            SearchHelper.putCheckedSource(sb.key, !checked)
                        },
                        selected = checked,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (checked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = sb.name ?: sb.key,
                                color = Color.White,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
