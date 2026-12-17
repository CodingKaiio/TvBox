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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.lzy.okgo.OkGo
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.R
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
import com.quick.tvbox.ui.compose.components.TvAuroraFeatureTile
import com.quick.tvbox.ui.compose.components.TvChannelTab
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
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
    var showSourceInHeader by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true)) }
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

    // 实时观察 Room 历史记录表，在 HOME_REC==2 时零延迟响应历史更新与删除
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
        if (homeRecMode == 2 && deleteHistoryMode && !vod.id.isNullOrEmpty()) {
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
                vertical = if (isMobile) 10.dp else 18.dp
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

        Spacer(modifier = Modifier.height(if (isMobile) 8.dp else 10.dp))

        // ====== 2. 云视听极光 / 腾讯视频大字横向频道导航栏 ======
        if (sortList.isNotEmpty()) {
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

        Spacer(modifier = Modifier.height(if (isMobile) 8.dp else 10.dp))

        // ====== 3. 主内容区（精选工作台 vs 频道分类海报墙） ======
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
                    if (homeRecMode == 2 && !vod.id.isNullOrEmpty()) {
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
    Column(modifier = Modifier.fillMaxSize()) {
        // 电视端展示极光风格「金刚区」功能磁贴栏（图标圆章 + 主副标题双层结构，与上方频道栏、下方海报墙层次分明）
        if (!isMobile) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (!searchInTop) item(key = "search") {
                    TvAuroraFeatureTile(
                        title = "全网搜索", subtitle = "片名 · 首字母", icon = Icons.Default.Search,
                        accentColor = Color(0xFF42A5F5), onClick = onNavigateSearch
                    )
                }
                item(key = "live") {
                    TvAuroraFeatureTile(
                        title = "电视直播",
                        subtitle = "央视卫视秒切",
                        icon = Icons.Default.LiveTv,
                        accentColor = Color(0xFFFF7043),
                        onClick = onNavigateLive
                    )
                }
                item(key = "history") {
                    TvAuroraFeatureTile(
                        title = "观看历史",
                        subtitle = "断点极速续播",
                        icon = Icons.Default.History,
                        accentColor = Color(0xFF29B6F6),
                        onClick = onNavigateHistory
                    )
                }
                item(key = "collect") {
                    TvAuroraFeatureTile(
                        title = "我的收藏",
                        subtitle = "追剧片单管理",
                        icon = Icons.Default.Favorite,
                        accentColor = Color(0xFFEC407A),
                        onClick = onNavigateCollect
                    )
                }
                item(key = "downloads") {
                    TvAuroraFeatureTile(
                        title = "离线缓存",
                        subtitle = "本地无网畅看",
                        icon = Icons.Default.CloudDownload,
                        accentColor = Color(0xFF26A69A),
                        onClick = onNavigateDownloads
                    )
                }
                item(key = "drive") {
                    TvAuroraFeatureTile(
                        title = "网盘媒体",
                        subtitle = "WebDAV · Alist",
                        icon = Icons.Default.FolderShared,
                        accentColor = Color(0xFFFFA726),
                        onClick = onNavigateDrive
                    )
                }
                item(key = "push") {
                    TvAuroraFeatureTile(
                        title = "远程投屏",
                        subtitle = "扫码推送直链",
                        icon = Icons.Default.Cast,
                        accentColor = Color(0xFFAB47BC),
                        onClick = onNavigatePush
                    )
                }
                item(key = "apps") {
                    TvAuroraFeatureTile(
                        title = "应用中心",
                        subtitle = "本机已装应用",
                        icon = Icons.Default.Apps,
                        accentColor = Color(0xFF7E57C2),
                        onClick = onNavigateApps
                    )
                }
                if (!menuInTop) {
                    item(key = "settings") {
                        TvAuroraFeatureTile(
                            title = "系统设置",
                            subtitle = "订阅与解码器",
                            icon = Icons.Default.Settings,
                            accentColor = Color(0xFF78909C),
                            onClick = onNavigateSettings
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        val recTitle = when (homeRecMode) {
            0 -> "豆瓣高分热播"
            2 -> if (deleteHistoryMode) "最近观看 · 删除模式（点击卡片移除）" else "最近观看"
            else -> "精选热播推荐"
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (!isMobile) Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(if (isMobile) 15.dp else 18.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
                )
                Text(
                    text = recTitle,
                    color = Color.White,
                    fontSize = if (isMobile) 16.sp else 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!isMobile && homeRecMode == 2 && !deleteHistoryMode) {
                    Text(
                        text = "按菜单键或长按可删除",
                        color = Color(0x80FFFFFF),
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(1 to "站点推荐", 0 to "豆瓣热播", 2 to "最近观看").forEach { (mode, label) ->
                    TvFilterChip(
                        text = if (mode == 2 && deleteHistoryMode && isMobile) "删除模式" else label,
                        selected = homeRecMode == mode,
                        modifier = if (isMobile) Modifier.weight(1f).height(38.dp) else Modifier,
                        onClick = { onSelectRecMode(mode) }
                    )
                }
                if (!isMobile) {
                    TvActionButton(
                        text = if (homeGridStyle) "海报墙" else "单行流",
                        icon = if (homeGridStyle) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList,
                        compact = true,
                        onClick = onToggleGridStyle
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(if (isMobile) 10.dp else 12.dp))

        if (homeRecMode == 1 && (loadingText != null || needsSubscription || configErrorMsg != null)) {
            val failed = configErrorMsg != null && loadingText == null
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
                    .background(if (failed) Color(0x554A242D) else Color(0xCC1C2030), RoundedCornerShape(14.dp))
                    .padding(if (isMobile) 16.dp else 14.dp)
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
            return
        }

        val displayList = when (homeRecMode) {
            0 -> doubanVideos
            2 -> historyVideos
            else -> siteRecVideos
        }

        if (displayList.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Text(
                    text = if (homeRecMode == 2) "暂无观看历史" else "暂无推荐影视内容",
                    color = Color(0x88FFFFFF),
                    fontSize = 15.sp
                )
            }
        } else if (homeGridStyle) {
            val gridCols = if (isMobile) 3 else 5
            val hSpacing = if (isMobile) 10.dp else 16.dp
            val vSpacing = if (isMobile) 12.dp else 18.dp
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridCols),
                horizontalArrangement = Arrangement.spacedBy(hSpacing),
                verticalArrangement = Arrangement.spacedBy(vSpacing),
                contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(
                    displayList,
                    key = { idx, item -> "${item.sourceKey}_${item.id}_${item.name}_$idx" },
                    contentType = { _, _ -> "poster" }
                ) { _, vod ->
                    MediaPosterCard(
                        title = vod.name ?: "",
                        picUrl = vod.pic,
                        note = vod.note,
                        sourceBadge = if (homeRecMode == 2) vod.sourceKey?.let { ApiConfig.get().getSource(it)?.name } else null,
                        deleteMode = homeRecMode == 2 && deleteHistoryMode,
                        onClick = { onPosterClick(vod) },
                        onLongClick = { onPosterLongClick(vod) }
                    )
                }
            }
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(
                    displayList,
                    key = { idx, item -> "${item.sourceKey}_${item.id}_${item.name}_$idx" },
                    contentType = { _, _ -> "poster" }
                ) { _, vod ->
                    MediaPosterCard(
                        title = vod.name ?: "",
                        picUrl = vod.pic,
                        note = vod.note,
                        sourceBadge = if (homeRecMode == 2) vod.sourceKey?.let { ApiConfig.get().getSource(it)?.name } else null,
                        deleteMode = homeRecMode == 2 && deleteHistoryMode,
                        onClick = { onPosterClick(vod) },
                        onLongClick = { onPosterLongClick(vod) },
                        modifier = Modifier.width(if (isMobile) 140.dp else 168.dp)
                    )
                }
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
