package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Observer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.lzy.okgo.OkGo
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.MainActivity
import com.quick.tvbox.R
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.AbsXml
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.bean.ParseBean
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.CacheManager
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.catvod.crawler.JsLoader
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import com.quick.tvbox.player.compose.ComposeVideoPlayer
import com.quick.tvbox.player.compose.FullscreenVodPlayerContainer
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.MD5
import com.quick.tvbox.viewmodel.SourceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 影视详情页（含无缝小窗预览 ↔ 全屏一体播放）：
 * - 当开启 SHOW_PREVIEW 时，右侧/左上小窗直接挂载共享 ExoPlayerEngine；点击小窗或「全屏播放」平滑展开为 FullscreenVodPlayerContainer，零黑屏、零重建缓冲，按返回键先退回详情小窗再退回上一页；
 * - 当关闭 SHOW_PREVIEW 时，点击选集跳转独立 VodPlayScreen；
 * - 完整支持：多播放源线路切换、20集分组（1-20、21-40...）、正序/倒序切换、Room 历史记录断点续播与自动保存、收藏夹切换、简介全文弹窗、快速搜片换源弹窗、局域网投屏推送弹窗。
 */
@Composable
fun DetailScreen(
    initialSourceKey: String,
    initialVodId: String,
    onNavigateVodPlay: () -> Unit,
    onNavigateFastSearch: (String) -> Unit,
    onNavigateDownloads: () -> Unit = {},
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isMobile = LocalIsMobile.current
    val sourceVm: SourceViewModel = viewModel()
    val scope = rememberCoroutineScope()
    val engine = remember { ExoPlayerEngine.getShared(context) }

    var activeSourceKey by rememberSaveable(initialSourceKey) {
        mutableStateOf(if (initialSourceKey == "_empty_") "" else initialSourceKey)
    }
    var activeVodId by rememberSaveable(initialVodId) {
        mutableStateOf(if (initialVodId == "_empty_") "" else initialVodId)
    }

    var vodInfo by remember { mutableStateOf<VodInfo?>(null) }
    var isLoadingDetail by remember { mutableStateOf(true) }
    var detailError by remember { mutableStateOf<String?>(null) }
    var detailRetryTick by remember { mutableIntStateOf(0) }
    var loadingElapsedSec by remember { mutableIntStateOf(0) }
    var hasDispatchedRequest by remember { mutableStateOf(false) }

    val hintTitle = remember { NavSessionStore.pendingVodTitle }

    val showPreview = remember { Hawk.get(HawkConfig.SHOW_PREVIEW, true) }
    var isFullscreen by rememberSaveable { mutableStateOf(false) }

    var selectedFlag by remember { mutableStateOf("") }
    var selectedEpisodeIndex by remember { mutableIntStateOf(0) }
    var selectedGroupIndex by remember { mutableIntStateOf(0) }
    var reverseOrder by remember { mutableStateOf(false) }

    var showParseSelector by remember { mutableStateOf(false) }
    var currentParseBean by remember { mutableStateOf<ParseBean?>(null) }
    var externalSubtitleUrl by remember { mutableStateOf("") }
    var currentSubtitleCacheKey by remember { mutableStateOf("") }
    var currentProgressKey by remember { mutableStateOf("") }
    var skipIntroSec by remember { mutableIntStateOf(0) }
    var skipOutroSec by remember { mutableIntStateOf(0) }

    var showDescDialog by remember { mutableStateOf(false) }
    var showQuickSwitchDialog by remember { mutableStateOf(false) }
    var showPushDialog by remember { mutableStateOf(false) }
    var showDownloadDialog by remember { mutableStateOf(false) }

    // 手机竖屏版进入全屏播放态时自动旋转为横屏沉浸式，退回详情态时恢复竖屏
    LaunchedEffect(activity, isFullscreen) {
        MainActivity.setLandscapeFullscreen(activity, isFullscreen)
    }
    DisposableEffect(activity) {
        onDispose {
            MainActivity.setLandscapeFullscreen(activity, false)
        }
    }

    // 实时观察本剧离线缓存任务数
    val vodDownloadsFlow = remember(activeSourceKey, activeVodId) {
        AppDataManager.get().downloadTaskDao.observeByVod(activeSourceKey, activeVodId)
    }
    val vodDownloadTasks by vodDownloadsFlow.collectAsState(initial = emptyList())

    // 实时收藏状态观察
    val isCollectedFlow = remember(activeSourceKey, activeVodId) {
        AppDataManager.get().vodCollectDao.observeIsCollected(activeSourceKey, activeVodId)
    }
    val isCollected by isCollectedFlow.collectAsState(initial = false)

    // 统一播放地址解析器
    val resolver = remember {
        PlayUrlResolver(
            hostActivityProvider = { activity },
            onStatus = { tip, isErr ->
                if (isErr) engine.setErrorStatus(tip)
                else engine.setResolvingStatus(tip)
            },
            onResolved = { media ->
                showParseSelector = media.showParseSelector
                currentParseBean = media.currentParse
                if (media.subtitleUrl.isNotEmpty()) {
                    externalSubtitleUrl = media.subtitleUrl
                }
                engine.setDanmaku(media.danmakuUrl)

                val savedPos = if (currentProgressKey.isNotEmpty()) {
                    (CacheManager.getCache(MD5.string2MD5(currentProgressKey)) as? Long) ?: 0L
                } else 0L
                val startPos = maxOf(savedPos, skipIntroSec * 1000L)

                // 检查是否配置了默认使用外部播放器
                val preferredPlayType = Hawk.get(HawkConfig.PLAY_TYPE, 2)
                if (preferredPlayType >= 10 && activity != null) {
                    PlayUrlResolver.launchExternalPlayer(
                        activity = activity,
                        playerType = preferredPlayType,
                        url = media.url,
                        title = engine.uiState.value.title,
                        subtitleUrl = externalSubtitleUrl,
                        headers = media.headers
                    )
                } else {
                    engine.playMedia(
                        url = media.url,
                        headers = media.headers,
                        startPositionMs = startPos
                    )
                }
            }
        )
    }

    // 绑定报错备用队列重试与播完自动连播下一集
    DisposableEffect(resolver) {
        engine.onErrorRetryCallback = { _, _ -> resolver.tryNextQueuedVideo() }
        onDispose {
            resolver.release()
            if (Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) != 1) {
                engine.stop()
            }
        }
    }

    fun persistVodRecord(info: VodInfo) {
        scope.launch(Dispatchers.IO) {
            try {
                RoomDataManger.insertVodRecord(activeSourceKey, info)
            } catch (_: Throwable) {
            }
        }
    }

    fun startEpisodePreviewOrPlay(info: VodInfo, flag: String, globalIdx: Int, resetProgress: Boolean = false) {
        val list = info.seriesMap?.get(flag).orEmpty()
        if (globalIdx !in list.indices) return
        val ep = list[globalIdx]
        selectedFlag = flag
        selectedEpisodeIndex = globalIdx
        selectedGroupIndex = globalIdx / 20

        info.playFlag = flag
        info.playGroupCount = 20
        info.playGroup = globalIdx / 20
        info.playIndex = globalIdx % 20
        info.playNote = ep.name ?: "第${globalIdx + 1}集"
        info.sourceKey = activeSourceKey
        persistVodRecord(info)

        if (!showPreview && !isFullscreen) {
            NavSessionStore.prepareVodPlay(activeSourceKey, info)
            onNavigateVodPlay()
            return
        }

        val pKey = "$activeSourceKey${info.id}$flag$globalIdx"
        val sKey = "$activeSourceKey-${info.id}-$flag-$globalIdx-${ep.name}-subt"
        currentProgressKey = pKey
        currentSubtitleCacheKey = sKey
        externalSubtitleUrl = ""
        if (resetProgress) {
            CacheManager.delete(MD5.string2MD5(pKey), 0L)
        }
        val title = "${info.name} : ${ep.name ?: "第${globalIdx + 1}集"}"
        engine.setTitle(title)
        engine.setResolvingStatus("正在解析 ${ep.name ?: ""}...", title)
        resolver.resolveVodEpisode(
            sourceKey = activeSourceKey,
            playFlag = flag,
            episodeUrl = ep.url.orEmpty(),
            progressKey = pKey,
            subtitleCacheKey = sKey
        )
    }

    fun playAdjacentEpisode(delta: Int) {
        val info = vodInfo ?: return
        val list = info.seriesMap?.get(selectedFlag).orEmpty()
        val nextIdx = selectedEpisodeIndex + delta
        if (nextIdx !in list.indices) {
            Toast.makeText(
                context,
                if (delta > 0) "已经是最后一集了" else "已经是第一集了",
                Toast.LENGTH_SHORT
            ).show()
            if (delta > 0 && isFullscreen) {
                isFullscreen = false
            }
            return
        }
        startEpisodePreviewOrPlay(info, selectedFlag, nextIdx)
    }

    LaunchedEffect(vodInfo, selectedFlag, selectedEpisodeIndex) {
        engine.onCompletionCallback = {
            playAdjacentEpisode(if (reverseOrder) -1 else 1)
        }
    }

    // 定期保存当前选集的毫秒播放进度至 CacheManager 与 Room
    LaunchedEffect(currentProgressKey) {
        if (currentProgressKey.isEmpty()) return@LaunchedEffect
        while (isActive) {
            delay(3000L)
            val pos = engine.getCurrentPosition()
            val dur = engine.getDuration()
            if (pos > 2000L && dur > 5000L) {
                CacheManager.save(MD5.string2MD5(currentProgressKey), pos)
            }
        }
    }

    // 请求详情数据 + 14 秒 UI 级兜底看门狗（彻底杜绝任何爬虫死锁导致永久卡在 Loading）
    LaunchedEffect(activeSourceKey, activeVodId, detailRetryTick) {
        isLoadingDetail = true
        detailError = null
        vodInfo = null
        loadingElapsedSec = 0
        if (activeSourceKey.isEmpty() || activeVodId.isEmpty()) {
            // 若从 NavSessionStore 直接注入了 VodInfo（例如无源直推）
            val cached = NavSessionStore.activeVodInfo
            if (cached != null) {
                vodInfo = cached
                isLoadingDetail = false
            } else {
                detailError = "无效的影视参数"
                isLoadingDetail = false
            }
        } else {
            hasDispatchedRequest = true
            sourceVm.getDetail(activeSourceKey, activeVodId)
            while (isActive && isLoadingDetail) {
                delay(1000L)
                loadingElapsedSec++
                if (loadingElapsedSec >= 14 && isLoadingDetail) {
                    isLoadingDetail = false
                    detailError = "获取影视详情超时（该站点响应过慢或连接被重置）"
                    break
                }
            }
        }
    }

    // 直接订阅 LiveData Observer，准确捕获失败 null 推送与 vod_id 改写/缺省响应
    DisposableEffect(sourceVm) {
        val observer = Observer<AbsXml?> { xml ->
            if (!hasDispatchedRequest) return@Observer
            if (xml == null) {
                if (vodInfo == null) {
                    isLoadingDetail = false
                    detailError = "获取影视详情失败（站点连接超时或被重置）"
                }
                return@Observer
            }
            if (!xml.msg.isNullOrBlank() && xml.msg != "数据列表" && xml.movie?.videoList.isNullOrEmpty()) {
                isLoadingDetail = false
                detailError = xml.msg
                return@Observer
            }
            val video: Movie.Video? = xml.movie?.videoList?.firstOrNull()
            if (video == null) {
                if (vodInfo == null) {
                    isLoadingDetail = false
                    detailError = "该站点未返回影视详情数据"
                }
                return@Observer
            }

            // 对齐原版 DetailActivity：部分爬虫在 detailContent 中不回填或改写 vod_id，以及 push_agent 会重定向 sourceKey
            video.id = activeVodId
            if (video.name.isNullOrBlank()) {
                video.name = hintTitle.ifBlank { "未知影视" }
            }
            val resolvedSourceKey = video.sourceKey?.takeIf { it.isNotEmpty() } ?: activeSourceKey
            if (resolvedSourceKey != activeSourceKey) {
                activeSourceKey = resolvedSourceKey
            }
            val targetVodId = activeVodId

            scope.launch {
                val built = withContext(Dispatchers.IO) {
                    val saved = RoomDataManger.getVodInfo(resolvedSourceKey, targetVodId)
                    val info = VodInfo()
                    info.setVideo(video)
                    info.sourceKey = resolvedSourceKey
                    if (saved != null) {
                        if (!saved.playFlag.isNullOrEmpty() && info.seriesMap?.containsKey(saved.playFlag) == true) {
                            info.playFlag = saved.playFlag
                            val savedGlobal = saved.getplayIndex()
                            val size = info.seriesMap[saved.playFlag]?.size ?: 0
                            if (savedGlobal in 0 until size) {
                                info.playGroupCount = 20
                                info.playGroup = savedGlobal / 20
                                info.playIndex = savedGlobal % 20
                            }
                        }
                        info.playerCfg = saved.playerCfg
                        info.reverseSort = saved.reverseSort
                    }
                    if (info.playFlag.isNullOrEmpty()) {
                        info.playFlag = info.seriesFlags?.firstOrNull()?.name.orEmpty()
                    }
                    if (info.playGroupCount <= 0) info.playGroupCount = 20
                    info
                }

                try {
                    if (!built.playerCfg.isNullOrEmpty()) {
                        val cfg = JSONObject(built.playerCfg)
                        skipIntroSec = cfg.optInt("st", 0)
                        skipOutroSec = cfg.optInt("et", 0)
                    }
                } catch (_: Throwable) {
                }

                vodInfo = built
                reverseOrder = built.reverseSort
                selectedFlag = built.playFlag.orEmpty()
                val initIdx = built.getplayIndex().coerceAtLeast(0)
                selectedEpisodeIndex = initIdx
                selectedGroupIndex = initIdx / 20
                detailError = null
                isLoadingDetail = false

                if (showPreview && !built.isSeriesEmpty) {
                    startEpisodePreviewOrPlay(built, selectedFlag, initIdx)
                }
            }
        }
        sourceVm.detailResult.observeForever(observer)
        onDispose {
            sourceVm.detailResult.removeObserver(observer)
        }
    }

    BackHandler {
        if (isFullscreen) {
            isFullscreen = false
        } else {
            onBack()
        }
    }

    // 全屏态：直接原地展开共享 ExoPlayerEngine，零黑屏无缝过渡
    if (isFullscreen) {
        FullscreenVodPlayerContainer(
            engine = engine,
            vodInfo = vodInfo,
            showParseSelector = showParseSelector,
            currentParse = currentParseBean,
            externalSubtitlePath = externalSubtitleUrl,
            subtitleCacheKey = currentSubtitleCacheKey,
            skipIntroSec = skipIntroSec,
            skipOutroSec = skipOutroSec,
            isEmbeddedInDetail = true,
            onSelectEpisode = { flag, idx ->
                vodInfo?.let { startEpisodePreviewOrPlay(it, flag, idx) }
            },
            onPlayNext = { playAdjacentEpisode(if (reverseOrder) -1 else 1) },
            onPlayPrev = { playAdjacentEpisode(if (reverseOrder) 1 else -1) },
            onReplay = {
                vodInfo?.let { startEpisodePreviewOrPlay(it, selectedFlag, selectedEpisodeIndex, resetProgress = true) }
            },
            onSwitchParse = { pb -> resolver.switchParseBean(pb) },
            onExternalSubtitleSelected = { path -> externalSubtitleUrl = path },
            onUpdateSkipConfig = { intro, outro ->
                skipIntroSec = intro
                skipOutroSec = outro
                vodInfo?.let { info ->
                    val cfg = try { JSONObject(info.playerCfg) } catch (_: Throwable) { JSONObject() }
                    cfg.put("st", intro)
                    cfg.put("et", outro)
                    info.playerCfg = cfg.toString()
                    persistVodRecord(info)
                }
            },
            onExitFullscreen = { isFullscreen = false }
        )
        return
    }

    // 详情态布局（手机竖屏采用腾讯视频式上播放器下选集布局，电视端采用云视听极光式左小窗右信息+自适应8列选集墙）
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (isMobile) 0.dp else 28.dp,
                vertical = if (isMobile) 0.dp else 18.dp
            )
    ) {
        val loadingSiteName = remember(activeSourceKey) {
            ApiConfig.get().getSource(activeSourceKey)?.name ?: activeSourceKey
        }
        val switchKeyword = vodInfo?.name?.takeIf { it.isNotBlank() } ?: hintTitle

        if (isLoadingDetail) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.align(Alignment.Center)
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                val titleDesc = if (hintTitle.isNotBlank()) "《$hintTitle》" else "影视"
                val siteDesc = if (loadingSiteName.isNotBlank()) " [$loadingSiteName] " else " "
                Text(
                    text = if (loadingElapsedSec > 0) {
                        "正在从${siteDesc}获取${titleDesc}详情... (${loadingElapsedSec}s)"
                    } else {
                        "正在从${siteDesc}获取${titleDesc}详情..."
                    },
                    color = Color(0xDDFFFFFF),
                    fontSize = 15.sp
                )
                if (loadingElapsedSec >= 3) {
                    Text(
                        text = "当前站点响应较慢，可随时重试或直接换其他站源播放",
                        color = Color(0x99FFFFFF),
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvActionButton(
                            text = "立即重试",
                            icon = Icons.Default.Refresh,
                            compact = true,
                            onClick = { detailRetryTick++ }
                        )
                        if (switchKeyword.isNotBlank()) {
                            TvActionButton(
                                text = "快速换源",
                                icon = Icons.Default.SwapHoriz,
                                selected = true,
                                compact = true,
                                onClick = { showQuickSwitchDialog = true }
                            )
                        }
                        TvActionButton(
                            text = "返回",
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            compact = true,
                            onClick = onBack
                        )
                    }
                }
            }
        } else if (vodInfo == null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Text(
                    text = detailError ?: "未找到影视详情数据",
                    color = Color(0xFFFF8A80),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (loadingSiteName.isNotBlank() || hintTitle.isNotBlank()) {
                    Text(
                        text = listOfNotNull(
                            loadingSiteName.takeIf { it.isNotBlank() }?.let { "站源：$it" },
                            hintTitle.takeIf { it.isNotBlank() }?.let { "片名：$it" }
                        ).joinToString("  ·  "),
                        color = Color(0xAAFFFFFF),
                        fontSize = 13.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        text = "重试加载",
                        icon = Icons.Default.Refresh,
                        selected = true,
                        onClick = { detailRetryTick++ }
                    )
                    if (switchKeyword.isNotBlank()) {
                        TvActionButton(
                            text = "快速换源",
                            icon = Icons.Default.SwapHoriz,
                            onClick = { showQuickSwitchDialog = true }
                        )
                        TvActionButton(
                            text = "全网聚搜",
                            onClick = { onNavigateFastSearch(switchKeyword) }
                        )
                    }
                    TvActionButton(
                        text = "返回",
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        onClick = onBack
                    )
                }
            }
        } else {
            val info = vodInfo!!
            val sourceName = remember(activeSourceKey) {
                ApiConfig.get().getSource(activeSourceKey)?.name ?: activeSourceKey
            }
            val flags = remember(info) { info.seriesFlags?.map { it.name }.orEmpty() }
            val episodes = remember(info, selectedFlag) {
                info.seriesMap?.get(selectedFlag).orEmpty()
            }
            val groupSize = 20
            val groupCount = ((episodes.size + groupSize - 1) / groupSize).coerceAtLeast(1)
            val downloadBtnLabel = if (vodDownloadTasks.isEmpty()) "离线缓存" else "离线缓存(${vodDownloadTasks.size})"

            val startIdx = selectedGroupIndex * groupSize
            val endIdx = minOf(startIdx + groupSize, episodes.size)
            val baseSlice = if (startIdx < endIdx) {
                (startIdx until endIdx).toList()
            } else emptyList()
            val orderedIndices = if (reverseOrder) baseSlice.reversed() else baseSlice
            val isLongEpisodeLabel = remember(episodes) {
                episodes.take(12).any { (it.name?.trim()?.length ?: 0) > 7 }
            }
            val metaTags = remember(info) {
                buildList {
                    if (info.year > 0) add(info.year.toString())
                    if (!info.area.isNullOrBlank()) add(info.area.trim())
                    if (!info.type.isNullOrBlank()) add(info.type.trim())
                    if (!info.lang.isNullOrBlank()) add(info.lang.trim())
                }
            }

            if (isMobile) {
                // ====== 手机竖屏版（参考腾讯视频 App 播放详情页） ======
                Column(modifier = Modifier.fillMaxSize()) {
                    if (showPreview) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .background(Color.Black)
                        ) {
                            ComposeVideoPlayer(
                                engine = engine,
                                enableTouchGestures = false,
                                externalSubtitlePath = externalSubtitleUrl,
                                subtitleCacheKey = currentSubtitleCacheKey,
                                onSingleTap = { isFullscreen = true },
                                modifier = Modifier.fillMaxSize()
                            )
                            TvActionButton(
                                text = "返回",
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                compact = true,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(10.dp),
                                onClick = onBack
                            )
                            TvActionButton(
                                text = "横屏全屏",
                                icon = Icons.Default.Fullscreen,
                                selected = true,
                                compact = true,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(10.dp),
                                onClick = { isFullscreen = true }
                            )
                        }
                    } else {
                        val posterPlaceholder = remember { ColorPainter(Color(0xFF1B1F2E)) }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            TvActionButton(
                                text = "返回",
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                compact = true,
                                onClick = onBack
                            )
                            AsyncImage(
                                model = TvBoxCoilLoader.wrapModel(info.pic),
                                contentDescription = info.name,
                                contentScale = ContentScale.Crop,
                                placeholder = posterPlaceholder,
                                error = posterPlaceholder,
                                modifier = Modifier
                                    .width(78.dp)
                                    .aspectRatio(0.72f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(10.dp))
                            )
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = info.name ?: "",
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (sourceName.isNotEmpty()) {
                                    Text(
                                        text = "站源：$sourceName",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        if (showPreview) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = info.name ?: "",
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (sourceName.isNotEmpty()) {
                                    Text(
                                        text = sourceName,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .background(Color(0x22FFFFFF), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        if (!info.note.isNullOrBlank() || metaTags.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (!info.note.isNullOrBlank()) {
                                    item {
                                        Text(
                                            text = info.note.trim(),
                                            color = Color(0xFFFFCA28),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .background(Color(0x26FFCA28), RoundedCornerShape(5.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                items(metaTags) { tag ->
                                    Text(
                                        text = tag,
                                        color = Color(0xCCFFFFFF),
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .background(Color(0x1FFFFFFF), RoundedCornerShape(5.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        if (!info.des.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(5.dp))
                            TvFocusableSurface(
                                onClick = { showDescDialog = true },
                                defaultBg = Color.Transparent,
                                focusedBg = Color(0x22FFFFFF),
                                focusBorderWidth = 0.dp,
                                contentPadding = PaddingValues(vertical = 2.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "简介：${info.des.trim()}  详情 ▸",
                                    color = Color(0x99FFFFFF),
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // 手机快捷操作栏（高频优先）
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                TvActionButton(
                                    text = if (showPreview) "全屏播放" else "立即播放",
                                    icon = if (showPreview) Icons.Default.Fullscreen else Icons.Default.PlayArrow,
                                    isPrimaryHero = true,
                                    compact = true,
                                    onClick = {
                                        if (showPreview) isFullscreen = true
                                        else startEpisodePreviewOrPlay(info, selectedFlag, selectedEpisodeIndex)
                                    }
                                )
                            }
                            item {
                                TvActionButton(
                                    text = if (isCollected) "已收藏" else "收藏",
                                    icon = if (isCollected) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    selected = isCollected,
                                    compact = true,
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            if (isCollected) RoomDataManger.deleteVodCollect(activeSourceKey, info)
                                            else RoomDataManger.insertVodCollect(activeSourceKey, info)
                                        }
                                    }
                                )
                            }
                            item {
                                TvActionButton(
                                    text = downloadBtnLabel,
                                    icon = Icons.Default.Download,
                                    selected = vodDownloadTasks.isNotEmpty(),
                                    compact = true,
                                    onClick = { showDownloadDialog = true }
                                )
                            }
                            item {
                                TvActionButton(
                                    text = "换源",
                                    icon = Icons.Default.SwapHoriz,
                                    compact = true,
                                    onClick = { showQuickSwitchDialog = true }
                                )
                            }
                            item {
                                TvActionButton(
                                    text = "投屏",
                                    icon = Icons.Default.Cast,
                                    compact = true,
                                    onClick = { showPushDialog = true }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("选集", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text("共 ${episodes.size} 集", color = Color(0x88FFFFFF), fontSize = 12.sp)
                            }
                            TvActionButton(
                                text = if (reverseOrder) "倒序" else "正序",
                                icon = Icons.AutoMirrored.Filled.Sort,
                                compact = true,
                                onClick = {
                                    reverseOrder = !reverseOrder
                                    info.reverseSort = reverseOrder
                                    persistVodRecord(info)
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (flags.isNotEmpty()) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(flags, key = { it }) { flag ->
                                    TvFilterChip(
                                        text = flag,
                                        selected = flag == selectedFlag,
                                        onClick = {
                                            selectedFlag = flag
                                            selectedGroupIndex = 0
                                        }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        if (groupCount > 1) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(groupCount) { g ->
                                    val start = g * groupSize + 1
                                    val end = minOf((g + 1) * groupSize, episodes.size)
                                    TvFilterChip(
                                        text = "$start-$end",
                                        selected = g == selectedGroupIndex,
                                        onClick = { selectedGroupIndex = g }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        val mobileEpCols = if (isLongEpisodeLabel) 2 else 4
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(mobileEpCols),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            itemsIndexed(orderedIndices, key = { _, gIdx -> "${selectedFlag}_$gIdx" }) { _, globalIdx ->
                                val ep = episodes[globalIdx]
                                val isPlayingEp = selectedFlag == info.playFlag && globalIdx == selectedEpisodeIndex
                                AuroraEpisodeCell(
                                    label = ep.name ?: "第${globalIdx + 1}集",
                                    isPlaying = isPlayingEp,
                                    isCompactCenter = !isLongEpisodeLabel,
                                    onClick = {
                                        if (showPreview && isPlayingEp) {
                                            isFullscreen = true
                                        } else {
                                            startEpisodePreviewOrPlay(info, selectedFlag, globalIdx)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            } else {
                // ====== 电视横屏版（参考云视听极光 Aurora TV 详情页布局） ======
                Column(modifier = Modifier.fillMaxSize()) {
                    // 上半区：左侧 16:9 实时预览小窗（或高清海报） + 右侧结构化影视档案与主次操作栏
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(246.dp)
                    ) {
                        if (showPreview) {
                            TvFocusableSurface(
                                onClick = { isFullscreen = true },
                                focusScale = 1.025f,
                                focusBorderWidth = 2.5.dp,
                                shape = RoundedCornerShape(14.dp),
                                defaultBg = Color.Black,
                                focusedBg = Color.Black,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .aspectRatio(16f / 9f)
                            ) { isFocused ->
                                Box(modifier = Modifier.fillMaxSize()) {
                                    ComposeVideoPlayer(
                                        engine = engine,
                                        enableTouchGestures = false,
                                        externalSubtitlePath = externalSubtitleUrl,
                                        subtitleCacheKey = currentSubtitleCacheKey,
                                        onSingleTap = { isFullscreen = true },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(Color.Transparent, Color(0xD9000000))
                                                )
                                            )
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = "正在预览 · ${episodes.getOrNull(selectedEpisodeIndex)?.name ?: ""}",
                                                color = Color(0xDDFFFFFF),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Box(
                                                modifier = Modifier
                                                    .background(
                                                        if (isFocused) MaterialTheme.colorScheme.primary else Color(0x40FFFFFF),
                                                        RoundedCornerShape(12.dp)
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                                            ) {
                                                Text(
                                                    text = "按【确定】全屏",
                                                    color = Color.White,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val posterPlaceholder = remember { ColorPainter(Color(0xFF1B1F2E)) }
                            AsyncImage(
                                model = TvBoxCoilLoader.wrapModel(info.pic),
                                contentDescription = info.name,
                                contentScale = ContentScale.Crop,
                                placeholder = posterPlaceholder,
                                error = posterPlaceholder,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .aspectRatio(0.715f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(14.dp))
                            )
                        }

                        // 右侧：片名与站源 -> 极光标签胶囊 -> 演职员与可点击简介框 -> 主次分明按钮组
                        Column(
                            verticalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = info.name ?: "",
                                        color = Color.White,
                                        fontSize = 25.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (sourceName.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = "站源 · $sourceName",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .background(
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.32f),
                                                    RoundedCornerShape(14.dp)
                                                )
                                                .border(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                                    RoundedCornerShape(14.dp)
                                                )
                                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                if (!info.note.isNullOrBlank() || metaTags.isNotEmpty()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (!info.note.isNullOrBlank()) {
                                            Text(
                                                text = info.note.trim(),
                                                color = Color(0xFFFFCA28),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                modifier = Modifier
                                                    .background(Color(0x26FFCA28), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                        metaTags.forEach { tag ->
                                            Text(
                                                text = tag,
                                                color = Color(0xDDFFFFFF),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                modifier = Modifier
                                                    .background(Color(0x1FFFFFFF), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }

                                val creditsText = buildList {
                                    if (!info.director.isNullOrBlank()) add("导演：${info.director.trim()}")
                                    if (!info.actor.isNullOrBlank()) add("主演：${info.actor.trim()}")
                                }.joinToString("    ")
                                if (creditsText.isNotEmpty()) {
                                    Text(
                                        text = creditsText,
                                        color = Color(0xBFFFFFFF),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val cleanDes = info.des?.trim().orEmpty().ifEmpty { "暂无剧情简介" }
                                TvFocusableSurface(
                                    onClick = { showDescDialog = true },
                                    focusScale = 1.015f,
                                    shape = RoundedCornerShape(8.dp),
                                    defaultBg = Color(0x14FFFFFF),
                                    focusedBg = Color(0x2EFFFFFF),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) { isFocused ->
                                    Text(
                                        text = "简介：$cleanDes  [全文详情 ▸]",
                                        color = if (isFocused) Color.White else Color(0x9EFFFFFF),
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // 极光 TV 主次分明操作按钮栏
                            LazyRow(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item {
                                    TvActionButton(
                                        text = if (showPreview) "全屏播放" else "立即播放",
                                        icon = if (showPreview) Icons.Default.Fullscreen else Icons.Default.PlayArrow,
                                        isPrimaryHero = true,
                                        onClick = {
                                            if (showPreview) {
                                                isFullscreen = true
                                            } else {
                                                startEpisodePreviewOrPlay(info, selectedFlag, selectedEpisodeIndex)
                                            }
                                        }
                                    )
                                }
                                item {
                                    TvActionButton(
                                        text = if (isCollected) "已收藏" else "收藏追剧",
                                        icon = if (isCollected) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        selected = isCollected,
                                        onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                if (isCollected) {
                                                    RoomDataManger.deleteVodCollect(activeSourceKey, info)
                                                } else {
                                                    RoomDataManger.insertVodCollect(activeSourceKey, info)
                                                }
                                            }
                                        }
                                    )
                                }
                                item {
                                    TvActionButton(
                                        text = "快速换源",
                                        icon = Icons.Default.SwapHoriz,
                                        onClick = { showQuickSwitchDialog = true }
                                    )
                                }
                                item {
                                    TvActionButton(
                                        text = "全网快搜",
                                        icon = Icons.Default.Search,
                                        onClick = { onNavigateFastSearch(info.name.orEmpty()) }
                                    )
                                }
                                item {
                                    TvActionButton(
                                        text = downloadBtnLabel,
                                        icon = Icons.Default.Download,
                                        selected = vodDownloadTasks.isNotEmpty(),
                                        onClick = { showDownloadDialog = true }
                                    )
                                }
                                item {
                                    TvActionButton(
                                        text = "局域网投屏",
                                        icon = Icons.Default.Cast,
                                        onClick = { showPushDialog = true }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // 下半区顶栏：选集标题 + 播放源线路标签同排呈现 + 右侧正倒序切换
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(17.dp)
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
                            )
                            Text(
                                text = "选集",
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "共 ${episodes.size} 集",
                                color = Color(0x8CFFFFFF),
                                fontSize = 12.sp
                            )
                            if (flags.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(4.dp))
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(flags, key = { it }) { flag ->
                                        TvFilterChip(
                                            text = flag,
                                            selected = flag == selectedFlag,
                                            onClick = {
                                                selectedFlag = flag
                                                selectedGroupIndex = 0
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))
                        TvActionButton(
                            text = if (reverseOrder) "倒序排列" else "正序排列",
                            icon = Icons.AutoMirrored.Filled.Sort,
                            compact = true,
                            onClick = {
                                reverseOrder = !reverseOrder
                                info.reverseSort = reverseOrder
                                persistVodRecord(info)
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // 选集区间分组（1-20, 21-40...）
                    if (groupCount > 1) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(groupCount) { g ->
                                val start = g * groupSize + 1
                                val end = minOf((g + 1) * groupSize, episodes.size)
                                TvFilterChip(
                                    text = "$start-$end",
                                    selected = g == selectedGroupIndex,
                                    onClick = { selectedGroupIndex = g }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // 自适应列数选集网格：短编号剧集 8 列方格，长标题综艺/特辑自动切换为 4 列宽卡片
                    val tvEpCols = if (isLongEpisodeLabel) 4 else 8
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(tvEpCols),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        itemsIndexed(orderedIndices, key = { _, gIdx -> "${selectedFlag}_$gIdx" }) { _, globalIdx ->
                            val ep = episodes[globalIdx]
                            val isPlayingEp = selectedFlag == info.playFlag && globalIdx == selectedEpisodeIndex
                            AuroraEpisodeCell(
                                label = ep.name ?: "第${globalIdx + 1}集",
                                isPlaying = isPlayingEp,
                                isCompactCenter = !isLongEpisodeLabel,
                                onClick = {
                                    if (showPreview && isPlayingEp) {
                                        isFullscreen = true
                                    } else {
                                        startEpisodePreviewOrPlay(info, selectedFlag, globalIdx)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // 简介弹窗
    if (showDescDialog && vodInfo != null) {
        val info = vodInfo!!
        TvAdaptiveDialog(
            title = info.name ?: "剧情简介",
            width = 620.dp,
            onDismiss = { showDescDialog = false }
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (!info.director.isNullOrBlank()) {
                    Text("导演：${info.director}", color = Color(0xDDFFFFFF), fontSize = 14.sp)
                }
                if (!info.actor.isNullOrBlank()) {
                    Text("主演：${info.actor}", color = Color(0xDDFFFFFF), fontSize = 14.sp)
                }
                Text(
                    text = info.des?.trim().orEmpty().ifEmpty { "暂无详细介绍" },
                    color = Color.White,
                    fontSize = 14.sp,
                    lineHeight = 22.sp
                )
            }
        }
    }

    // 快速搜片换源弹窗（支持在加载缓慢或详情拉取失败时直接原地换源）
    val activeSwitchKeyword = vodInfo?.name?.takeIf { it.isNotBlank() } ?: hintTitle
    if (showQuickSwitchDialog && activeSwitchKeyword.isNotBlank()) {
        QuickSourceSwitchDialog(
            keyword = activeSwitchKeyword,
            currentSourceKey = activeSourceKey,
            onSwitchTarget = { newSourceKey, newVodId ->
                showQuickSwitchDialog = false
                activeSourceKey = newSourceKey
                activeVodId = newVodId
                detailRetryTick++
            },
            onDismiss = { showQuickSwitchDialog = false }
        )
    }

    // 离线缓存批量选集弹窗
    if (showDownloadDialog && vodInfo != null) {
        EpisodeBatchDownloadDialog(
            sourceKey = activeSourceKey,
            vodInfo = vodInfo!!,
            initialFlag = selectedFlag,
            onOpenDownloadCenter = onNavigateDownloads,
            onDismiss = { showDownloadDialog = false }
        )
    }

    // 局域网另一台 TVBox 镜像推送弹窗
    if (showPushDialog && vodInfo != null) {
        var pushIp by remember { mutableStateOf(Hawk.get(HawkConfig.PUSH_TO_ADDR, "")) }
        var pushPort by remember { mutableStateOf(Hawk.get(HawkConfig.PUSH_TO_PORT, "9978")) }
        TvAdaptiveDialog(
            title = "推送当前影视至局域网其他 TVBox",
            width = 520.dp,
            onDismiss = { showPushDialog = false }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = pushIp,
                    onValueChange = { pushIp = it },
                    singleLine = true,
                    label = { Text("接收端局域网 IP 地址 (例如 192.168.1.100)") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pushPort,
                    onValueChange = { pushPort = it },
                    singleLine = true,
                    label = { Text("端口 (默认 9978)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TvActionButton(
                        text = "立即推送镜像",
                        selected = true,
                        onClick = {
                            val ip = pushIp.trim()
                            val port = pushPort.trim().ifEmpty { "9978" }
                            if (ip.isNotEmpty()) {
                                Hawk.put(HawkConfig.PUSH_TO_ADDR, ip)
                                Hawk.put(HawkConfig.PUSH_TO_PORT, port)
                                scope.launch(Dispatchers.IO) {
                                    val ok = try {
                                        val resp = OkGo.post<String>("http://$ip:$port/action")
                                            .params("do", "mirror")
                                            .params("id", activeVodId)
                                            .params("sourceKey", activeSourceKey)
                                            .execute()
                                        resp.isSuccessful
                                    } catch (_: Throwable) {
                                        false
                                    }
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(
                                            context,
                                            if (ok) "推送成功！" else "推送失败，请检查对方 IP 与端口",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        if (ok) showPushDialog = false
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickSourceSwitchDialog(
    keyword: String,
    currentSourceKey: String,
    onSwitchTarget: (sourceKey: String, vodId: String) -> Unit,
    onDismiss: () -> Unit
) {
    val results = remember { mutableStateListOf<Movie.Video>() }
    var searchingCount by remember { mutableIntStateOf(0) }
    val vm: SourceViewModel = viewModel()

    DisposableEffect(Unit) {
        onDispose {
            try {
                OkGo.getInstance().cancelTag("search")
                JsLoader.stopAll()
            } catch (_: Throwable) {
            }
        }
    }

    LaunchedEffect(Unit) {
        AppEventBus.events.collect { ev ->
            if (ev is AppEvent.Refresh && ev.type == RefreshEvent.TYPE_QUICK_SEARCH_RESULT) {
                val xml = ev.obj as? AbsXml
                xml?.movie?.videoList?.forEach { v ->
                    if (!v.id.isNullOrEmpty() && v.sourceKey != currentSourceKey) {
                        results.add(v)
                    }
                }
                if (searchingCount > 0) searchingCount--
            }
        }
    }

    LaunchedEffect(keyword) {
        results.clear()
        if (keyword.isBlank()) return@LaunchedEffect
        val sources = ApiConfig.get().sourceBeanList
            ?.filter { it.isQuickSearch && it.isSearchable && it.key != currentSourceKey }
            .orEmpty()
        searchingCount = sources.size
        val sem = Semaphore(4)
        sources.forEach { sb ->
            launch(Dispatchers.IO) {
                sem.withPermit {
                    try {
                        vm.getQuickSearch(sb.key, keyword)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    TvAdaptiveDialog(
        title = "快速搜片换源：$keyword (${results.size})",
        width = 620.dp,
        onDismiss = onDismiss
    ) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
        ) {
            if (results.isEmpty()) {
                item {
                    Text(
                        text = if (searchingCount > 0) "正在并发检索其他站点 ($searchingCount)..." else "未检索到其他可用站源",
                        color = Color(0xAAFFFFFF),
                        fontSize = 14.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                items(results, key = { "${it.sourceKey}_${it.id}" }) { item ->
                    val sName = ApiConfig.get().getSource(item.sourceKey)?.name ?: item.sourceKey
                    TvFocusableSurface(
                        onClick = { onSwitchTarget(item.sourceKey, item.id) },
                        focusScale = 1.02f,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "[$sName] ${item.name}",
                                color = Color.White,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (!item.note.isNullOrBlank()) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(item.note, color = Color(0xBBFFFFFF), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 云视听极光 / 腾讯视频风格自适应选集方格（当前播放集带 ▶ 指示标与主题高亮边框）
 */
@Composable
private fun AuroraEpisodeCell(
    label: String,
    isPlaying: Boolean,
    isCompactCenter: Boolean,
    onClick: () -> Unit
) {
    val palette = com.quick.tvbox.ui.compose.theme.LocalTvBoxPalette.current
    TvFocusableSurface(
        onClick = onClick,
        selected = isPlaying,
        focusScale = 1.05f,
        shape = RoundedCornerShape(10.dp),
        defaultBg = Color(0xCC1C2030),
        selectedBg = palette.primary.copy(alpha = 0.28f),
        focusedBg = palette.primary,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        modifier = Modifier.fillMaxWidth()
    ) { isFocused ->
        val fg = when {
            isFocused -> palette.onPrimary
            isPlaying -> Color.White
            else -> Color(0xE0FFFFFF)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (isCompactCenter) Arrangement.Center else Arrangement.Start,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isPlaying) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = if (isFocused) palette.onPrimary else palette.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
            }
            Text(
                text = label,
                color = fg,
                fontSize = 13.5.sp,
                fontWeight = if (isPlaying || isFocused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
