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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.cache.SearchHistory
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.ServerEvent
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.QrCodeImage
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.SearchHelper
import com.quick.tvbox.viewmodel.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val KEYBOARD_KEYS = listOf(
    "A", "B", "C", "D", "E", "F",
    "G", "H", "I", "J", "K", "L",
    "M", "N", "O", "P", "Q", "R",
    "S", "T", "U", "V", "W", "X",
    "Y", "Z", "1", "2", "3", "4",
    "5", "6", "7", "8", "9", "0"
)

/**
 * 全网聚合搜索页（双模支持：左侧电视遥控器首字母虚拟键盘 + 扫码远程输入 + 手机原生软键盘输入框）：
 * - 支持参与搜索站点勾选弹窗（SearchHelper）、缩略图海报网格/文字列表双视图切换（SEARCH_VIEW）、搜索历史与豆瓣热搜榜单推荐；
 * - 多站点协程限流并发搜索，结果实时流式上屏。
 */
@Composable
fun SearchScreen(
    initialQuery: String,
    showBackButton: Boolean = true,
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onNavigateFastSearch: (keyword: String) -> Unit,
    onBack: () -> Unit,
    config: ApiConfig = ApiConfig.get()
) {
    val isMobile = LocalIsMobile.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val vm: SearchViewModel = viewModel()
    val scope = rememberCoroutineScope()

    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var activeSearchedWord by rememberSaveable(initialQuery) { mutableStateOf("") }
    var initialSearchPending by rememberSaveable(initialQuery) { mutableStateOf(initialQuery.isNotBlank()) }
    var requestId by rememberSaveable(initialQuery) { mutableIntStateOf(0) }
    var keyboardWord by remember { mutableStateOf<String?>(null) }
    var isPosterView by remember { mutableStateOf(Hawk.get(HawkConfig.SEARCH_VIEW, 1) == 1) }
    var showQrDialog by remember { mutableStateOf(false) }
    var showSourcesDialog by remember { mutableStateOf(false) }
    var editingTitle by remember { mutableStateOf(false) }

    val session = remember(config, activeSearchedWord, requestId) {
        vm.session(config, activeSearchedWord, quick = false, requestId = requestId)
    }
    val searchResults = session.hits
    val pendingSiteCount = session.remaining
    LaunchedEffect(session) { vm.resumeSearch(session) }

    val historyFlow = remember { AppDataManager.get().searchDao.observeAll() }
    val searchHistories by historyFlow.collectAsState(initial = emptyList())

    val hotWords = remember {
        try {
            val hotJson = Hawk.get("home_hot", "")
            if (hotJson.isNotEmpty()) {
                val arr = Gson().fromJson(hotJson, JsonObject::class.java)?.getAsJsonArray("data")
                arr?.mapNotNull { it.asJsonObject.get("title")?.asString?.trim()?.takeIf(String::isNotEmpty) }
                    ?.take(15).orEmpty()
            } else emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun updateInput(value: String, autoSearch: Boolean = false) {
        query = value
        keyboardWord = value.takeIf { autoSearch && it.isNotBlank() }
        if (value.isBlank()) activeSearchedWord = ""
    }

    fun openDetailFromSearch(vod: Movie.Video) {
        NavSessionStore.prepareDetailHint(vod.name, vod.pic)
        onNavigateDetail(vod.sourceKey.orEmpty(), vod.id.orEmpty())
    }

    fun triggerSearch(word: String) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        editingTitle = false
        keyboardController?.hide()
        updateInput(trimmed)
        activeSearchedWord = trimmed
        requestId++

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
    }

    // 仅接收远程输入，不再消费无请求标识的结果事件。清空后恢复页面也不重放初始词。
    LaunchedEffect(initialQuery) {
        if (initialSearchPending) {
            initialSearchPending = false
            triggerSearch(initialQuery)
        }
        AppEventBus.events.collect { ev ->
            when (ev) {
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

    @Composable
    fun SearchResultsBody() {
        if (activeSearchedWord.isEmpty()) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                if (searchHistories.isEmpty() && hotWords.isEmpty()) {
                    item {
                        Text(
                            if (isMobile) "输入片名，搜索已选站点" else "输入片名首字母，或用手机扫码输入",
                            color = Color(0xAAFFFFFF), fontSize = 15.sp,
                            modifier = Modifier.padding(vertical = 16.dp)
                        )
                    }
                }
                if (searchHistories.isNotEmpty()) {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("搜索历史", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            TvActionButton(
                                text = "清空",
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
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 4.dp, horizontal = 3.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(searchHistories.take(15), key = { it.id }) { h ->
                                TvFilterChip(
                                    text = h.searchKeyWords ?: "",
                                    selected = false,
                                    modifier = Modifier.widthIn(max = if (isMobile) 180.dp else 220.dp),
                                    onClick = { triggerSearch(h.searchKeyWords ?: "") }
                                )
                            }
                        }
                    }
                }

                if (hotWords.isNotEmpty()) {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = if (searchHistories.isEmpty()) 4.dp else 12.dp, bottom = 4.dp)
                        ) {
                            Icon(Icons.Default.LocalFireDepartment, null, tint = Color(0xFFFF805A), modifier = Modifier.size(21.dp))
                            Text("热搜榜", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text("豆瓣热播", color = Color(0x99FFFFFF), fontSize = 12.sp)
                        }
                    }
                    val rowSize = if (isMobile) 2 else 3
                    items((hotWords.size + rowSize - 1) / rowSize) { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            repeat(rowSize) { col ->
                                val index = row * rowSize + col
                                val title = hotWords.getOrNull(index)
                                if (title == null) {
                                    Spacer(modifier = Modifier.weight(1f))
                                } else {
                                    RankedSearchTitle(index + 1, title, Modifier.weight(1f)) { triggerSearch(title) }
                                }
                            }
                        }
                    }
                }
            }
        } else if (searchResults.isEmpty()) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text(
                    text = when {
                        pendingSiteCount > 0 -> "正在检索各大站点，请稍候..."
                        session.keys.isEmpty() -> "没有可搜索的站点，请检查订阅和搜源勾选"
                        session.failures == session.keys.size -> "站点请求失败或超时，请重新搜索"
                        else -> "未找到相关影视结果"
                    },
                    color = Color(0x88FFFFFF),
                    fontSize = 15.sp
                )
            }
        } else if (isPosterView) {
            val spacing = if (isMobile) 10.dp else 12.dp
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 3 else 4),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(
                    searchResults,
                    key = { idx, v -> "${v.sourceKey}_${v.id}_$idx" },
                    contentType = { _, _ -> "poster" }
                ) { _, vod ->
                    val sName = config.getSource(vod.sourceKey)?.name ?: vod.sourceKey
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
                    val sName = config.getSource(vod.sourceKey)?.name ?: vod.sourceKey
                    TvFocusableSurface(
                        onClick = { openDetailFromSearch(vod) },
                        focusScale = 1.01f,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = vod.name.orEmpty(),
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = listOfNotNull(sName, vod.note).filter { it.isNotBlank() }.joinToString(" · "),
                                color = Color(0xBBFFFFFF), fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun SearchResultsPanel(modifier: Modifier) {
        Column(modifier) {
            if (activeSearchedWord.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                ) {
                    if (pendingSiteCount > 0) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (isMobile) "${searchResults.size} 条结果" else "${searchResults.size} 条结果 · $activeSearchedWord",
                            color = Color.White, fontSize = if (isMobile) 14.sp else 17.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (pendingSiteCount > 0) {
                            Text("还在搜索 $pendingSiteCount 个站点", color = Color(0xAAFFFFFF),
                                fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    TvActionButton(
                        text = "按站分栏", compact = true,
                        onClick = { onNavigateFastSearch(activeSearchedWord) }
                    )
                    TvActionButton(
                        text = if (isPosterView) "列表" else "海报",
                        icon = if (isPosterView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                        compact = true,
                        onClick = {
                            isPosterView = !isPosterView
                            Hawk.put(HawkConfig.SEARCH_VIEW, if (isPosterView) 1 else 0)
                        }
                    )
                }
            }
            SearchResultsBody()
        }
    }

    if (isMobile) {
        // ====== 手机竖屏版：上搜索栏 + 下 3 列海报流纵向布局 ======
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (showBackButton) {
                    TvFocusableSurface(
                        onClick = onBack, modifier = Modifier.size(40.dp),
                        defaultBg = Color.Transparent, focusBorderWidth = 0.dp
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White,
                            modifier = Modifier.align(Alignment.Center))
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { updateInput(it) },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    placeholder = { Text("搜索片名", fontSize = 14.sp, maxLines = 1) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            TvFocusableSurface(
                                onClick = { updateInput("") },
                                defaultBg = Color.Transparent,
                                focusBorderWidth = 0.dp,
                                contentPadding = PaddingValues(10.dp)
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "清空", tint = Color(0xAAFFFFFF), modifier = Modifier.size(18.dp))
                            }
                        }
                    } else null,
                    modifier = Modifier.weight(1f)
                )
                TvActionButton(
                    text = "搜索",
                    isPrimaryHero = true,
                    compact = true,
                    onClick = { triggerSearch(query) }
                )
                TvActionButton(
                    text = "搜源",
                    icon = Icons.Default.Tune,
                    compact = true,
                    onClick = {
                        keyboardController?.hide()
                        showSourcesDialog = true
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            SearchResultsPanel(Modifier.weight(1f))
        }
    } else {
        // ====== 电视横屏版（参考云视听极光 TV 搜索页：左标准 6×6 首字母键盘 + 即输即搜 + 右海报流） ======
        LaunchedEffect(keyboardWord) {
            val word = keyboardWord ?: return@LaunchedEffect
            delay(650L)
            if (word == keyboardWord && word == query && word.trim() != activeSearchedWord) {
                triggerSearch(word)
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 28.dp, vertical = 18.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .width(326.dp)
                    .fillMaxHeight()
                    .background(Color(0xA6161926), RoundedCornerShape(16.dp))
                    .padding(16.dp)
            ) {
                // 顶栏：返回 + 标题 + 扫码输入
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TvActionButton(
                            text = "返回",
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            compact = true,
                            onClick = onBack
                        )
                        Text(
                            text = "全网搜索",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    TvActionButton(
                        text = "手机扫码",
                        icon = Icons.Default.QrCode2,
                        compact = true,
                        onClick = { showQrDialog = true }
                    )
                }

                // 输入框与立即搜索按钮
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // 导航经过这里不能激活系统输入法，否则会遮住自带的 6×6 键盘。
                    TvFocusableSurface(
                        onClick = { editingTitle = true },
                        modifier = Modifier.weight(1f).height(42.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) { focused ->
                        Text(query.ifBlank { "拼音首字母 / 片名" }, fontSize = 13.sp,
                            color = if (focused || query.isNotEmpty()) Color.White else Color(0xBBFFFFFF),
                            modifier = Modifier.align(Alignment.CenterStart), maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    TvActionButton(
                        text = "搜索",
                        icon = Icons.Default.Search,
                        isPrimaryHero = true,
                        compact = true,
                        onClick = { triggerSearch(query) }
                    )
                }

                // 独立快捷控制键行（不占用下方 A-Z 标准 6×6 字母位置，完全符合遥控器肌肉记忆）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TvActionButton(
                        text = "退格",
                        icon = Icons.AutoMirrored.Filled.Backspace,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = { updateInput(query.dropLast(1), autoSearch = true) }
                    )
                    TvActionButton(
                        text = "清空",
                        icon = Icons.Default.Clear,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = { updateInput("") }
                    )
                    TvActionButton(
                        text = "搜源",
                        icon = Icons.Default.Tune,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = { showSourcesDialog = true }
                    )
                }

                // 标准 6×6 A-Z + 0-9 大字首字母键盘（左上角第1格固定为 A）
                val firstKey = remember { FocusRequester() }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    itemsIndexed(KEYBOARD_KEYS, key = { _, k -> k }) { index, keyLabel ->
                        if (index == 0) {
                            LaunchedEffect(Unit) {
                                if (query.isEmpty()) firstKey.requestFocus()
                            }
                        }
                        TvFocusableSurface(
                            onClick = { updateInput(query + keyLabel, autoSearch = true) },
                            focusScale = 1.08f,
                            shape = RoundedCornerShape(8.dp),
                            defaultBg = Color(0x22FFFFFF),
                            contentPadding = PaddingValues(vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth().then(
                                if (index == 0) Modifier.focusRequester(firstKey) else Modifier
                            )
                        ) { isFocused ->
                            Text(
                                text = keyLabel,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = if (isFocused) FontWeight.ExtraBold else FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                    }
                }
            }

            SearchResultsPanel(Modifier.weight(1f).fillMaxHeight())
        }

        if (editingTitle) {
            TvAdaptiveDialog("输入片名", onDismiss = { editingTitle = false }) {
                val inputFocus = remember { FocusRequester() }
                var draft by remember { mutableStateOf(query) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = draft, onValueChange = { draft = it }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { triggerSearch(draft) }),
                        modifier = Modifier.weight(1f).focusRequester(inputFocus)
                    )
                    TvActionButton("搜索", onClick = { triggerSearch(draft) }, isPrimaryHero = true)
                }
                LaunchedEffect(Unit) { inputFocus.requestFocus() }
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
        SearchSourcesCheckboxDialog(config) { changed ->
            showSourcesDialog = false
            if (changed && activeSearchedWord.isNotEmpty()) requestId++
        }
    }
}

@Composable
private fun RankedSearchTitle(rank: Int, title: String, modifier: Modifier, onClick: () -> Unit) {
    val isMobile = LocalIsMobile.current
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier,
        focusScale = 1.02f,
        focusBorderWidth = if (isMobile) 0.dp else 2.dp,
        defaultBg = if (isMobile) Color.Transparent else Color(0x14FFFFFF),
        contentPadding = PaddingValues(horizontal = if (isMobile) 2.dp else 10.dp, vertical = 10.dp)
    ) { focused ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            val foreground = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
            Text(
                text = rank.toString(),
                color = if (focused) foreground else when (rank) {
                    1 -> Color(0xFFFF6259)
                    2 -> Color(0xFFFF9355)
                    3 -> Color(0xFFFFCB61)
                    else -> Color(0x99FFFFFF)
                },
                fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1,
                modifier = Modifier.width(27.dp)
            )
            Text(
                text = title, color = foreground, fontSize = if (isMobile) 14.sp else 15.sp,
                fontWeight = if (rank <= 3 || focused) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchSourcesCheckboxDialog(
    config: ApiConfig,
    onDismiss: (changed: Boolean) -> Unit
) {
    val allSearchable = remember(config) {
        config.sourceBeanList.filter { it.isSearchable }
    }
    val initial = remember(config) { SearchHelper.getSourcesForSearch(config) }
    val checkedState = remember(config) {
        mutableStateMapOf<String, Boolean>().apply {
            allSearchable.forEach { sb ->
                put(sb.key, initial.containsKey(sb.key))
            }
        }
    }

    fun persist() {
        val out = HashMap<String, String>()
        checkedState.forEach { (k, v) -> if (v) out[k] = "1" }
        SearchHelper.putCheckedSources(config, out)
    }

    TvAdaptiveDialog(
        title = "搜索站点 (${checkedState.count { it.value }}/${allSearchable.size})",
        dismissLabel = "完成",
        width = 660.dp,
        onDismiss = { onDismiss(checkedState.any { (key, value) -> value != (key in initial) }) }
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

            val isMobile = LocalIsMobile.current
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 2 else 3),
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
                            persist()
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
