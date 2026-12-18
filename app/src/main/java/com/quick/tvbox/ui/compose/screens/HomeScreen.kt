package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.lzy.okgo.OkGo
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.AbsSortXml
import com.quick.tvbox.bean.AbsXml
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.bean.MovieSort
import com.quick.tvbox.bean.SourceBean
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvChannelTab
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.UA
import com.quick.tvbox.viewmodel.SourceViewModel
import com.quick.tvbox.viewmodel.SubscriptionViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private class CategoryRequest(val page: Int, val result: LiveData<AbsXml>)

/**
 * 首页全量 Compose 实现（整合原 HomeActivity + UserFragment + GridFragment）：
 * - 启动自动拉取并解密订阅配置 + Spider JAR、支持默认启动进直播、数据源弹窗切换（带搜索过滤）、实时时钟；
 * - 顶部/底部搜索与设置按钮位置动态跟随 HawkConfig、支持双击返回退出、推荐区支持豆瓣热播/站点推荐/观看历史（含长按删除模式）；
 * - 分类区支持横向无限分类栏、多维筛选折叠抽屉（SortFilter）、网格/行列表样式切换与触底自动加载下一页。
 */
@Composable
fun HomeScreen(
    subscriptions: SubscriptionViewModel,
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onNavigateSearch: (query: String) -> Unit,
    onNavigateFastSearch: (keyword: String) -> Unit,
    onNavigateLive: () -> Unit,
    onNavigateDrive: () -> Unit,
    onNavigateHistory: () -> Unit,
    onNavigateCollect: () -> Unit,
    onNavigateDownloads: () -> Unit = {},
    onNavigatePush: () -> Unit,
    onNavigateApps: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isMobile = LocalIsMobile.current
    val sourceVm: SourceViewModel = viewModel()
    val scope = rememberCoroutineScope()

    val config = subscriptions.config
    val currentSourceKey = subscriptions.home.key.orEmpty()
    val isConfigLoading = subscriptions.progress != null
    var isSortLoading by remember { mutableStateOf(false) }
    var loadingRecommendations by remember { mutableStateOf(false) }
    var siteError by remember { mutableStateOf<String?>(null) }
    val loadingStatusText = subscriptions.progress ?: if (isSortLoading) "正在加载站点分类" else "正在加载站点推荐"
    var sortRequest by remember { mutableStateOf<LiveData<AbsSortXml>?>(null) }
    var listRequest by remember { mutableStateOf<CategoryRequest?>(null) }
    var listError by remember { mutableStateOf<String?>(null) }
    var selectedSortId by rememberSaveable { mutableStateOf("my0") }
    var previousSite by rememberSaveable { mutableStateOf("") }
    var currentFolderSortId by remember { mutableStateOf<String?>(null) }
    val folderIdStack = remember { mutableStateListOf<String>() }
    var showSourcePicker by remember { mutableStateOf(false) }
    var showFilterPanel by remember { mutableStateOf(false) }

    var homeRecMode by remember { mutableIntStateOf(Hawk.get(HawkConfig.HOME_REC, 1)) }
    var homeGridStyle by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_REC_STYLE, true)) }
    val showSourceInHeader = remember { Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true) }
    val menuInTop = remember { Hawk.get(HawkConfig.HOME_MENU_POSITION, true) }
    val searchInTop = remember { Hawk.get(HawkConfig.HOME_SEARCH_POSITION, false) }
    var deleteHistoryMode by remember { mutableStateOf(false) }

    var clockText by remember { mutableStateOf("") }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    val sortList = remember { mutableStateListOf<MovieSort.SortData>() }
    val siteRecVideos = remember { mutableStateListOf<Movie.Video>() }
    val doubanHotVideos = remember { mutableStateListOf<Movie.Video>() }
    val categoryVideos = remember { mutableStateListOf<Movie.Video>() }
    var categoryPage by remember { mutableIntStateOf(0) }
    var categoryPageCount by remember { mutableIntStateOf(1) }
    val activeFilterSelections = remember { mutableStateMapOf<String, String>() }

    // 续看横栏与最近观看共用同一次 Room 观察。
    val recordFlow = remember { AppDataManager.get().vodRecordDao.observeAll(30) }
    var historyVideos by remember { mutableStateOf<List<Movie.Video>>(emptyList()) }
    LaunchedEffect(recordFlow) {
        recordFlow.collect { records ->
            val vods = withContext(Dispatchers.IO) {
                RoomDataManger.getAllVodRecord(20).map { info ->
                    Movie.Video().apply {
                        id = info.id
                        sourceKey = info.sourceKey
                        name = info.name
                        pic = info.pic
                        note = if (!info.playNote.isNullOrEmpty()) "上次看到 ${info.playNote}" else ""
                    }
                }
            }
            historyVideos = vods
            if (vods.isEmpty()) deleteHistoryMode = false
        }
    }

    // 实时时钟
    LaunchedEffect(Unit) {
        if (isMobile) return@LaunchedEffect
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        while (isActive) {
            clockText = sdf.format(Date())
            delay(1000L)
        }
    }

    fun requestCategory(sort: MovieSort.SortData, page: Int = 1) {
        if (page == 1) {
            categoryVideos.clear()
            categoryPage = 0
            categoryPageCount = 1
        }
        listError = null
        // 快速切换筛选时，正在执行的爬虫不能读到下一次请求的筛选参数。
        val query = MovieSort.SortData(currentFolderSortId ?: sort.id, sort.name).apply {
            filters = sort.filters
            filterSelect = HashMap(sort.filterSelect.orEmpty())
            flag = sort.flag
        }
        listRequest = CategoryRequest(page, sourceVm.getList(query, page))
    }

    fun loadHomeSourceCategories(reset: Boolean = true) {
        siteError = null
        loadingRecommendations = false
        sortRequest = null
        listRequest = null
        listError = null
        currentFolderSortId = null
        folderIdStack.clear()
        activeFilterSelections.clear()
        showFilterPanel = false
        deleteHistoryMode = false
        categoryVideos.clear()
        siteRecVideos.clear()
        sortList.clear()
        if (reset) selectedSortId = "my0"
        isSortLoading = currentSourceKey.isNotEmpty()
        if (isSortLoading) sortRequest = sourceVm.getSort(currentSourceKey)
    }

    // 同地址重载也会得到新的配置实例。仅首页在前台时拉分类，返回时不重复下载配置或 JAR。
    LaunchedEffect(config, currentSourceKey) {
        val site = "${config.loadedApiUrl}\n$currentSourceKey"
        loadHomeSourceCategories(reset = previousSite != site)
        previousSite = site
        if (subscriptions.autoEnterLive) {
            subscriptions.autoEnterLive = false
            onNavigateLive()
        }
    }

    // 豆瓣热播数据加载（按天缓存）；切换到站点推荐且当前为空时自动补拉
    LaunchedEffect(homeRecMode) {
        if (homeRecMode == 0 && doubanHotVideos.isEmpty()) {
            val list = withContext(Dispatchers.IO) { fetchDoubanHotList() }
            doubanHotVideos.clear()
            doubanHotVideos.addAll(list)
        } else if (homeRecMode == 1 && siteRecVideos.isEmpty() && currentSourceKey.isNotEmpty() && !isSortLoading && !isConfigLoading) {
            isSortLoading = true
            sortRequest = sourceVm.getSort(currentSourceKey)
        }
    }

    LaunchedEffect(sortRequest, isSortLoading, loadingRecommendations) {
        if (!isSortLoading && !loadingRecommendations) return@LaunchedEffect
        delay(18_000L)
        siteError = if (isSortLoading) "加载站点超时" else "加载推荐超时"
        if (isSortLoading) selectedSortId = "my0"
        isSortLoading = false
        loadingRecommendations = false
        sortRequest = null
    }

    // 分类和推荐可分两次返回，旧请求的观察者随请求替换一起移除。
    DisposableEffect(sortRequest) {
        val request = sortRequest
        val sortObserver = Observer<AbsSortXml?> { data ->
            if (sortRequest !== request) return@Observer
            val firstResult = isSortLoading
            isSortLoading = false
            loadingRecommendations = data?.loadingRecommendations == true
            siteError = if (data == null) "站点加载失败，请重试或切换站点" else null
            val activeKey = currentSourceKey
            val rawClasses = data?.classes?.sortList ?: ArrayList()
            val adjusted = DefaultConfig.adjustSort(activeKey, rawClasses, true)
            sortList.clear()
            sortList.addAll(adjusted)
            if (selectedSortId != "my0" && adjusted.none { it.id == selectedSortId }) {
                selectedSortId = "my0"
            }
            if (firstResult && selectedSortId != "my0" && listRequest == null) {
                adjusted.firstOrNull { it.id == selectedSortId }?.let { requestCategory(it) }
            }
            if (data?.videoList != null) {
                siteRecVideos.clear()
                data.videoList.forEach { v ->
                    if (v.sourceKey.isNullOrEmpty()) v.sourceKey = activeKey
                }
                siteRecVideos.addAll(data.videoList)
            }
        }
        request?.observeForever(sortObserver)
        onDispose { request?.removeObserver(sortObserver) }
    }
    LaunchedEffect(listRequest) {
        val request = listRequest ?: return@LaunchedEffect
        delay(18_000L)
        if (request === listRequest) {
            listRequest = null
            listError = "第 ${request.page} 页加载超时"
        }
    }
    DisposableEffect(listRequest) {
        val request = listRequest
        val listObserver = Observer<AbsXml?> { res ->
            if (request == null || listRequest !== request) return@Observer
            listRequest = null
            val movie = res?.movie
            if (movie == null) {
                listError = "第 ${request.page} 页加载失败"
                return@Observer
            }
            // 成功才推进页码。失败期间保留列表和滚动位置，重试仍请求原页。
            categoryPage = request.page
            val pageItems = movie.videoList.orEmpty()
            pageItems.forEach { v ->
                if (v.sourceKey.isNullOrEmpty()) v.sourceKey = currentSourceKey
            }
            categoryVideos.addAll(pageItems)
            categoryPageCount = when {
                pageItems.isEmpty() -> categoryPage
                movie.pagecount > 0 -> movie.pagecount
                pageItems.size >= 15 -> categoryPage + 1
                else -> categoryPage
            }
        }
        request?.result?.observeForever(listObserver)
        onDispose { request?.result?.removeObserver(listObserver) }
    }

    fun selectCategory(sort: MovieSort.SortData) {
        deleteHistoryMode = false
        // 再次点击当前已选中的分类 Tab：若有筛选项则直接展开/收起筛选抽屉（对齐原版遥控器操作）
        if (selectedSortId == sort.id && sort.id != "my0") {
            if (!sort.filters.isNullOrEmpty()) {
                showFilterPanel = !showFilterPanel
            }
            return
        }
        selectedSortId = sort.id
        currentFolderSortId = null
        folderIdStack.clear()
        showFilterPanel = false
        activeFilterSelections.clear()
        sort.filterSelect?.forEach { (k, v) -> activeFilterSelections[k] = v }
        if (sort.id != "my0") requestCategory(sort) else listRequest = null
    }

    fun loadNextCategoryPage() {
        val currentSort = sortList.firstOrNull { it.id == selectedSortId } ?: return
        if (selectedSortId == "my0" || listRequest != null || categoryPage >= categoryPageCount) return
        requestCategory(currentSort, categoryPage + 1)
    }

    fun handlePosterClick(vod: Movie.Video) {
        // 续看和推荐可能同时显示同一影片，只有历史列表里的对象允许删除。
        if (deleteHistoryMode && historyVideos.any { it === vod } && !vod.id.isNullOrEmpty()) {
            scope.launch(Dispatchers.IO) {
                val info = RoomDataManger.getVodInfo(vod.sourceKey, vod.id)
                if (info != null) {
                    RoomDataManger.deleteVodRecord(vod.sourceKey, info)
                }
            }
            Toast.makeText(context, "已删除该条历史记录", Toast.LENGTH_SHORT).show()
            return
        }
        // 文件夹型分类条目（如 Alist / Bili / 网盘目录）进入子目录栈而非跳详情页
        val activeSort = sortList.firstOrNull { it.id == selectedSortId }
        if (selectedSortId != "my0" && vod.tag == "folder" && !vod.id.isNullOrEmpty() && activeSort != null) {
            folderIdStack.add(currentFolderSortId ?: selectedSortId)
            currentFolderSortId = vod.id
            requestCategory(activeSort)
            return
        }
        val vid = vod.id.orEmpty()
        val sk = vod.sourceKey?.takeIf { it.isNotEmpty() } ?: currentSourceKey
        if (vid.isNotEmpty() && !vid.startsWith("msearch:")) {
            NavSessionStore.prepareDetailHint(vod.name, vod.pic)
            onNavigateDetail(sk, vid)
        } else {
            val title = vod.name.orEmpty()
            if (vid.startsWith("msearch:") || Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                onNavigateFastSearch(title)
            } else {
                onNavigateSearch(title)
            }
        }
    }

    // 返回键：退出历史删除模式 -> 收起筛选 -> 返回上级子目录 -> 分类页回到「首页」Tab -> 双击退出应用
    BackHandler {
        when {
            deleteHistoryMode -> deleteHistoryMode = false
            showFilterPanel -> showFilterPanel = false
            folderIdStack.isNotEmpty() -> {
                val prevId = folderIdStack.removeAt(folderIdStack.lastIndex)
                val targetFolderId = if (prevId == selectedSortId && folderIdStack.isEmpty()) null else prevId
                currentFolderSortId = targetFolderId
                val activeSort = sortList.firstOrNull { it.id == selectedSortId }
                if (activeSort != null) requestCategory(activeSort)
            }
            selectedSortId != "my0" -> {
                listRequest = null
                selectedSortId = "my0"
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    activity?.finish()
                } else {
                    lastBackPressMs = now
                    Toast.makeText(context, "再按一次返回键退出应用", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (isMobile) 14.dp else 28.dp,
                vertical = if (isMobile) 6.dp else 12.dp
            )
    ) {
        // ====== 1. 顶部状态与站点栏（腾讯视频手机顶栏 vs 云视听极光 TV 顶栏） ======
        val homeSourceName = subscriptions.home.name?.takeIf { it.isNotBlank() } ?: "添加订阅"
        val openSource = { if (currentSourceKey.isEmpty()) subscriptions.edit() else showSourcePicker = true }
        if (isMobile) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    text = "$homeSourceName ▾",
                    modifier = Modifier.widthIn(max = 140.dp),
                    icon = Icons.Default.Storage,
                    selected = true,
                    compact = true,
                    onClick = openSource
                )

                // 移动端顶栏沉浸式圆角搜索入口框
                TvFocusableSurface(
                    onClick = { onNavigateSearch("") },
                    focusScale = 1.0f,
                    focusBorderWidth = 0.dp,
                    shape = RoundedCornerShape(20.dp),
                    defaultBg = Color(0xCC1C2030),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "搜索",
                            tint = Color(0x99FFFFFF),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "搜索片名、演员",
                            color = Color(0x99FFFFFF),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (selectedSortId != "my0") {
                    val activeSort = sortList.firstOrNull { it.id == selectedSortId }
                    if (!activeSort?.filters.isNullOrEmpty()) {
                        TvActionButton(
                            text = if (activeFilterSelections.isEmpty()) "筛选" else "筛选(${activeFilterSelections.size})",
                            icon = Icons.Default.FilterList,
                            compact = true,
                            selected = showFilterPanel || activeFilterSelections.isNotEmpty(),
                            onClick = { showFilterPanel = !showFilterPanel }
                        )
                    }
                }
            }
        } else {
            // TV 端：参考云视听极光顶部工具栏（左侧：站点胶囊 + 极光长条搜索框 + 历史/设置/筛选；右侧：加载状态 + 大字客厅时钟）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TvActionButton(
                        text = if (showSourceInHeader) "$homeSourceName ▾" else "切换站点 ▾",
                        modifier = Modifier.widthIn(max = 164.dp),
                        icon = Icons.Default.Storage,
                        selected = true,
                        compact = true,
                        onClick = openSource
                    )

                    // 分类页没有功能栏，始终保留顶栏搜索。
                    if (searchInTop || selectedSortId != "my0") TvFocusableSurface(
                        onClick = { onNavigateSearch("") },
                        focusScale = 1.04f,
                        shape = RoundedCornerShape(20.dp),
                        defaultBg = Color(0x26FFFFFF),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                        modifier = Modifier.width(220.dp)
                    ) { isFocused ->
                        val fg = if (isFocused) Color.White else Color(0xBBFFFFFF)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "搜索",
                                tint = fg,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "搜索片名 / 首字母",
                                color = fg,
                                fontSize = 13.sp,
                                fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }

                    TvActionButton(
                        text = "历史",
                        icon = Icons.Default.History,
                        compact = true,
                        onClick = onNavigateHistory
                    )

                    if (menuInTop) {
                        TvActionButton(
                            text = "设置",
                            icon = Icons.Default.Settings,
                            compact = true,
                            onClick = onNavigateSettings
                        )
                    }

                    if (selectedSortId != "my0") {
                        val activeSort = sortList.firstOrNull { it.id == selectedSortId }
                        if (!activeSort?.filters.isNullOrEmpty()) {
                            TvActionButton(
                                text = if (activeFilterSelections.isEmpty()) "筛选条件" else "已筛选(${activeFilterSelections.size})",
                                icon = Icons.Default.FilterList,
                                compact = true,
                                selected = showFilterPanel || activeFilterSelections.isNotEmpty(),
                                onClick = { showFilterPanel = !showFilterPanel }
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = clockText,
                        color = Color(0xF2FFFFFF),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // ====== 2. 云视听极光 / 腾讯视频大字横向频道导航栏 ======
        if (sortList.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(if (isMobile) 4.dp else 8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(sortList, key = { idx, s -> "${idx}_${s.id}" }) { _, sort ->
                    val hasFilters = !sort.filters.isNullOrEmpty() && sort.id != "my0"
                    val displayLabel = if (sort.id == "my0") "精选" else sort.name.orEmpty()
                    TvChannelTab(
                        text = displayLabel,
                        selected = sort.id == selectedSortId,
                        hasDropdownHint = hasFilters,
                        onClick = { selectCategory(sort) }
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // ====== 3. 精选内容流 / 频道分类海报墙 ======
        if (selectedSortId == "my0") {
            HomeDashboardContent(
                menuInTop = menuInTop,
                searchInTop = searchInTop,
                onNavigateSearch = { onNavigateSearch("") },
                homeRecMode = homeRecMode,
                homeGridStyle = homeGridStyle,
                deleteHistoryMode = deleteHistoryMode,
                loadingText = when {
                    isConfigLoading || isSortLoading -> loadingStatusText
                    loadingRecommendations && homeRecMode == 1 -> loadingStatusText
                    else -> null
                },
                configErrorMsg = subscriptions.startupError ?: siteError,
                needsSubscription = currentSourceKey.isEmpty(),
                onOpenSource = openSource,
                doubanVideos = doubanHotVideos,
                siteRecVideos = siteRecVideos,
                historyVideos = historyVideos,
                onSelectRecMode = { targetMode ->
                    deleteHistoryMode = false
                    homeRecMode = targetMode
                    Hawk.put(HawkConfig.HOME_REC, homeRecMode)
                },
                onToggleGridStyle = {
                    homeGridStyle = !homeGridStyle
                    Hawk.put(HawkConfig.HOME_REC_STYLE, homeGridStyle)
                },
                onRetryConfig = {
                    if (currentSourceKey.isEmpty()) subscriptions.load(subscriptions.address)
                    else loadHomeSourceCategories()
                },
                onPosterClick = ::handlePosterClick,
                onPosterLongClick = { vod ->
                    if (historyVideos.any { it === vod } && !vod.id.isNullOrEmpty()) {
                        deleteHistoryMode = !deleteHistoryMode
                    } else if (!vod.name.isNullOrEmpty()) {
                        onNavigateFastSearch(vod.name)
                    }
                },
                onNavigateLive = onNavigateLive,
                onNavigateHistory = onNavigateHistory,
                onNavigateCollect = onNavigateCollect,
                onNavigateDownloads = onNavigateDownloads,
                onNavigatePush = onNavigatePush,
                onNavigateDrive = onNavigateDrive,
                onNavigateApps = onNavigateApps,
                onNavigateSettings = onNavigateSettings
            )
        } else {
            val activeSort = sortList.firstOrNull { it.id == selectedSortId }
            CategoryGridContent(
                activeSort = activeSort,
                folderId = currentFolderSortId,
                showFilterPanel = showFilterPanel,
                activeFilterSelections = activeFilterSelections,
                videos = categoryVideos,
                isLoading = listRequest != null || isSortLoading,
                error = listError,
                onSelectFilter = { key, value ->
                    if (activeSort != null) {
                        if (value.isEmpty()) {
                            activeFilterSelections.remove(key)
                            activeSort.filterSelect.remove(key)
                        } else {
                            activeFilterSelections[key] = value
                            activeSort.filterSelect[key] = value
                        }
                        requestCategory(activeSort)
                    }
                },
                onLoadMore = ::loadNextCategoryPage,
                onPosterClick = ::handlePosterClick,
                onPosterLongClick = { vod ->
                    if (!vod.name.isNullOrEmpty()) onNavigateFastSearch(vod.name)
                }
            )
        }
    }

    // 数据源切换弹窗（支持实时关键字筛选站点）
    if (showSourcePicker) {
        SourcePickerDialog(
            currentKey = currentSourceKey,
            onSelect = { bean ->
                showSourcePicker = false
                if (bean.key == currentSourceKey) loadHomeSourceCategories() else subscriptions.selectSite(bean)
            },
            onEditSubscription = {
                showSourcePicker = false
                subscriptions.edit()
            },
            onDismiss = { showSourcePicker = false }
        )
    }
}

@Composable
private fun HomeDashboardContent(
    menuInTop: Boolean,
    searchInTop: Boolean,
    onNavigateSearch: () -> Unit,
    homeRecMode: Int,
    homeGridStyle: Boolean,
    deleteHistoryMode: Boolean,
    loadingText: String?,
    configErrorMsg: String?,
    needsSubscription: Boolean,
    onOpenSource: () -> Unit,
    doubanVideos: List<Movie.Video>,
    siteRecVideos: List<Movie.Video>,
    historyVideos: List<Movie.Video>,
    onSelectRecMode: (Int) -> Unit,
    onToggleGridStyle: () -> Unit,
    onRetryConfig: () -> Unit,
    onPosterClick: (Movie.Video) -> Unit,
    onPosterLongClick: (Movie.Video) -> Unit,
    onNavigateLive: () -> Unit,
    onNavigateHistory: () -> Unit,
    onNavigateCollect: () -> Unit,
    onNavigateDownloads: () -> Unit,
    onNavigatePush: () -> Unit,
    onNavigateDrive: () -> Unit,
    onNavigateApps: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    val isMobile = LocalIsMobile.current
    val historyOnly = homeRecMode == 2
    val displayList = when (homeRecMode) {
        0 -> doubanVideos
        2 -> historyVideos
        else -> siteRecVideos
    }
    val showStatus = homeRecMode == 1 && (loadingText != null || needsSubscription || configErrorMsg != null)
    // 主推荐只挑选已加载的条目，不补拉详情；无图时也保留可操作的推荐。
    val featured = if (historyOnly || showStatus) emptyList() else displayList.take(8)
        .filter { !it.name.isNullOrBlank() }
        .sortedBy { it.pic.isNullOrBlank() }
        .take(5)

    // 跨列内容与海报共用滚动容器，遥控器逐行下移时主视觉自然滚出屏幕。
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (isMobile) 3 else 5),
        horizontalArrangement = Arrangement.spacedBy(if (isMobile) 10.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (isMobile) 12.dp else 14.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        if (showStatus) {
            item(key = "subscription", span = { GridItemSpan(maxLineSpan) }) {
                HomeSubscriptionStatus(loadingText, configErrorMsg, needsSubscription, onOpenSource, onRetryConfig)
            }
        } else if (featured.isNotEmpty()) {
            item(key = "featured-$homeRecMode", span = { GridItemSpan(maxLineSpan) }) {
                HomeSpotlight(featured, homeRecMode == 0, onPosterClick, onPosterLongClick)
            }
        }
        if (!isMobile) item(key = "tools", span = { GridItemSpan(maxLineSpan) }) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp), contentPadding = PaddingValues(2.dp)) {
                if (!searchInTop) item { TvActionButton("全网搜索", onNavigateSearch, icon = Icons.Default.Search, compact = true) }
                item { TvActionButton("电视直播", onNavigateLive, icon = Icons.Default.LiveTv, compact = true) }
                item { TvActionButton("观看历史", onNavigateHistory, icon = Icons.Default.History, compact = true) }
                item { TvActionButton("我的收藏", onNavigateCollect, icon = Icons.Default.Favorite, compact = true) }
                item { TvActionButton("离线缓存", onNavigateDownloads, icon = Icons.Default.CloudDownload, compact = true) }
                item { TvActionButton("网盘媒体", onNavigateDrive, icon = Icons.Default.FolderShared, compact = true) }
                item { TvActionButton("远程投屏", onNavigatePush, icon = Icons.Default.Cast, compact = true) }
                item { TvActionButton("应用中心", onNavigateApps, icon = Icons.Default.Apps, compact = true) }
                if (!menuInTop) item { TvActionButton("系统设置", onNavigateSettings, icon = Icons.Default.Settings, compact = true) }
            }
        }
        if (!historyOnly && historyVideos.isNotEmpty()) {
            item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                ContinueWatching(historyVideos, deleteHistoryMode, onPosterClick, onPosterLongClick, onNavigateHistory)
            }
        }
        item(key = "modes", span = { GridItemSpan(maxLineSpan) }) {
            HomeModes(homeRecMode, homeGridStyle, deleteHistoryMode, onSelectRecMode, onToggleGridStyle)
        }
        if (showStatus) return@LazyVerticalGrid
        if (displayList.isEmpty()) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
                    Text(if (historyOnly) "暂无观看历史" else "暂无推荐影视内容", color = Color(0x99FFFFFF), fontSize = 15.sp)
                }
            }
        } else if (homeGridStyle) {
            itemsIndexed(displayList, key = ::homePosterKey, contentType = { _, _ -> "poster" }) { _, vod ->
                HomePoster(vod, historyOnly, deleteHistoryMode, onPosterClick, onPosterLongClick)
            }
        } else {
            item(key = "row-$homeRecMode", span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(displayList, key = ::homePosterKey) { _, vod ->
                        HomePoster(vod, historyOnly, deleteHistoryMode, onPosterClick, onPosterLongClick,
                            Modifier.width(if (isMobile) 132.dp else 160.dp))
                    }
                }
            }
        }
    }
}

