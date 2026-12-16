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
import androidx.compose.material.icons.filled.ViewList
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 首页全量 Compose 实现（整合原 HomeActivity + UserFragment + GridFragment）：
 * - 启动自动拉取并解密订阅配置 + Spider JAR、支持默认启动进直播、数据源弹窗切换（带搜索过滤）、实时时钟；
 * - 顶部/底部搜索与设置按钮位置动态跟随 HawkConfig、支持双击返回退出、推荐区支持豆瓣热播/站点推荐/观看历史（含长按删除模式）；
 * - 分类区支持横向无限分类栏、多维筛选折叠抽屉（SortFilter）、网格/行列表样式切换与触底自动加载下一页。
 */
@Composable
fun HomeScreen(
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

    var isConfigLoading by remember { mutableStateOf(false) }
    var isSortLoading by remember { mutableStateOf(false) }
    var loadingStatusText by remember { mutableStateOf("正在加载订阅源...") }
    var configErrorMsg by remember { mutableStateOf<String?>(null) }
    var currentSourceKey by rememberSaveable { mutableStateOf("") }
    var selectedSortId by rememberSaveable { mutableStateOf("my0") }
    var currentFolderSortId by remember { mutableStateOf<String?>(null) }
    val folderIdStack = remember { mutableStateListOf<String>() }
    var showSourcePicker by remember { mutableStateOf(false) }
    var showFilterPanel by remember { mutableStateOf(false) }

    var homeRecMode by remember { mutableIntStateOf(Hawk.get(HawkConfig.HOME_REC, 1)) }
    var homeGridStyle by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_REC_STYLE, true)) }
    var showSourceInHeader by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true)) }
    var searchInTop by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_SEARCH_POSITION, false)) }
    var menuInTop by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_MENU_POSITION, true)) }
    var deleteHistoryMode by remember { mutableStateOf(false) }

    var clockText by remember { mutableStateOf("") }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    var autoEnteredLiveOnce by rememberSaveable { mutableStateOf(false) }

    val sortList = remember { mutableStateListOf<MovieSort.SortData>() }
    val siteRecVideos = remember { mutableStateListOf<Movie.Video>() }
    val doubanHotVideos = remember { mutableStateListOf<Movie.Video>() }
    val categoryVideos = remember { mutableStateListOf<Movie.Video>() }
    var categoryPage by remember { mutableIntStateOf(1) }
    var categoryPageCount by remember { mutableIntStateOf(1) }
    var isCategoryLoading by remember { mutableStateOf(false) }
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
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        while (isActive) {
            clockText = sdf.format(Date())
            delay(1000L)
        }
    }

    fun buildQuerySort(baseSort: MovieSort.SortData, overrideId: String? = currentFolderSortId): MovieSort.SortData {
        if (overrideId.isNullOrEmpty()) return baseSort
        return MovieSort.SortData(overrideId, baseSort.name).apply {
            filters = baseSort.filters
            filterSelect = baseSort.filterSelect
            flag = baseSort.flag
        }
    }

    fun loadHomeSourceCategories(resetToHomeTab: Boolean = true) {
        val homeBean = ApiConfig.get().homeSourceBean
        if (homeBean == null || homeBean.key.isNullOrEmpty()) {
            isSortLoading = false
            sortList.clear()
            sortList.add(MovieSort.SortData("my0", context.getString(R.string.app_home)))
            selectedSortId = "my0"
            return
        }
        val switchingSite = currentSourceKey != homeBean.key
        currentSourceKey = homeBean.key
        if (resetToHomeTab || switchingSite) {
            selectedSortId = "my0"
            currentFolderSortId = null
            folderIdStack.clear()
            categoryVideos.clear()
            siteRecVideos.clear()
            sortList.clear()
            sortList.add(MovieSort.SortData("my0", context.getString(R.string.app_home)))
        }
        isSortLoading = true
        loadingStatusText = "正在解析站点分类..."
        sourceVm.getSort(homeBean.key)
    }

    fun ensureJarAndLoadCategories(useCache: Boolean = true, resetToHomeTab: Boolean = true) {
        val spiderUrl = ApiConfig.get().spider.orEmpty().trim()
        if (spiderUrl.isNotEmpty() && !ApiConfig.get().isMainJarLoaded) {
            isConfigLoading = true
            loadingStatusText = "正在加载爬虫引擎..."
            ApiConfig.get().loadJar(useCache, spiderUrl, object : ApiConfig.LoadConfigCallback {
                override fun success() {
                    isConfigLoading = false
                    loadHomeSourceCategories(resetToHomeTab = resetToHomeTab)
                }

                override fun retry() {
                    ensureJarAndLoadCategories(useCache = false, resetToHomeTab = resetToHomeTab)
                }

                override fun error(msg: String?) {
                    isConfigLoading = false
                    if (!msg.isNullOrBlank()) {
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                    // 即使主 jar 加载异常，仍继续拉取 CMS / JS 站点分类（与原版 HomeActivity 一致）
                    loadHomeSourceCategories(resetToHomeTab = resetToHomeTab)
                }
            })
        } else {
            loadHomeSourceCategories(resetToHomeTab = resetToHomeTab)
        }
    }

    fun reloadApiConfig(useCache: Boolean = false) {
        val defaultSource = runCatching { context.getString(R.string.app_source) }.getOrDefault("")
        val apiUrl = Hawk.get(HawkConfig.API_URL, defaultSource).orEmpty().trim()
        if (apiUrl.isBlank()) {
            sortList.clear()
            sortList.add(MovieSort.SortData("my0", context.getString(R.string.app_home)))
            configErrorMsg = "尚未配置订阅源地址，请前往「设置」填入或扫码推送接口地址"
            return
        }
        isConfigLoading = true
        loadingStatusText = "正在加载订阅源..."
        configErrorMsg = null
        ApiConfig.get().loadConfig(useCache, object : ApiConfig.LoadConfigCallback {
            override fun success() {
                configErrorMsg = null
                AppEventBus.post(AppEvent.WallpaperChanged())
                val spiderUrl = ApiConfig.get().spider.orEmpty().trim()
                val afterJarReady: () -> Unit = {
                    isConfigLoading = false
                    loadHomeSourceCategories(resetToHomeTab = true)
                    if (!autoEnteredLiveOnce && Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false)) {
                        autoEnteredLiveOnce = true
                        onNavigateLive()
                    }
                }
                if (spiderUrl.isNotEmpty()) {
                    loadingStatusText = "正在加载爬虫引擎..."
                    ApiConfig.get().loadJar(useCache, spiderUrl, object : ApiConfig.LoadConfigCallback {
                        override fun success() {
                            if (!useCache) {
                                Toast.makeText(context, context.getString(R.string.hm_ok), Toast.LENGTH_SHORT).show()
                            }
                            afterJarReady()
                        }

                        override fun retry() {
                            afterJarReady()
                        }

                        override fun error(msg: String?) {
                            if (!msg.isNullOrBlank()) {
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                            afterJarReady()
                        }
                    })
                } else {
                    afterJarReady()
                }
            }

            override fun retry() {
                reloadApiConfig(useCache = false)
            }

            override fun error(msg: String?) {
                isConfigLoading = false
                configErrorMsg = msg ?: "配置加载失败"
                if (sortList.isEmpty()) {
                    sortList.add(MovieSort.SortData("my0", context.getString(R.string.app_home)))
                }
            }
        }, activity)
    }

    // 首次进入或从设置/详情返回首页时：同步最新设置、校验 API_URL 与主站点变更、确保爬虫 JAR 与分类已加载
    LaunchedEffect(Unit) {
        homeRecMode = Hawk.get(HawkConfig.HOME_REC, 1)
        homeGridStyle = Hawk.get(HawkConfig.HOME_REC_STYLE, true)
        showSourceInHeader = Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true)
        searchInTop = Hawk.get(HawkConfig.HOME_SEARCH_POSITION, false)
        menuInTop = Hawk.get(HawkConfig.HOME_MENU_POSITION, true)

        val defaultSource = runCatching { context.getString(R.string.app_source) }.getOrDefault("")
        val configuredUrl = Hawk.get(HawkConfig.API_URL, defaultSource).orEmpty().trim()
        val loadedUrl = ApiConfig.get().loadedApiUrl.orEmpty().trim()
        val hb = ApiConfig.get().homeSourceBean

        when {
            ApiConfig.get().sourceBeanList.isNullOrEmpty() -> {
                reloadApiConfig(useCache = false)
            }
            configuredUrl.isNotEmpty() && loadedUrl.isNotEmpty() && configuredUrl != loadedUrl -> {
                reloadApiConfig(useCache = false)
            }
            hb != null && !hb.key.isNullOrEmpty() && hb.key != currentSourceKey -> {
                ensureJarAndLoadCategories(useCache = true, resetToHomeTab = true)
            }
            sortList.size <= 1 -> {
                ensureJarAndLoadCategories(useCache = true, resetToHomeTab = selectedSortId == "my0")
            }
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
            loadingStatusText = "正在加载站点推荐..."
            sourceVm.getSort(currentSourceKey)
        }
    }

    // 监听全局配置变更事件（如扫码推送新 API_URL、设置页修改源或首页样式）
    LaunchedEffect(Unit) {
        AppEventBus.events.collect { ev ->
            if (ev is AppEvent.Refresh) {
                when (ev.type) {
                    RefreshEvent.TYPE_API_URL_CHANGE -> {
                        val newUrl = (ev.obj as? String)?.trim().orEmpty()
                        if (newUrl.isNotEmpty()) {
                            Hawk.put(HawkConfig.API_URL, newUrl)
                            reloadApiConfig(useCache = false)
                        }
                    }
                    RefreshEvent.TYPE_REFRESH -> {
                        homeRecMode = Hawk.get(HawkConfig.HOME_REC, 1)
                        homeGridStyle = Hawk.get(HawkConfig.HOME_REC_STYLE, true)
                        showSourceInHeader = Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true)
                        searchInTop = Hawk.get(HawkConfig.HOME_SEARCH_POSITION, false)
                        menuInTop = Hawk.get(HawkConfig.HOME_MENU_POSITION, true)
                        val hb = ApiConfig.get().homeSourceBean
                        if (hb != null && !hb.key.isNullOrEmpty() && hb.key != currentSourceKey) {
                            ensureJarAndLoadCategories(useCache = true, resetToHomeTab = true)
                        }
                    }
                }
            }
        }
    }

    // 直接订阅 LiveData Observer，确保同一站点先返回分类、后返回推荐列表的两次推送都能即时刷新 UI
    DisposableEffect(sourceVm) {
        val sortObserver = Observer<AbsSortXml?> { data ->
            isSortLoading = false
            val activeKey = ApiConfig.get().homeSourceBean?.key?.takeIf { it.isNotEmpty() } ?: currentSourceKey
            val rawClasses = data?.classes?.sortList ?: ArrayList()
            val adjusted = DefaultConfig.adjustSort(activeKey, rawClasses, true)
            sortList.clear()
            sortList.addAll(adjusted)
            if (selectedSortId != "my0" && adjusted.none { it.id == selectedSortId }) {
                selectedSortId = "my0"
            }
            if (data?.videoList != null) {
                siteRecVideos.clear()
                data.videoList.forEach { v ->
                    if (v.sourceKey.isNullOrEmpty()) v.sourceKey = activeKey
                }
                siteRecVideos.addAll(data.videoList)
            }
        }
        val listObserver = Observer<AbsXml?> { res ->
            isCategoryLoading = false
            val movie = res?.movie ?: return@Observer
            if (categoryPage <= 1) {
                categoryVideos.clear()
            }
            val activeKey = ApiConfig.get().homeSourceBean?.key?.takeIf { it.isNotEmpty() } ?: currentSourceKey
            movie.videoList?.let { vList ->
                vList.forEach { v ->
                    if (v.sourceKey.isNullOrEmpty()) v.sourceKey = activeKey
                }
                categoryVideos.addAll(vList)
            }
            categoryPageCount = if (movie.pagecount > 0) {
                movie.pagecount
            } else {
                categoryPage + if ((movie.videoList?.size ?: 0) >= 15) 1 else 0
            }
        }
        sourceVm.sortResult.observeForever(sortObserver)
        sourceVm.listResult.observeForever(listObserver)
        onDispose {
            sourceVm.sortResult.removeObserver(sortObserver)
            sourceVm.listResult.removeObserver(listObserver)
        }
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
        if (sort.id != "my0") {
            categoryPage = 1
            categoryPageCount = 1
            categoryVideos.clear()
            isCategoryLoading = true
            sourceVm.getList(sort, 1)
        }
    }

    fun loadNextCategoryPage() {
        val currentSort = sortList.firstOrNull { it.id == selectedSortId } ?: return
        if (selectedSortId == "my0" || isCategoryLoading || categoryPage >= categoryPageCount) return
        val nextPage = categoryPage + 1
        categoryPage = nextPage
        isCategoryLoading = true
        sourceVm.getList(buildQuerySort(currentSort), nextPage)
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
            categoryPage = 1
            categoryPageCount = 1
            categoryVideos.clear()
            isCategoryLoading = true
            sourceVm.getList(buildQuerySort(activeSort, vod.id), 1)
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
                if (activeSort != null) {
                    categoryPage = 1
                    categoryPageCount = 1
                    categoryVideos.clear()
                    isCategoryLoading = true
                    sourceVm.getList(buildQuerySort(activeSort, targetFolderId), 1)
                }
            }
            selectedSortId != "my0" -> selectedSortId = "my0"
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
        val homeSourceName = remember(currentSourceKey, isConfigLoading) {
            ApiConfig.get().homeSourceBean?.name ?: "TVBox"
        }
        if (isMobile) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    text = "$homeSourceName ▾",
                    icon = Icons.Default.Storage,
                    selected = true,
                    compact = true,
                    onClick = { showSourcePicker = true }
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
                            text = if (isConfigLoading || isSortLoading) loadingStatusText else "搜索片名、演员...",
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
                        text = if (showSourceInHeader) "$homeSourceName ▾" else "切换站源 ▾",
                        icon = Icons.Default.Storage,
                        selected = true,
                        compact = true,
                        onClick = { showSourcePicker = true }
                    )

                    // 极光风格顶栏快捷搜索胶囊框
                    TvFocusableSurface(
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
                    if (isConfigLoading || isSortLoading) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(loadingStatusText, color = Color(0xBBFFFFFF), fontSize = 13.sp)
                    }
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
                homeRecMode = homeRecMode,
                homeGridStyle = homeGridStyle,
                deleteHistoryMode = deleteHistoryMode,
                configErrorMsg = configErrorMsg,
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
                onRetryConfig = { reloadApiConfig(useCache = false) },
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
                showFilterPanel = showFilterPanel,
                activeFilterSelections = activeFilterSelections,
                videos = categoryVideos,
                isLoading = isCategoryLoading,
                onSelectFilter = { key, value ->
                    if (activeSort != null) {
                        if (value.isEmpty()) {
                            activeFilterSelections.remove(key)
                            activeSort.filterSelect.remove(key)
                        } else {
                            activeFilterSelections[key] = value
                            activeSort.filterSelect[key] = value
                        }
                        categoryPage = 1
                        categoryPageCount = 1
                        categoryVideos.clear()
                        isCategoryLoading = true
                        sourceVm.getList(buildQuerySort(activeSort), 1)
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
                ApiConfig.get().setSourceBean(bean)
                ensureJarAndLoadCategories(useCache = true, resetToHomeTab = true)
            },
            onDismiss = { showSourcePicker = false }
        )
    }
}

@Composable
private fun HomeDashboardContent(
    menuInTop: Boolean,
    homeRecMode: Int,
    homeGridStyle: Boolean,
    deleteHistoryMode: Boolean,
    configErrorMsg: String?,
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

        if (!configErrorMsg.isNullOrEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0x55B71C1C), RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    text = configErrorMsg,
                    color = Color(0xFFFFCDD2),
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                TvActionButton(
                    text = "重试",
                    icon = Icons.Default.Refresh,
                    compact = true,
                    onClick = onRetryConfig
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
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
            Row(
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

            // 右侧一键直达分段胶囊（告别盲点轮换）：站点推荐 | 豆瓣热播 | 最近观看 (+ TV 端视图切换)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TvFilterChip(
                    text = "站点推荐",
                    selected = homeRecMode == 1,
                    onClick = { onSelectRecMode(1) }
                )
                TvFilterChip(
                    text = "豆瓣热播",
                    selected = homeRecMode == 0,
                    onClick = { onSelectRecMode(0) }
                )
                if (!isMobile) {
                    TvFilterChip(
                        text = "最近观看",
                        selected = homeRecMode == 2,
                        onClick = { onSelectRecMode(2) }
                    )
                    TvActionButton(
                        text = if (homeGridStyle) "海报墙" else "单行流",
                        icon = if (homeGridStyle) Icons.Default.GridView else Icons.Default.ViewList,
                        compact = true,
                        onClick = onToggleGridStyle
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(if (isMobile) 10.dp else 12.dp))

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
        } else if (homeGridStyle || isMobile) {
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
                        modifier = Modifier.width(168.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryGridContent(
    activeSort: MovieSort.SortData?,
    showFilterPanel: Boolean,
    activeFilterSelections: Map<String, String>,
    videos: List<Movie.Video>,
    isLoading: Boolean,
    onSelectFilter: (key: String, value: String) -> Unit,
    onLoadMore: () -> Unit,
    onPosterClick: (Movie.Video) -> Unit,
    onPosterLongClick: (Movie.Video) -> Unit
) {
    val gridState = rememberLazyGridState()
    val shouldLoadMore by remember {
        derivedStateOf {
            val total = gridState.layoutInfo.totalItemsCount
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 10
        }
    }
    LaunchedEffect(shouldLoadMore, videos.size) {
        if (shouldLoadMore && !isLoading) {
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
                modifier = Modifier.fillMaxSize()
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
        }
    }
}

@Composable
private fun SourcePickerDialog(
    currentKey: String,
    onSelect: (SourceBean) -> Unit,
    onDismiss: () -> Unit
) {
    var filterKeyword by remember { mutableStateOf("") }
    val allSources = remember {
        ApiConfig.get().sourceBeanList?.filter { it.hide == 0 }.orEmpty()
    }
    val filtered = remember(allSources, filterKeyword) {
        if (filterKeyword.isBlank()) allSources
        else allSources.filter { it.name?.contains(filterKeyword.trim(), ignoreCase = true) == true }
    }

    TvAdaptiveDialog(
        title = "切换首页数据源 (${filtered.size})",
        width = 660.dp,
        onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = filterKeyword,
                onValueChange = { filterKeyword = it },
                singleLine = true,
                placeholder = { Text("输入站点名称快速检索...") },
                modifier = Modifier.fillMaxWidth()
            )
            val isMobile = LocalIsMobile.current
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 2 else 3),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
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