private fun homePosterKey(index: Int, item: Movie.Video) = "${item.sourceKey}_${item.id}_${item.name}_$index"

/** 手机手动翻页；电视聚焦右侧片单即预览，确认直接打开，列表没有定时轮播。 */
@Composable
private fun HomeSpotlight(
    videos: List<Movie.Video>,
    hot: Boolean,
    open: (Movie.Video) -> Unit,
    longPress: (Movie.Video) -> Unit
) {
    if (LocalIsMobile.current) {
        val pager = rememberPagerState { videos.size }
        Box(Modifier.fillMaxWidth().heightIn(min = 162.dp, max = 260.dp).aspectRatio(1.9f)) {
            HorizontalPager(state = pager, pageSpacing = 10.dp, modifier = Modifier.fillMaxSize()) { page ->
                SpotlightCard(videos[page], hot, open, longPress, Modifier.fillMaxSize())
            }
            if (videos.size > 1) Row(
                Modifier.align(Alignment.BottomEnd).padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                repeat(videos.size) { index ->
                    val current = index == pager.currentPage
                    Box(Modifier.size(if (current) 16.dp else 5.dp, 5.dp)
                        .background(if (current) Color.White else Color(0x70FFFFFF), RoundedCornerShape(4.dp)))
                }
            }
        }
    } else {
        var selected by rememberSaveable { mutableIntStateOf(0) }
        val current = selected.coerceIn(videos.indices)
        val entries = remember(videos.size) { List(videos.size) { FocusRequester() } }
        Row(Modifier.fillMaxWidth().height(204.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SpotlightCard(videos[current], hot, open, longPress, Modifier.weight(1f).fillMaxHeight()
                .focusProperties { if (videos.size > 1) right = entries[current] })
            if (videos.size > 1) Column(
                Modifier.fillMaxWidth(0.27f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
            ) {
                videos.forEachIndexed { index, vod ->
                    TvFocusableSurface(
                        onClick = { open(vod) }, onLongClick = { longPress(vod) },
                        modifier = Modifier.fillMaxWidth().height(36.dp).focusRequester(entries[index])
                            .onFocusChanged { if (it.isFocused) selected = index },
                        selected = current == index, defaultBg = Color(0x10FFFFFF), focusScale = 1f
                    ) { focused ->
                        Row(Modifier.align(Alignment.CenterStart).padding(horizontal = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("0${index + 1}", color = if (focused) Color.White else Color(0x99FFFFFF), fontSize = 13.sp)
                            Text(vod.name.orEmpty(), color = Color.White, fontSize = 15.sp, maxLines = 1,
                                fontWeight = if (current == index) FontWeight.Bold else FontWeight.Medium,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpotlightCard(
    vod: Movie.Video,
    hot: Boolean,
    open: (Movie.Video) -> Unit,
    longPress: (Movie.Video) -> Unit,
    modifier: Modifier
) {
    val mobile = LocalIsMobile.current
    val search = vod.id.isNullOrBlank() || vod.id.startsWith("msearch:")
    val metadata = listOfNotNull(vod.year.takeIf { it > 0 }?.toString(), vod.type, vod.area, vod.note)
        .filter { it.isNotBlank() }.distinct().joinToString("  ·  ")
    val base = Color(0xFF172337)
    TvFocusableSurface(
        onClick = { open(vod) }, onLongClick = { longPress(vod) },
        modifier = modifier, shape = RoundedCornerShape(14.dp),
        focusScale = 1f, focusBorderWidth = 3.dp, defaultBg = base, focusedBg = base
    ) { focused ->
        // 不把竖海报横向拉伸：裁取偏上的主体，用渐隐遮住左边界，加载失败则露出底图。
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(base, Color(0xFF395478))))) {
            Icon(Icons.Default.Movie, contentDescription = null, tint = Color(0x30FFFFFF),
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = if (mobile) 20.dp else 68.dp)
                    .size(if (mobile) 94.dp else 136.dp))
            AsyncImage(
                model = TvBoxCoilLoader.wrapModel(vod.pic), contentDescription = null,
                contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.48f),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(if (mobile) 0.65f else 0.59f)
            )
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                (if (mobile) .36f else .42f) to base, .57f to base.copy(alpha = .68f), .84f to Color.Transparent
            )).background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xA3090E19))))
        }
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(if (mobile) 0.71f else 0.60f)
                .padding(start = if (mobile) 16.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(if (mobile) 6.dp else 9.dp)
        ) {
            Text(if (hot) "豆瓣热播" else "站点精选", color = Color(0xC7FFFFFF),
                fontSize = if (mobile) 12.sp else 14.sp, letterSpacing = 1.sp)
            Text(vod.name.orEmpty(), color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = if (mobile) 22.sp else 29.sp, lineHeight = if (mobile) 26.sp else 34.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (metadata.isNotEmpty()) Text(metadata, color = Color(0xDDFFFFFF),
                fontSize = if (mobile) 12.sp else 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(
                Modifier.background(if (focused) MaterialTheme.colorScheme.primary else Color.White, RoundedCornerShape(20.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val ink = if (focused) MaterialTheme.colorScheme.onPrimary else base
                Icon(if (search) Icons.Default.Search else Icons.Default.PlayArrow, null, Modifier.size(16.dp), tint = ink)
                Text(if (search) "搜索片名" else "查看详情", color = ink, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ContinueWatching(
    videos: List<Movie.Video>,
    deleting: Boolean,
    open: (Movie.Video) -> Unit,
    longPress: (Movie.Video) -> Unit,
    showAll: () -> Unit
) {
    val mobile = LocalIsMobile.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (deleting) "点击移除 · 返回结束" else "继续观看", color = Color.White,
                fontSize = if (mobile) 16.sp else 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TvFocusableSurface(onClick = showAll, defaultBg = Color.Transparent, focusBorderWidth = 0.dp,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)) {
                Text("全部历史  ›", color = Color(0xD9FFFFFF), fontSize = 13.sp)
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 2.dp)) {
            itemsIndexed(videos, key = ::homePosterKey) { _, vod ->
                TvFocusableSurface(
                    onClick = { open(vod) }, onLongClick = { longPress(vod) },
                    modifier = Modifier.width(if (mobile) 174.dp else 212.dp),
                    defaultBg = Color(0x19FFFFFF), focusScale = 1f
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(end = 10.dp)) {
                        Box(Modifier.size(46.dp, 62.dp).background(Color(0xFF24314A)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.PlayArrow, null, tint = Color.White)
                            AsyncImage(model = TvBoxCoilLoader.wrapModel(vod.pic), contentDescription = null,
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(vod.name.orEmpty(), color = Color.White, fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (deleting) "移除记录" else vod.note.orEmpty().ifBlank { "继续播放" },
                                color = Color(0xBCFFFFFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomePoster(
    vod: Movie.Video,
    history: Boolean,
    deleting: Boolean,
    open: (Movie.Video) -> Unit,
    longPress: (Movie.Video) -> Unit,
    modifier: Modifier = Modifier
) {
    MediaPosterCard(
        title = vod.name.orEmpty(), picUrl = vod.pic, note = vod.note,
        sourceBadge = if (history) vod.sourceKey?.let { ApiConfig.get().getSource(it)?.name } else null,
        deleteMode = history && deleting,
        onClick = { open(vod) }, onLongClick = { longPress(vod) }, modifier = modifier
    )
}

@Composable
private fun HomeModes(
    homeRecMode: Int,
    homeGridStyle: Boolean,
    deleteHistoryMode: Boolean,
    onSelectRecMode: (Int) -> Unit,
    onToggleGridStyle: () -> Unit
) {
    val isMobile = LocalIsMobile.current
    val recTitle = when (homeRecMode) {
        0 -> "豆瓣热播"
        2 -> if (deleteHistoryMode) "最近观看 · 点击卡片移除" else "最近观看"
        else -> "为你推荐"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!isMobile) {
            Text(recTitle, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            if (homeRecMode == 2 && !deleteHistoryMode) {
                Text("按菜单键或长按可删除", color = Color(0x99FFFFFF), fontSize = 12.sp)
            }
            Spacer(Modifier.weight(1f))
        }
        listOf(1 to "站点推荐", 0 to "豆瓣热播", 2 to "最近观看").forEach { (mode, label) ->
            TvFilterChip(
                text = if (isMobile && deleteHistoryMode && mode == 2 && homeRecMode == 2) "删除模式" else label,
                selected = homeRecMode == mode,
                modifier = if (isMobile) Modifier.weight(1f).height(38.dp) else Modifier,
                onClick = { onSelectRecMode(mode) }
            )
        }
        if (!isMobile) TvActionButton(
            text = if (homeGridStyle) "海报墙" else "单行流",
            icon = if (homeGridStyle) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList,
            compact = true, onClick = onToggleGridStyle
        )
    }
}

@Composable
private fun HomeSubscriptionStatus(
    loadingText: String?,
    configErrorMsg: String?,
    needsSubscription: Boolean,
    onOpenSource: () -> Unit,
    onRetryConfig: () -> Unit
) {
    val failed = configErrorMsg != null && loadingText == null
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
            .background(if (failed) Color(0x554A242D) else Color(0xCC1C2030), RoundedCornerShape(14.dp))
            .padding(16.dp)
    ) {
        if (loadingText != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(loadingText, color = Color.White, fontSize = 14.sp)
            }
        } else {
            Text(configErrorMsg ?: "添加点播订阅", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
            if (!failed) Text("输入订阅地址、选择本地配置，或用手机扫码推送。", color = Color(0xBFFFFFFF), fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(if (needsSubscription) "配置订阅" else "切换站点", icon = Icons.Default.Storage,
                    selected = true, onClick = onOpenSource)
                if (failed) TvActionButton("重试", icon = Icons.Default.Refresh, onClick = onRetryConfig)
            }
        }
    }
}

@Composable
private fun CategoryGridContent(
    activeSort: MovieSort.SortData?,
    folderId: String?,
    showFilterPanel: Boolean,
    activeFilterSelections: Map<String, String>,
    videos: List<Movie.Video>,
    isLoading: Boolean,
    error: String?,
    onSelectFilter: (key: String, value: String) -> Unit,
    onLoadMore: () -> Unit,
    onPosterClick: (Movie.Video) -> Unit,
    onPosterLongClick: (Movie.Video) -> Unit
) {
    val gridState = key(activeSort?.id, folderId, activeFilterSelections.toMap()) { rememberLazyGridState() }
    val shouldLoadMore by remember(gridState) {
        derivedStateOf {
            val total = gridState.layoutInfo.totalItemsCount
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 10
        }
    }
    LaunchedEffect(shouldLoadMore, videos.size, error) {
        if (shouldLoadMore && !isLoading && error == null) {
            onLoadMore()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 多维筛选折叠区
        if (showFilterPanel && !activeSort?.filters.isNullOrEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 190.dp)
                    .verticalScroll(rememberScrollState())
                    .background(Color(0xAA161924), RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                activeSort?.filters?.forEach { filter ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${filter.name}:",
                            color = Color(0xAAFFFFFF),
                            fontSize = 12.sp,
                            modifier = Modifier.width(64.dp)
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val entries = filter.values?.entries?.toList().orEmpty()
                            items(entries, key = { "${filter.key}_${it.value}" }) { (label, valCode) ->
                                val curSelected = activeFilterSelections[filter.key].orEmpty()
                                TvFilterChip(
                                    text = label,
                                    selected = curSelected == valCode,
                                    onClick = { onSelectFilter(filter.key, valCode) }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (error != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
            ) {
                Text(error, color = Color.White, fontSize = 14.sp)
                TvActionButton("重试", icon = Icons.Default.Refresh, compact = true, onClick = onLoadMore)
            }
            if (videos.isEmpty()) return@Column
        }
        if (videos.isEmpty() && isLoading) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        } else if (videos.isEmpty()) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text("当前分类暂无数据", color = Color(0x88FFFFFF), fontSize = 15.sp)
            }
        } else {
            val isMobile = LocalIsMobile.current
            val gridCols = if (isMobile) 3 else 5
            val hSpacing = if (isMobile) 10.dp else 16.dp
            val vSpacing = if (isMobile) 12.dp else 18.dp
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(gridCols),
                horizontalArrangement = Arrangement.spacedBy(hSpacing),
                verticalArrangement = Arrangement.spacedBy(vSpacing),
                contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(
                    videos,
                    key = { idx, item -> "${item.id}_$idx" },
                    contentType = { _, _ -> "poster" }
                ) { _, vod ->
                    MediaPosterCard(
                        title = vod.name ?: "",
                        picUrl = vod.pic,
                        note = vod.note,
                        onClick = { onPosterClick(vod) },
                        onLongClick = { onPosterLongClick(vod) }
                    )
                }
            }
            if (isLoading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun SourcePickerDialog(
    currentKey: String,
    onSelect: (SourceBean) -> Unit,
    onEditSubscription: () -> Unit,
    onDismiss: () -> Unit
) {
    var filterKeyword by remember { mutableStateOf("") }
    val allSources = remember(ApiConfig.get()) {
        ApiConfig.get().sourceBeanList?.filter { it.hide == 0 }.orEmpty()
    }
    val filtered = remember(allSources, filterKeyword) {
        if (filterKeyword.isBlank()) allSources
        else allSources.filter { it.name?.contains(filterKeyword.trim(), ignoreCase = true) == true }
    }

    TvAdaptiveDialog(
        title = "首页站点 · ${filtered.size}",
        width = 660.dp,
        onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton("更换订阅地址 / 本地文件", icon = Icons.Default.Storage, onClick = onEditSubscription,
                modifier = Modifier.fillMaxWidth())
            if (allSources.isEmpty()) {
                Text("请先加载点播订阅", color = Color.LightGray)
                return@TvAdaptiveDialog
            }
            OutlinedTextField(
                value = filterKeyword,
                onValueChange = { filterKeyword = it },
                singleLine = true,
                placeholder = { Text("输入站点名称快速检索...") },
                modifier = Modifier.fillMaxWidth()
            )
            if (filtered.isEmpty()) Text("没有匹配的站点", color = Color.LightGray)
            val isMobile = LocalIsMobile.current
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 2 else 3),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
            ) {
                items(filtered.size, key = { filtered[it].key }) { idx ->
                    val bean = filtered[idx]
                    TvFocusableSurface(
                        onClick = { onSelect(bean) },
                        selected = bean.key == currentKey,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = bean.name ?: bean.key,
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

private fun fetchDoubanHotList(): List<Movie.Video> {
    return try {
        val cal = Calendar.getInstance()
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DATE)
        val today = "$year$month$day"
        val cachedDay = Hawk.get("home_hot_day", "")
        val jsonStr = if (cachedDay == today && Hawk.get("home_hot", "").isNotEmpty()) {
            Hawk.get("home_hot", "")
        } else {
            val url = "https://movie.douban.com/j/new_search_subjects?sort=U&range=0,10&tags=&playable=1&start=0&year_range=$year,$year"
            val resp = OkGo.get<String>(url).headers("User-Agent", UA.random()).execute()
            val body = resp.body()?.string().orEmpty()
            if (body.isNotEmpty()) {
                Hawk.put("home_hot_day", today)
                Hawk.put("home_hot", body)
            }
            body
        }
        val result = ArrayList<Movie.Video>()
        val infoJson = Gson().fromJson(jsonStr, JsonObject::class.java)
        val arr = infoJson?.getAsJsonArray("data") ?: return emptyList()
        for (ele in arr) {
            val obj = ele.asJsonObject
            result.add(
                Movie.Video().apply {
                    name = obj.get("title")?.asString.orEmpty()
                    note = obj.get("rate")?.asString.orEmpty()
                    pic = obj.get("cover")?.asString.orEmpty() +
                        "@User-Agent=${UA.random()}@Referer=https://www.douban.com/"
                }
            )
        }
        result
    } catch (_: Throwable) {
        emptyList()
    }
}
